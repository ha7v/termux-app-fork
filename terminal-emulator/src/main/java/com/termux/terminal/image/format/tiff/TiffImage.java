package com.termux.terminal.image.format.tiff;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

////
/// `Tiff` image.
///
/// #### Supported
/// - Byte Orders: Little-Endian (`II`) and Big-Endian (`MM`)
/// - Compression: Uncompressed (`1`), JPEG (`7`, including `JPEGTables` tag `347`), and PackBits (`32773`)
/// - Samples & Bit Depths (unsigned integer, `SampleFormat=1` or omitted):
///   - 1, 2, 4, 8, and 16-bit bilevel/grayscale (`SamplesPerPixel=1`, `PhotometricInterpretation=0|1`)
///   - 8 and 16-bit grayscale with extra/alpha channel (`SamplesPerPixel=2`, `PhotometricInterpretation=0|1`;
///     uncompressed/PackBits)
///   - 8 and 16-bit RGB/RGBA (`SamplesPerPixel=3|4`, `PhotometricInterpretation=2`, Uncompressed/PackBits)
///   - 8-bit 1-channel grayscale or 3-channel RGB/YCbCr JPEG (`Compression=7`, `SamplesPerPixel=1|3`,
///     `PhotometricInterpretation=0|1|2|6`)
/// - Bit Fill Order: MSB-to-LSB (`FillOrder=1`) and LSB-to-MSB (`2`)
/// - Alpha Handling: Associated/Premultiplied (`ExtraSamples=1`), Unassociated (`2`), and
///   Unspecified/Non-alpha (`0` or omitted)
/// - Layout & Options: Single-strip and multi-strip chunky planar (`PlanarConfiguration=1`) images,
///   `BitmapFactory.Options.inJustDecodeBounds`, `inSampleSize`, and `Bitmap.Config.RGB_565`
///
/// #### Unsupported
/// - Compression: LZW (`5`), Deflate/ZIP (`8`, `32946`), legacy OJPEG (`6`), and CCITT Group 3/4 (`2`, `3`, `4`)
/// - Bit Depths & Color Spaces: 32/64-bit integer or float samples, 2/4-channel JPEG-in-TIFF
///   (`Compression=7` with `SamplesPerPixel=2|4`), palette/indexed (`3`), CMYK (`5`), CIELab (`8`),
///   and ICC color profiles
/// - Layout & Variants: Tiled TIFFs (`TileWidth`/`TileLength`), separate planes (`PlanarConfiguration=2`),
///   EXIF `Orientation` transforms, multi-page IFDs beyond the first page, and BigTIFF (`version 43`)
///
/// **See Also:**
/// - https://en.wikipedia.org/wiki/TIFF
/// - https://www.itu.int/itudoc/itu-t/com16/tiff-fx/docs/tiff6.pdf
////
public class TiffImage {

    private static final int TYPE_BYTE = 1;
    private static final int TYPE_SHORT = 3;
    private static final int TYPE_LONG = 4;
    private static final int TYPE_UNDEFINED = 7;

    private static final int COMPRESSION_NONE = 1;
    private static final int COMPRESSION_JPEG = 7;
    private static final int COMPRESSION_PACKBITS = 32773;

    /** Maximum decoded output Bitmap pixel size (32 MiB), aligned with TerminalBitmap. */
    public static final long MAX_OUTPUT_PIXEL_BYTES = 32L * 1024L * 1024L;

    /** Maximum output Bitmap width or height (32766 px), aligned with Android Canvas and TerminalBitmap. */
    public static final int MAX_BITMAP_DIMENSION = 32766;

    /**
     * Maximum concurrent live-set memory budget (36 MiB) across the decoded output pixel buffer
     * and active per-row / per-strip scratch buffers (including JPEG intermediate strip Bitmaps).
     */
    public static final long MAX_LIVE_DECODE_BYTES = 36L * 1024L * 1024L;

    /** Maximum single-row scratch buffer size (4 MiB) for streaming PackBits or JPEG strip rows. */
    public static final int MAX_ROW_BUFFER_BYTES = 4 * 1024 * 1024;

    /** Maximum cumulative logical bytes decompressed across all PackBits strips (1 GiB). */
    public static final long MAX_PACKBITS_DECOMPRESSED_BYTES = 1024L * 1024L * 1024L;

    /** Maximum cumulative compressed bytes scanned across all PackBits strips (64 MiB). */
    public static final long MAX_PACKBITS_INPUT_BYTES = 64L * 1024L * 1024L;

    /** Maximum entries allowed in StripOffsets / StripByteCounts (128K strips -> <= 1 MiB combined). */
    public static final int MAX_STRIP_COUNT = 131_072;

    /** Maximum entries allowed in BitsPerSample, ExtraSamples or SampleFormat. */
    public static final int MAX_SAMPLES_TAG_COUNT = 16;

    /** Maximum byte length allowed for JPEGTables tag 347 (1 MiB). */
    public static final int MAX_JPEG_TABLES_BYTES = 1024 * 1024;

    /// Adobe APP14 marker with color transform = 0 (untransformed RGB)
    private static final byte[] ADOBE_APP14_RGB = new byte[]{
        (byte) 0xFF, (byte) 0xEE, 0x00, 0x0E,
        0x41, 0x64, 0x6F, 0x62, 0x65, // "Adobe"
        0x00, 0x64,                   // Version 100
        0x00, 0x00,                   // Flags0
        0x00, 0x00,                   // Flags1
        0x00                          // Color transform: 0 = Unknown/RGB
    };

    /// Precomputed 8-bit MSB<->LSB lookup table for zero-allocation FillOrder=2 reads.
    private static final byte[] BIT_REVERSE_TABLE = initBitReverseTable();

    private static byte[] initBitReverseTable() {
        byte[] table = new byte[256];
        for (int i = 0; i < 256; i++) {
            table[i] = (byte) (Integer.reverse(i) >>> 24);
        }
        return table;
    }

    // Is TIFF image `byte[]`.
    public static boolean isTiff(byte[] image, int offset, int length) {
        if (image == null || offset < 0 || length < 4 || (long) offset + length > image.length) {
            return false;
        }

        int b0 = image[offset] & 0xFF;
        int b1 = image[offset + 1] & 0xFF;
        int b2 = image[offset + 2] & 0xFF;
        int b3 = image[offset + 3] & 0xFF;

        // 0x2A (42) is Standard TIFF and 0x2B (43) is BigTIFF, latter is not supported currently.

        // Little-endian TIFF: `II` + 0x2A00 (`49 49 2A 00`)
        if (b0 == 0x49 && b1 == 0x49 && b2 == 0x2A && b3 == 0x00) {
            return true;
        }

        // Big-endian TIFF: `MM` + 0x002A (`4D 4D 00 2A`)
        if (b0 == 0x4D && b1 == 0x4D && b2 == 0x00 && b3 == 0x2A) {
            return true;
        }

        return false;
    }

    // Decode TIFF image `byte[]`.
    public static Bitmap decodeByteArray(byte[] image, int offset, int length, BitmapFactory.Options options) {
        if (image == null || offset < 0 || length <= 0 || (long) offset + length > image.length) {
            throw new IllegalArgumentException(getErrorMessage(
                "Invalid image byte array bounds",
                "offset", offset,
                "length", length,
                "imageLength", image != null ? image.length : -1
            ));
        }
        if (length < 8) {
            throw new IllegalArgumentException(getErrorMessage(
                "TIFF data too short",
                "length", length,
                "minLength", 8
            ));
        }

        ByteBuffer tiff = ByteBuffer.wrap(image, offset, length).slice();

        int endian = readUInt16(tiff);
        if (endian == 0x4949) {
            tiff.order(ByteOrder.LITTLE_ENDIAN);
        } else if (endian == 0x4D4D) {
            tiff.order(ByteOrder.BIG_ENDIAN);
        } else {
            throw new IllegalArgumentException(getErrorMessage(
                "Invalid TIFF byte order",
                "endian", "0x" + Integer.toHexString(endian)
            ));
        }

        int magic = readUInt16(tiff);
        if (magic != 42) {
            throw new IllegalArgumentException(getErrorMessage(
                "Not a valid TIFF header",
                "magic", magic,
                "expected", 42
            ));
        }

        long firstIfdOffsetLong = readUInt32(tiff);
        if (firstIfdOffsetLong < 8 || firstIfdOffsetLong > length - 2L) {
            throw new IllegalArgumentException(getErrorMessage(
                "Invalid first IFD offset",
                "firstIfdOffset", firstIfdOffsetLong,
                "length", length
            ));
        }

        int firstIfdOffset = (int) firstIfdOffsetLong;
        tiff.position(firstIfdOffset);
        int numEntries = readUInt16(tiff);

        long ifdSize = 2L + (long) numEntries * 12L + 4L;
        if (firstIfdOffsetLong + ifdSize > length) {
            throw new IllegalArgumentException(getErrorMessage(
                "Truncated IFD table",
                "firstIfdOffset", firstIfdOffsetLong,
                "ifdSize", ifdSize,
                "length", length
            ));
        }

        int width = -1;
        int height = -1;
        int compression = COMPRESSION_NONE;
        int photometric = -1;
        int fillOrder = 1; // MSB-to-LSB (1, default), LSB-to-MSB (2).
        int samplesPerPixel = 1;
        int planarConfiguration = 1;
        int rowsPerStrip = -1;
        int extraSampleType = -1; // unset (-1), unspecified (0), associated alpha (1), unassociated alpha (2).

        int[] bitsPerSample = null;
        int[] sampleFormat = null;
        int[] stripOffsets = null;
        int[] stripByteCounts = null;
        int jpegTablesOffset = -1;
        int jpegTablesLength = 0;

        for (int i = 0; i < numEntries; i++) {
            int tag = readUInt16(tiff);
            int type = readUInt16(tiff);
            long count = readUInt32(tiff);
            int valueFieldPos = tiff.position();
            int rawValueOrOffset = tiff.getInt();

            switch (tag) {
                case 256: // ImageWidth
                    width = readScalarIntValue(tiff, type, count, valueFieldPos, length, "ImageWidth");
                    break;
                case 257: // ImageLength
                    height = readScalarIntValue(tiff, type, count, valueFieldPos, length, "ImageLength");
                    break;
                case 258: // BitsPerSample
                    bitsPerSample = readIntValues(tiff, type, count, valueFieldPos, rawValueOrOffset, length, MAX_SAMPLES_TAG_COUNT, "BitsPerSample");
                    break;
                case 259: // Compression
                    compression = readScalarIntValue(tiff, type, count, valueFieldPos, length, "Compression");
                    break;
                case 262: // PhotometricInterpretation
                    photometric = readScalarIntValue(tiff, type, count, valueFieldPos, length, "PhotometricInterpretation");
                    break;
                case 266: // FillOrder
                    fillOrder = readScalarIntValue(tiff, type, count, valueFieldPos, length, "FillOrder");
                    break;
                case 273: // StripOffsets
                    stripOffsets = readIntValues(tiff, type, count, valueFieldPos, rawValueOrOffset, length, MAX_STRIP_COUNT, "StripOffsets");
                    break;
                case 277: // SamplesPerPixel
                    samplesPerPixel = readScalarIntValue(tiff, type, count, valueFieldPos, length, "SamplesPerPixel");
                    break;
                case 278: // RowsPerStrip
                    long rowsPerStripArg = readScalarUInt32Value(tiff, type, count, valueFieldPos, length, "RowsPerStrip");
                    if (rowsPerStripArg <= 0) {
                        throw new IllegalArgumentException(getErrorMessage("Invalid RowsPerStrip", "rowsPerStrip", rowsPerStripArg));
                    }
                    rowsPerStrip = (rowsPerStripArg > Integer.MAX_VALUE) ? Integer.MAX_VALUE : (int) rowsPerStripArg;
                    break;
                case 279: // StripByteCounts
                    stripByteCounts = readIntValues(tiff, type, count, valueFieldPos, rawValueOrOffset, length, MAX_STRIP_COUNT, "StripByteCounts");
                    break;
                case 284: // PlanarConfiguration
                    planarConfiguration = readScalarIntValue(tiff, type, count, valueFieldPos, length, "PlanarConfiguration");
                    break;
                case 338: // ExtraSamples
                    int[] extraSamples = readIntValues(tiff, type, count, valueFieldPos, rawValueOrOffset, length, MAX_SAMPLES_TAG_COUNT, "ExtraSamples");
                    if (extraSamples.length > 0) {
                        extraSampleType = extraSamples[0];
                    }
                    break;
                case 339: // SampleFormat
                    sampleFormat = readIntValues(tiff, type, count, valueFieldPos, rawValueOrOffset, length, MAX_SAMPLES_TAG_COUNT, "SampleFormat");
                    break;
                case 347: // JPEGTables
                    if (count > 0) {
                        int localOffset = resolveByteSliceOffset(type, count, valueFieldPos, rawValueOrOffset, length, MAX_JPEG_TABLES_BYTES, "JPEGTables");
                        jpegTablesOffset = offset + localOffset;
                        jpegTablesLength = (int) count;
                    }
                    break;
                default:
                    break;
            }
        }

        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException(getErrorMessage(
                "Invalid TIFF dimensions",
                "width", width,
                "height", height
            ));
        }

        if (compression != COMPRESSION_NONE &&
            compression != COMPRESSION_JPEG &&
            compression != COMPRESSION_PACKBITS) {
            throw new IllegalArgumentException(getErrorMessage(
                "Unsupported TIFF compression",
                "compression", compression
            ));
        }

        if (samplesPerPixel != 1 // Usually for bilevel, grayscale, and palette-color images.
            && samplesPerPixel != 2 // Usually for grayscale with alpha.
            && samplesPerPixel != 3 // Usually for RGB images.
            && samplesPerPixel != 4) { // Usually for RGBA or CMYK.
            throw new IllegalArgumentException(getErrorMessage(
                "Unsupported SamplesPerPixel",
                "samplesPerPixel", samplesPerPixel
            ));
        }

        // TIFF 6.0 defaults every channel to unsigned integer when SampleFormat is absent.
        if (sampleFormat != null) {
            if (sampleFormat.length != 1 && sampleFormat.length != samplesPerPixel) {
                throw new IllegalArgumentException(getErrorMessage(
                    "SampleFormat count does not match SamplesPerPixel",
                    "sampleFormatLength", sampleFormat.length,
                    "samplesPerPixel", samplesPerPixel
                ));
            }
            for (int i = 0; i < sampleFormat.length; i++) {
                if (sampleFormat[i] != 1) {
                    throw new IllegalArgumentException(getErrorMessage(
                        "Unsupported SampleFormat (only unsigned integers are supported)",
                        "index", i,
                        "value", sampleFormat[i]
                    ));
                }
            }
        }

        if (planarConfiguration != 1) {
            throw new IllegalArgumentException(getErrorMessage(
                "Only chunky planar configuration is supported",
                "planarConfiguration", planarConfiguration
            ));
        }

        if (fillOrder != 1 && fillOrder != 2) {
            throw new IllegalArgumentException(getErrorMessage(
                "Unsupported FillOrder",
                "fillOrder", fillOrder
            ));
        }

        if (stripOffsets == null || stripByteCounts == null || stripOffsets.length == 0 ||
            stripOffsets.length != stripByteCounts.length) {
            throw new IllegalArgumentException(getErrorMessage(
                "Invalid strip offset/count tags",
                "stripOffsetsLength", stripOffsets != null ? stripOffsets.length : -1,
                "stripByteCountsLength", stripByteCounts != null ? stripByteCounts.length : -1
            ));
        }

        int bitDepth = resolveBitDepth(bitsPerSample, samplesPerPixel, width, height, stripByteCounts, compression);

        if (compression == COMPRESSION_JPEG) {
            if (bitDepth != 8) {
                throw new IllegalArgumentException(getErrorMessage(
                    "JPEG-in-TIFF only supports 8-bit samples",
                    "bitDepth", bitDepth
                ));
            }
            if (samplesPerPixel != 1 && samplesPerPixel != 3) {
                throw new IllegalArgumentException(getErrorMessage(
                    "JPEG-in-TIFF only supports 1 or 3 samples per pixel",
                    "samplesPerPixel", samplesPerPixel
                ));
            }
        }

        if (photometric == -1) {
            if (samplesPerPixel == 1 || samplesPerPixel == 2) {
                photometric = (bitDepth == 1) ? 0 : 1;
            } else {
                photometric = 2;
            }
        }

        if (samplesPerPixel == 1 || samplesPerPixel == 2) {
            if (photometric != 0 && photometric != 1) {
                throw new IllegalArgumentException(getErrorMessage(
                    "Unsupported grayscale/bilevel photometric",
                    "photometric", photometric
                ));
            }
        } else if (compression == COMPRESSION_JPEG) {
            // JPEG-in-TIFF typically uses YCbCr (6) or RGB (2).
            if (photometric != 2 && photometric != 6) {
                throw new IllegalArgumentException(getErrorMessage(
                    "Unsupported JPEG photometric",
                    "photometric", photometric
                ));
            }
        } else if (photometric != 2) {
            throw new IllegalArgumentException(getErrorMessage(
                "Unsupported RGB photometric",
                "photometric", photometric
            ));
        }

        boolean useAlphaChannel = false;
        boolean isPremultipliedAlpha = false;
        if (samplesPerPixel == 2 || samplesPerPixel == 4) {
            if (extraSampleType == 1) {
                useAlphaChannel = true;
                isPremultipliedAlpha = true;
            } else if (extraSampleType == 2) {
                useAlphaChannel = true;
            } else if (extraSampleType == 0 || extraSampleType == -1) {
                // If Unspecified/missing extra sample, then assume non-alpha.
            } else {
                throw new IllegalArgumentException(getErrorMessage(
                    "Unsupported ExtraSamples value",
                    "extraSampleType", extraSampleType
                ));
            }
        }

        int sampleSize = 1;
        Bitmap.Config preferredConfig = Bitmap.Config.ARGB_8888;
        if (options != null) {
            options.outWidth = width;
            options.outHeight = height;
            options.outMimeType = "image/tiff";

            if (options.inJustDecodeBounds) {
                return null;
            }

            sampleSize = Math.max(1, options.inSampleSize);
            if (options.inPreferredConfig != null) {
                preferredConfig = options.inPreferredConfig;
            }
        }

        int outWidth = (int) (((long) width + sampleSize - 1L) / sampleSize);
        int outHeight = (int) (((long) height + sampleSize - 1L) / sampleSize);

        if (outWidth <= 0 || outHeight <= 0 ||
            outWidth > MAX_BITMAP_DIMENSION || outHeight > MAX_BITMAP_DIMENSION) {
            throw new IllegalArgumentException(getErrorMessage(
                "Output image dimensions exceed safe limits",
                "outWidth", outWidth,
                "outHeight", outHeight,
                "maxDimension", MAX_BITMAP_DIMENSION
            ));
        }

        DecodeOutput output = new DecodeOutput(outWidth, outHeight, preferredConfig);
        long tiffStart = offset;
        long tiffEnd = (long) offset + length;

        try {
            if (compression == COMPRESSION_JPEG) {
                return decodeJpegStrips(image, tiffStart, tiffEnd,
                    width, height, rowsPerStrip,
                    stripOffsets, stripByteCounts, jpegTablesOffset, jpegTablesLength,
                    photometric, samplesPerPixel, sampleSize, output);
            }

            int rowStrideBytes = computeRowStrideBytes(width, samplesPerPixel, bitDepth);
            boolean lsbFirst = (fillOrder == 2);
            boolean isBigEndian = (tiff.order() == ByteOrder.BIG_ENDIAN);

            if (compression == COMPRESSION_NONE) {
                return decodeUncompressedStrips(image, tiffStart, tiffEnd,
                    height, rowsPerStrip, stripOffsets, stripByteCounts,
                    rowStrideBytes, samplesPerPixel, bitDepth, photometric,
                    useAlphaChannel, isPremultipliedAlpha, isBigEndian, lsbFirst,
                    sampleSize, output);
            }

            return decodePackBitsStrips(image, tiffStart, tiffEnd,
                height, rowsPerStrip, stripOffsets, stripByteCounts,
                rowStrideBytes, samplesPerPixel, bitDepth, photometric,
                useAlphaChannel, isPremultipliedAlpha, isBigEndian, lsbFirst,
                sampleSize, output);
        } catch (Throwable t) {
            if (output.finalBitmap != null) output.finalBitmap.recycle();
            throw t;
        }
    }

    /** Owns the unpublished Bitmap and its one reusable ARGB row, allocated only after strip preflight. */
    private static final class DecodeOutput {
        final int outWidth;
        final int outHeight;
        final Bitmap.Config targetConfig;
        final long bitmapBytes;
        final long liveBytes;
        Bitmap finalBitmap;
        private int[] outRowBuffer;

        DecodeOutput(int outWidth, int outHeight, Bitmap.Config preferredConfig) {
            this.outWidth = outWidth;
            this.outHeight = outHeight;
            targetConfig = (preferredConfig == Bitmap.Config.RGB_565) ? Bitmap.Config.RGB_565 : Bitmap.Config.ARGB_8888;
            long pixelCount = checkedMultiplyLong(outWidth, outHeight, "output pixel count");
            bitmapBytes = checkedMultiplyLong(pixelCount, targetConfig == Bitmap.Config.RGB_565 ? 2L : 4L,
                "output bitmap size");
            long outRowBytes = (long) outWidth * 4L;
            liveBytes = bitmapBytes + outRowBytes;
            if (bitmapBytes > MAX_OUTPUT_PIXEL_BYTES || liveBytes > MAX_LIVE_DECODE_BYTES) {
                throw new IllegalArgumentException(getErrorMessage(
                    "Output image exceeds memory budget",
                    "outWidth", outWidth,
                    "outHeight", outHeight,
                    "outputBitmapBytes", bitmapBytes,
                    "outRowBytes", outRowBytes,
                    "maxOutputPixelBytes", MAX_OUTPUT_PIXEL_BYTES,
                    "maxLiveDecodeBytes", MAX_LIVE_DECODE_BYTES
                ));
            }
        }

        int[] rowBuffer() {
            if (outRowBuffer == null) {
                outRowBuffer = new int[outWidth];
                finalBitmap = Bitmap.createBitmap(outWidth, outHeight, targetConfig);
            }
            return outRowBuffer;
        }

        void writeRow(int dstY) {
            finalBitmap.setPixels(outRowBuffer, 0, outWidth, 0, dstY, outWidth, 1);
        }
    }

    private static Bitmap decodeUncompressedStrips(byte[] image, long tiffStart, long tiffEnd,
                                                   int height, int rowsPerStrip,
                                                   int[] stripOffsets, int[] stripByteCounts,
                                                   int rowStrideBytes, int samplesPerPixel, int bitDepth,
                                                   int photometric, boolean useAlphaChannel,
                                                   boolean isPremultipliedAlpha, boolean isBigEndian,
                                                   boolean lsbFirst, int sampleSize, DecodeOutput output) {
        // Pre-validate strip bounds and row coverage before allocating the output pixel buffer.
        int plannedRows = 0;
        for (int s = 0; s < stripOffsets.length && plannedRows < height; s++) {
            int stripOffset = stripOffsets[s];
            int stripByteCount = stripByteCounts[s];
            validateStripRange(s, stripOffset, stripByteCount, tiffStart, tiffEnd);

            int remainingRows = height - plannedRows;
            int rowsToRead = resolveUncompressedStripRows(s, stripByteCount, rowStrideBytes,
                rowsPerStrip, remainingRows, stripOffsets.length);
            long neededStripBytes = checkedMultiplyLong(rowsToRead, rowStrideBytes, "strip byte size");
            if (neededStripBytes > stripByteCount) {
                throw new IllegalArgumentException(getErrorMessage(
                    "Strip data is truncated",
                    "stripIndex", s,
                    "neededStripBytes", neededStripBytes,
                    "stripByteCount", stripByteCount
                ));
            }
            plannedRows += rowsToRead;
        }

        if (plannedRows < height) {
            throw new IllegalArgumentException(getErrorMessage(
                "Incomplete TIFF strip data",
                "decodedRows", plannedRows,
                "expectedRows", height
            ));
        }

        int[] outRowBuffer = output.rowBuffer();
        int maxSampleValue = (1 << bitDepth) - 1;
        int srcRow = 0;

        for (int s = 0; s < stripOffsets.length && srcRow < height; s++) {
            long stripStartLong = tiffStart + (long) stripOffsets[s];
            int remainingRows = height - srcRow;
            int rowsToRead = resolveUncompressedStripRows(s, stripByteCounts[s], rowStrideBytes,
                rowsPerStrip, remainingRows, stripOffsets.length);

            int firstSampleOffset = (sampleSize - (srcRow % sampleSize)) % sampleSize;
            for (int row = firstSampleOffset; row < rowsToRead; row += sampleSize) {
                int srcY = srcRow + row;
                int dstY = srcY / sampleSize;
                int rowBase = (int) (stripStartLong + (long) row * rowStrideBytes);

                decodeSampledRow(image, rowBase, outRowBuffer, sampleSize,
                    samplesPerPixel, bitDepth, maxSampleValue, photometric,
                    useAlphaChannel, isPremultipliedAlpha, isBigEndian, lsbFirst);
                output.writeRow(dstY);
            }

            srcRow += rowsToRead;
        }

        return output.finalBitmap;
    }

    private static int resolveUncompressedStripRows(int stripIndex, int stripByteCount, int rowStrideBytes,
                                                    int rowsPerStrip, int remainingRows, int stripCount) {
        int availableRows = stripByteCount / rowStrideBytes;
        if (availableRows <= 0) {
            throw new IllegalArgumentException(getErrorMessage(
                "Strip byte count too small for one row",
                "stripIndex", stripIndex,
                "stripByteCount", stripByteCount,
                "rowStrideBytes", rowStrideBytes,
                "availableRows", availableRows
            ));
        }

        if (rowsPerStrip > 0) {
            int rowsToRead = Math.min(rowsPerStrip, remainingRows);
            if (availableRows < rowsToRead) {
                throw new IllegalArgumentException(getErrorMessage(
                    "Strip data is truncated",
                    "stripIndex", stripIndex,
                    "availableRows", availableRows,
                    "rowsToRead", rowsToRead
                ));
            }
            return rowsToRead;
        }

        // When RowsPerStrip is omitted on a single-strip image, read the full remaining height
        // rather than letting trailing strip alignment padding inflate the row count.
        if (stripCount == 1) {
            if (availableRows < remainingRows) {
                throw new IllegalArgumentException(getErrorMessage(
                    "Strip data is truncated",
                    "stripIndex", stripIndex,
                    "availableRows", availableRows,
                    "rowsToRead", remainingRows
                ));
            }
            return remainingRows;
        }

        return Math.min(availableRows, remainingRows);
    }

    private static Bitmap decodePackBitsStrips(byte[] image, long tiffStart, long tiffEnd,
                                               int height, int rowsPerStrip,
                                               int[] stripOffsets, int[] stripByteCounts,
                                               int rowStrideBytes, int samplesPerPixel, int bitDepth,
                                               int photometric, boolean useAlphaChannel,
                                               boolean isPremultipliedAlpha, boolean isBigEndian,
                                               boolean lsbFirst, int sampleSize, DecodeOutput output) {
        if (rowStrideBytes > MAX_ROW_BUFFER_BYTES) {
            throw new IllegalArgumentException(getErrorMessage(
                "PackBits row buffer exceeds memory budget",
                "rowStrideBytes", rowStrideBytes,
                "maxRowBufferBytes", MAX_ROW_BUFFER_BYTES
            ));
        }

        long liveDecodeBytes = output.liveBytes + rowStrideBytes;
        if (liveDecodeBytes > MAX_LIVE_DECODE_BYTES) {
            throw new IllegalArgumentException(getErrorMessage(
                "PackBits live memory exceeds budget",
                "outputLiveBytes", output.liveBytes,
                "rowStrideBytes", rowStrideBytes,
                "liveDecodeBytes", liveDecodeBytes,
                "maxLiveDecodeBytes", MAX_LIVE_DECODE_BYTES
            ));
        }

        // Pre-validate strip bounds, cumulative compressed scan budget, and cumulative logical
        // decompressed size before allocating output pixels or the single-row decompression buffer.
        int plannedRows = 0;
        long totalCompressedBytes = 0L;
        long totalDecompressedBytes = 0L;
        for (int s = 0; s < stripOffsets.length && plannedRows < height; s++) {
            int stripOffset = stripOffsets[s];
            int stripByteCount = stripByteCounts[s];
            validateStripRange(s, stripOffset, stripByteCount, tiffStart, tiffEnd);

            totalCompressedBytes = checkedAddLong(totalCompressedBytes, stripByteCount, "PackBits compressed bytes");
            if (totalCompressedBytes > MAX_PACKBITS_INPUT_BYTES) {
                throw new IllegalArgumentException(getErrorMessage(
                    "PackBits compressed strip data exceeds budget",
                    "totalCompressedBytes", totalCompressedBytes,
                    "maxPackBitsInputBytes", MAX_PACKBITS_INPUT_BYTES
                ));
            }

            int remainingRows = height - plannedRows;
            int rowsToRead = (rowsPerStrip > 0) ? Math.min(rowsPerStrip, remainingRows) : remainingRows;
            long expectedStripBytes = checkedMultiplyLong(rowsToRead, rowStrideBytes, "decompressed strip size");
            totalDecompressedBytes = checkedAddLong(totalDecompressedBytes, expectedStripBytes, "PackBits decompressed bytes");
            if (totalDecompressedBytes > MAX_PACKBITS_DECOMPRESSED_BYTES) {
                throw new IllegalArgumentException(getErrorMessage(
                    "PackBits decompressed data exceeds budget",
                    "totalDecompressedBytes", totalDecompressedBytes,
                    "maxPackBitsDecompressedBytes", MAX_PACKBITS_DECOMPRESSED_BYTES
                ));
            }

            plannedRows += rowsToRead;
        }

        if (plannedRows < height) {
            throw new IllegalArgumentException(getErrorMessage(
                "Incomplete TIFF strip data",
                "decodedRows", plannedRows,
                "expectedRows", height
            ));
        }

        int[] outRowBuffer = output.rowBuffer();
        byte[] rowBuffer = new byte[rowStrideBytes];
        PackBitsStripReader reader = new PackBitsStripReader();
        int maxSampleValue = (1 << bitDepth) - 1;
        int srcRow = 0;

        for (int s = 0; s < stripOffsets.length && srcRow < height; s++) {
            int stripStart = (int) (tiffStart + (long) stripOffsets[s]);
            int stripByteCount = stripByteCounts[s];
            int remainingRows = height - srcRow;
            int rowsToRead = (rowsPerStrip > 0) ? Math.min(rowsPerStrip, remainingRows) : remainingRows;
            long expectedStripBytes = checkedMultiplyLong(rowsToRead, rowStrideBytes, "decompressed strip size");

            reader.reset(image, stripStart, stripByteCount, expectedStripBytes);

            int row = 0;
            while (row < rowsToRead) {
                int srcY = srcRow + row;
                int mod = srcY % sampleSize;
                if (mod != 0) {
                    int skipRows = Math.min(sampleSize - mod, rowsToRead - row);
                    reader.skipBytes(checkedMultiplyLong(skipRows, rowStrideBytes, "PackBits skipped row bytes"));
                    row += skipRows;
                    continue;
                }

                reader.readBytes(rowBuffer, rowStrideBytes);
                int dstY = srcY / sampleSize;
                decodeSampledRow(rowBuffer, 0, outRowBuffer, sampleSize,
                    samplesPerPixel, bitDepth, maxSampleValue, photometric,
                    useAlphaChannel, isPremultipliedAlpha, isBigEndian, lsbFirst);
                output.writeRow(dstY);
                row++;
            }

            srcRow += rowsToRead;
        }

        return output.finalBitmap;
    }

    private static void decodeSampledRow(byte[] rowSource, int rowBase, int[] outRowBuffer,
                                         int sampleSize, int samplesPerPixel,
                                         int bitDepth, int maxSampleValue, int photometric,
                                         boolean useAlphaChannel, boolean isPremultipliedAlpha,
                                         boolean isBigEndian, boolean lsbFirst) {
        for (int dstX = 0; dstX < outRowBuffer.length; dstX++) {
            int srcX = dstX * sampleSize;
            int argb;

            if (samplesPerPixel == 1 || samplesPerPixel == 2) {
                int gray;
                int a = 0xFF;

                if (bitDepth == 16) {
                    int sampleBase = rowBase + srcX * samplesPerPixel * 2;
                    gray = scaleUInt16To8(readUInt16FromArray(rowSource, sampleBase, isBigEndian, lsbFirst));
                    if (samplesPerPixel == 2 && useAlphaChannel) {
                        a = scaleUInt16To8(readUInt16FromArray(rowSource, sampleBase + 2, isBigEndian, lsbFirst));
                    }
                } else if (bitDepth == 8) {
                    int sampleBase = rowBase + srcX * samplesPerPixel;
                    gray = readSampleByte(rowSource, sampleBase, lsbFirst);
                    if (samplesPerPixel == 2 && useAlphaChannel) {
                        a = readSampleByte(rowSource, sampleBase + 1, lsbFirst);
                    }
                } else {
                    long bitOffset = (long) srcX * bitDepth;
                    int packedByte = readSampleByte(rowSource, rowBase + (int) (bitOffset >>> 3), lsbFirst);
                    int intraByteBit = (int) (bitOffset & 7L);
                    int shift = 8 - bitDepth - intraByteBit;
                    int rawSample = (packedByte >>> shift) & maxSampleValue;
                    gray = (rawSample * 255 + (maxSampleValue / 2)) / maxSampleValue;
                }

                if (photometric == 0) {
                    gray = 255 - gray;
                }

                if (isPremultipliedAlpha) {
                    gray = unpremultiplyComponent(gray, a);
                }

                argb = (a << 24) | (gray << 16) | (gray << 8) | gray;
            } else {
                int bytesPerSample = (bitDepth == 16) ? 2 : 1;
                int pixelBase = rowBase + srcX * samplesPerPixel * bytesPerSample;
                int r;
                int g;
                int b;
                int a;

                if (bitDepth == 16) {
                    r = scaleUInt16To8(readUInt16FromArray(rowSource, pixelBase, isBigEndian, lsbFirst));
                    g = scaleUInt16To8(readUInt16FromArray(rowSource, pixelBase + 2, isBigEndian, lsbFirst));
                    b = scaleUInt16To8(readUInt16FromArray(rowSource, pixelBase + 4, isBigEndian, lsbFirst));
                    a = useAlphaChannel ? scaleUInt16To8(readUInt16FromArray(rowSource, pixelBase + 6, isBigEndian, lsbFirst)) : 0xFF;
                } else {
                    r = readSampleByte(rowSource, pixelBase, lsbFirst);
                    g = readSampleByte(rowSource, pixelBase + 1, lsbFirst);
                    b = readSampleByte(rowSource, pixelBase + 2, lsbFirst);
                    a = useAlphaChannel ? readSampleByte(rowSource, pixelBase + 3, lsbFirst) : 0xFF;
                }

                if (isPremultipliedAlpha) {
                    r = unpremultiplyComponent(r, a);
                    g = unpremultiplyComponent(g, a);
                    b = unpremultiplyComponent(b, a);
                }

                argb = (a << 24) | (r << 16) | (g << 8) | b;
            }

            outRowBuffer[dstX] = argb;
        }
    }

    private static void validateStripRange(int stripIndex, int stripOffset, int stripByteCount,
                                           long tiffStart, long tiffEnd) {
        if (stripOffset < 0 || stripByteCount <= 0) {
            throw new IllegalArgumentException(getErrorMessage(
                "Invalid strip metadata",
                "stripIndex", stripIndex,
                "stripOffset", stripOffset,
                "stripByteCount", stripByteCount
            ));
        }

        long stripStartLong = tiffStart + (long) stripOffset;
        long stripEndLong = stripStartLong + (long) stripByteCount;
        if (stripStartLong < tiffStart || stripEndLong > tiffEnd || stripEndLong < stripStartLong) {
            throw new IllegalArgumentException(getErrorMessage(
                "Strip points outside TIFF data",
                "stripIndex", stripIndex,
                "stripStart", stripStartLong,
                "stripEnd", stripEndLong,
                "tiffStart", tiffStart,
                "tiffEnd", tiffEnd
            ));
        }
    }

    private static int computeRowStrideBytes(int width, int samplesPerPixel, int bitDepth) {
        long bitsPerRow = checkedMultiplyLong(
            checkedMultiplyLong(width, samplesPerPixel, "row samples"),
            bitDepth,
            "row bits"
        );

        long bytesPerRow = (bitsPerRow <= 0) ? 0L : ((bitsPerRow - 1L) / 8L) + 1L;
        if (bytesPerRow <= 0 || bytesPerRow > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(getErrorMessage(
                "Invalid row stride",
                "width", width,
                "samplesPerPixel", samplesPerPixel,
                "bitDepth", bitDepth,
                "bytesPerRow", bytesPerRow
            ));
        }

        return (int) bytesPerRow;
    }

    private static int resolveBitDepth(int[] bitsPerSample, int samplesPerPixel,
                                       int width, int height, int[] stripByteCounts, int compression) {
        if (bitsPerSample == null || bitsPerSample.length == 0) {
            long totalStripBytes = -1L;

            if (compression == COMPRESSION_NONE) {
                totalStripBytes = 0L;
                for (int i = 0; i < stripByteCounts.length; i++) {
                    int count = stripByteCounts[i];
                    if (count <= 0) {
                        throw new IllegalArgumentException(getErrorMessage(
                            "Invalid StripByteCounts entry",
                            "index", i,
                            "stripByteCount", count
                        ));
                    }
                    if (Long.MAX_VALUE - totalStripBytes < count) {
                        throw new IllegalArgumentException(getErrorMessage(
                            "StripByteCounts total is too large",
                            "totalStripBytes", totalStripBytes,
                            "nextCount", count
                        ));
                    }
                    totalStripBytes += count;
                }

                // Under TIFF 6.0 spec, omitted BitsPerSample defaults to 1-bit bilevel (or 8-bit
                // for multi-sample/grayscale), infer from uncompressed byte size.
                int[] candidateDepths = (samplesPerPixel == 1) ? new int[]{1, 8} : new int[]{8};
                int exactMatch = -1;
                int exactMatchesCount = 0;
                int paddedMatch = -1;
                int paddedMatchesCount = 0;

                for (int candidate : candidateDepths) {
                    long rowBytes = computeRowStrideBytes(width, samplesPerPixel, candidate);
                    long expectedBytes = checkedMultiplyLong(rowBytes, height, "expected image byte size");
                    if (totalStripBytes == expectedBytes) {
                        exactMatch = candidate;
                        exactMatchesCount++;
                    } else if (matchesExpectedUncompressedSize(totalStripBytes, expectedBytes, stripByteCounts.length)) {
                        paddedMatch = candidate;
                        paddedMatchesCount++;
                    }
                }

                if (exactMatchesCount == 1) {
                    return exactMatch;
                }
                if (exactMatchesCount == 0 && paddedMatchesCount == 1) {
                    return paddedMatch;
                }
                // Under TIFF 6.0 spec, omitted BitsPerSample defaults to 1-bit bilevel when size
                // inference is ambiguous or extra trailing padding is present.
                if (samplesPerPixel == 1) {
                    return 1;
                }
            } else if (compression == COMPRESSION_JPEG) {
                return 8;
            } else if (compression == COMPRESSION_PACKBITS) {
                // Under TIFF 6.0 spec, omitted BitsPerSample defaults to 1-bit bilevel for single-sample
                // images, and 8-bit for multi-sample images.
                return (samplesPerPixel == 1) ? 1 : 8;
            } else if (samplesPerPixel == 1) {
                // Under TIFF 6.0 spec, omitted BitsPerSample defaults to 1-bit bilevel.
                return 1;
            }

            throw new IllegalArgumentException(getErrorMessage(
                "Missing BitsPerSample",
                "compression", compression,
                "samplesPerPixel", samplesPerPixel,
                "totalStripBytes", totalStripBytes
            ));
        }

        if (bitsPerSample.length != 1 && bitsPerSample.length != samplesPerPixel) {
            throw new IllegalArgumentException(getErrorMessage(
                "BitsPerSample count does not match SamplesPerPixel",
                "bitsPerSampleLength", bitsPerSample.length,
                "samplesPerPixel", samplesPerPixel
            ));
        }

        int bitDepth = bitsPerSample[0];
        for (int i = 0; i < bitsPerSample.length; i++) {
            int bits = bitsPerSample[i];
            if (bits != bitDepth) {
                throw new IllegalArgumentException(getErrorMessage(
                    "Mixed BitsPerSample values are not supported",
                    "index", i,
                    "value", bits,
                    "expected", bitDepth
                ));
            }
        }

        if (samplesPerPixel == 1) {
            if (bitDepth != 1 && bitDepth != 2 && bitDepth != 4 && bitDepth != 8 && bitDepth != 16) {
                throw new IllegalArgumentException(getErrorMessage(
                    "Unsupported grayscale/bilevel BitsPerSample",
                    "bitDepth", bitDepth
                ));
            }
        } else if (bitDepth != 8 && bitDepth != 16) {
            throw new IllegalArgumentException(getErrorMessage(
                "Only 8-bit or 16-bit multi-channel TIFF samples are supported",
                "bitDepth", bitDepth,
                "samplesPerPixel", samplesPerPixel
            ));
        }

        return bitDepth;
    }

    private static boolean matchesExpectedUncompressedSize(long totalStripBytes, long expectedBytes, int stripCount) {
        if (totalStripBytes < expectedBytes) {
            return false;
        }

        // Allow small trailing strip padding (up to 3 bytes per strip).
        long maxPadding = checkedMultiplyLong(stripCount, 3L, "strip padding allowance");
        long upperBound = (Long.MAX_VALUE - expectedBytes < maxPadding)
            ? Long.MAX_VALUE
            : expectedBytes + maxPadding;

        return totalStripBytes <= upperBound;
    }

    /// Prepared JPEG strip stream together with bounds obtained via `inJustDecodeBounds`.
    private static final class PreparedJpegStrip {
        final byte[] data;
        final int offset;
        final int length;
        final long scratchBufferBytes;
        final int nativeWidth;
        final int nativeHeight;

        PreparedJpegStrip(byte[] data, int offset, int length, long scratchBufferBytes,
                          int nativeWidth, int nativeHeight) {
            this.data = data;
            this.offset = offset;
            this.length = length;
            this.scratchBufferBytes = scratchBufferBytes;
            this.nativeWidth = nativeWidth;
            this.nativeHeight = nativeHeight;
        }
    }

    /// Decode JPEG-in-TIFF strips with bounds preflight, downsampling, and live-set budget caps.
    private static Bitmap decodeJpegStrips(byte[] image, long tiffStart, long tiffEnd,
                                           int width, int height, int rowsPerStrip,
                                           int[] stripOffsets, int[] stripByteCounts,
                                           int jpegTablesOffset, int jpegTablesLength,
                                           int photometric, int samplesPerPixel, int sampleSize,
                                           DecodeOutput output) {
        // Pre-validate all strip byte ranges before allocating any pixel buffer.
        for (int s = 0; s < stripOffsets.length; s++) {
            validateStripRange(s, stripOffsets[s], stripByteCounts[s], tiffStart, tiffEnd);
        }

        boolean needsGrayscaleInvert = (samplesPerPixel == 1 && photometric == 0);

        // The matching single-strip path needs neither a compositing Bitmap nor a row buffer.
        if (stripOffsets.length == 1 && sampleSize == 1 && !needsGrayscaleInvert) {
            int stripStart = (int) (tiffStart + (long) stripOffsets[0]);
            int stripByteCount = stripByteCounts[0];
            if (tryDecodeSingleStripJpegDirect(image, stripStart, stripByteCount,
                jpegTablesOffset, jpegTablesLength, photometric, samplesPerPixel, output)) {
                return output.finalBitmap;
            }
        }

        int srcRow = 0;

        for (int s = 0; s < stripOffsets.length && srcRow < height; s++) {
            int stripStart = (int) (tiffStart + (long) stripOffsets[s]);
            int stripByteCount = stripByteCounts[s];

            int remainingRows = height - srcRow;
            int expectedRows = (rowsPerStrip > 0) ? Math.min(rowsPerStrip, remainingRows) : remainingRows;

            // Prepare candidate JPEG streams (direct first when self-contained, combined with
            // JPEGTables/APP14 as fallback) and inspect bounds before decoding pixels.
            PreparedJpegStrip direct = null;
            PreparedJpegStrip combined = null;

            boolean hasTables = (jpegTablesOffset >= 0 && jpegTablesLength >= 4);
            int tablesStart = jpegTablesOffset;
            int tablesEnd = hasTables ? (jpegTablesOffset + jpegTablesLength) : jpegTablesOffset;
            if (hasTables) {
                int endNoPad = tablesEnd;
                while (endNoPad > tablesStart && image[endNoPad - 1] == 0x00) {
                    endNoPad--;
                }
                if (endNoPad - tablesStart >= 2
                    && (image[endNoPad - 2] & 0xFF) == 0xFF
                    && (image[endNoPad - 1] & 0xFF) == 0xD9) {
                    tablesEnd = endNoPad - 2;
                }
                if (tablesEnd - tablesStart >= 2
                    && (image[tablesStart] & 0xFF) == 0xFF
                    && (image[tablesStart + 1] & 0xFF) == 0xD8) {
                    tablesStart += 2;
                }
            }

            int dataStart = stripStart;
            int dataLen = stripByteCount;
            if (dataLen >= 2 && (image[dataStart] & 0xFF) == 0xFF && (image[dataStart + 1] & 0xFF) == 0xD8) {
                dataStart += 2;
                dataLen -= 2;
            }

            boolean stripHasDqt = hasJpegQuantizationTable(image, stripStart, stripStart + stripByteCount);
            boolean injectAdobeRgb = (photometric == 2 && samplesPerPixel == 3
                && (!hasTables || !hasJpegAdobeApp14(image, tablesStart, tablesEnd))
                && !hasJpegAdobeApp14(image, dataStart, dataStart + dataLen));

            if ((!hasTables || stripHasDqt) && !injectAdobeRgb) {
                direct = probeJpegBoundsWithTrim(image, stripStart, stripByteCount, 0L);
            }

            PreparedJpegStrip activeStrip = direct;
            if (activeStrip == null) {
                combined = buildAndProbeCombinedJpeg(image, dataStart, dataLen,
                    tablesStart, tablesEnd, injectAdobeRgb, output.liveBytes);
                activeStrip = combined;
            }

            if (activeStrip == null) {
                throw new IllegalArgumentException(getErrorMessage(
                    "Failed to decode JPEG strip",
                    "stripIndex", s,
                    "stripByteCount", stripByteCount
                ));
            }

            if (activeStrip.nativeWidth < width) {
                throw new IllegalArgumentException(getErrorMessage(
                    "JPEG strip width smaller than image width",
                    "stripIndex", s,
                    "stripWidth", activeStrip.nativeWidth,
                    "imageWidth", width
                ));
            }

            int rowsToRead = Math.min(activeStrip.nativeHeight, expectedRows);
            int firstSampleOffset = (sampleSize - (srcRow % sampleSize)) % sampleSize;
            if (firstSampleOffset >= rowsToRead) {
                // No sampled output row falls within this strip; skip pixel decoding completely.
                srcRow += rowsToRead;
                continue;
            }

            Bitmap stripBitmap = decodePreparedJpegStrip(s, activeStrip, srcRow, sampleSize, output.liveBytes);
            if (stripBitmap == null && direct != null) {
                // Direct strip had a readable SOF header (e.g. DQT present) but lacked tables
                // required for full entropy decode (e.g. DHT in JPEGTables); fall back to combined.
                combined = buildAndProbeCombinedJpeg(image, dataStart, dataLen,
                    tablesStart, tablesEnd, injectAdobeRgb, output.liveBytes);
                if (combined != null) {
                    if (combined.nativeWidth < width) {
                        throw new IllegalArgumentException(getErrorMessage(
                            "JPEG strip width smaller than image width",
                            "stripIndex", s,
                            "stripWidth", combined.nativeWidth,
                            "imageWidth", width
                        ));
                    }
                    activeStrip = combined;
                    rowsToRead = Math.min(activeStrip.nativeHeight, expectedRows);
                    stripBitmap = decodePreparedJpegStrip(s, activeStrip, srcRow, sampleSize, output.liveBytes);
                }
            }

            if (stripBitmap == null) {
                throw new IllegalArgumentException(getErrorMessage(
                    "Failed to decode JPEG strip",
                    "stripIndex", s,
                    "stripByteCount", stripByteCount
                ));
            }

            try {
                int decodedWidth = stripBitmap.getWidth();
                int decodedHeight = stripBitmap.getHeight();
                if (decodedWidth <= 0 || decodedHeight <= 0) {
                    throw new IllegalArgumentException(getErrorMessage(
                        "Invalid decoded JPEG strip dimensions",
                        "stripIndex", s,
                        "decodedWidth", decodedWidth,
                        "decodedHeight", decodedHeight
                    ));
                }
                // Check the platform's actual allocation as well as the preflight estimate. Scope
                // the scratch row to this strip so a wider previous strip cannot inflate the live set.
                long stripBitmapBytes = stripBitmap.getAllocationByteCount();
                long stripRowBytes = (long) decodedWidth * 4L;
                long liveBytes = output.liveBytes + activeStrip.scratchBufferBytes + stripBitmapBytes + stripRowBytes;
                if (stripRowBytes > MAX_ROW_BUFFER_BYTES || stripBitmapBytes > MAX_OUTPUT_PIXEL_BYTES
                    || liveBytes > MAX_LIVE_DECODE_BYTES) {
                    throw new IllegalArgumentException(getErrorMessage(
                        "Decoded JPEG strip exceeds memory budget",
                        "stripIndex", s,
                        "stripBitmapBytes", stripBitmapBytes,
                        "stripRowBytes", stripRowBytes,
                        "liveBytes", liveBytes,
                        "maxLiveDecodeBytes", MAX_LIVE_DECODE_BYTES
                    ));
                }

                int[] outRowBuffer = output.rowBuffer();
                int[] stripRowBuffer = new int[decodedWidth];

                int nativeWidth = activeStrip.nativeWidth;
                int nativeHeight = activeStrip.nativeHeight;
                int lastLoadedY = -1;

                for (int row = firstSampleOffset; row < rowsToRead; row += sampleSize) {
                    int srcY = srcRow + row;
                    int dstY = srcY / sampleSize;

                    int decodedY = (decodedHeight == nativeHeight)
                        ? row
                        : Math.min(decodedHeight - 1, (int) (((long) row * decodedHeight) / nativeHeight));

                    if (decodedY != lastLoadedY) {
                        stripBitmap.getPixels(stripRowBuffer, 0, decodedWidth, 0, decodedY, decodedWidth, 1);
                        lastLoadedY = decodedY;
                    }

                    for (int dstX = 0; dstX < outRowBuffer.length; dstX++) {
                        int srcX = dstX * sampleSize;
                        int decodedX = (decodedWidth == nativeWidth)
                            ? srcX
                            : Math.min(decodedWidth - 1, (int) (((long) srcX * decodedWidth) / nativeWidth));
                        int argb = stripRowBuffer[decodedX];

                        // Invert if grayscale JPEG uses WhiteIsZero (`photometric=0`)
                        if (needsGrayscaleInvert) {
                            int gray = 255 - (argb & 0xFF);
                            argb = (0xFF << 24) | (gray << 16) | (gray << 8) | gray;
                        }

                        outRowBuffer[dstX] = argb;
                    }
                    output.writeRow(dstY);
                }

                srcRow += rowsToRead;
            } finally {
                // Always release the temporary strip bitmap once its pixels are copied.
                stripBitmap.recycle();
            }
        }

        // Ensure enough rows were decoded to cover the full image height.
        if (srcRow < height || output.finalBitmap == null) {
            throw new IllegalArgumentException(getErrorMessage(
                "Incomplete JPEG TIFF strip data",
                "decodedRows", srcRow,
                "expectedRows", height
            ));
        }

        return output.finalBitmap;
    }

    private static boolean tryDecodeSingleStripJpegDirect(byte[] image, int stripStart, int stripByteCount,
                                                          int jpegTablesOffset, int jpegTablesLength,
                                                          int photometric, int samplesPerPixel,
                                                          DecodeOutput output) {
        boolean hasTables = (jpegTablesOffset >= 0 && jpegTablesLength >= 4);
        int tablesStart = jpegTablesOffset;
        int tablesEnd = hasTables ? (jpegTablesOffset + jpegTablesLength) : jpegTablesOffset;
        if (hasTables) {
            int endNoPad = tablesEnd;
            while (endNoPad > tablesStart && image[endNoPad - 1] == 0x00) {
                endNoPad--;
            }
            if (endNoPad - tablesStart >= 2
                && (image[endNoPad - 2] & 0xFF) == 0xFF
                && (image[endNoPad - 1] & 0xFF) == 0xD9) {
                tablesEnd = endNoPad - 2;
            }
            if (tablesEnd - tablesStart >= 2
                && (image[tablesStart] & 0xFF) == 0xFF
                && (image[tablesStart + 1] & 0xFF) == 0xD8) {
                tablesStart += 2;
            }
        }

        int dataStart = stripStart;
        int dataLen = stripByteCount;
        if (dataLen >= 2 && (image[dataStart] & 0xFF) == 0xFF && (image[dataStart + 1] & 0xFF) == 0xD8) {
            dataStart += 2;
            dataLen -= 2;
        }

        boolean stripHasDqt = hasJpegQuantizationTable(image, stripStart, stripStart + stripByteCount);
        boolean injectAdobeRgb = (photometric == 2 && samplesPerPixel == 3
            && (!hasTables || !hasJpegAdobeApp14(image, tablesStart, tablesEnd))
            && !hasJpegAdobeApp14(image, dataStart, dataStart + dataLen));

        // inPreferredConfig=RGB_565 is only a platform hint; preflight direct JPEG decode against
        // worst-case 4 bytes/pixel so an ignored hint cannot spike past the live-set budget.
        long worstDirectBitmapBytes = checkedMultiplyLong(
            checkedMultiplyLong(output.outWidth, output.outHeight, "JPEG direct pixels"), 4L, "JPEG direct bytes");
        if (worstDirectBitmapBytes > MAX_OUTPUT_PIXEL_BYTES) {
            return false;
        }

        PreparedJpegStrip candidate = null;
        boolean triedDirect = false;
        if ((!hasTables || stripHasDqt) && !injectAdobeRgb) {
            triedDirect = true;
            candidate = probeJpegBoundsWithTrim(image, stripStart, stripByteCount, 0L);
        }
        if (candidate == null) {
            candidate = buildAndProbeCombinedJpeg(image, dataStart, dataLen,
                tablesStart, tablesEnd, injectAdobeRgb, worstDirectBitmapBytes);
        }
        if (candidate == null || candidate.nativeWidth != output.outWidth || candidate.nativeHeight != output.outHeight) {
            return false;
        }
        if (worstDirectBitmapBytes + candidate.scratchBufferBytes > MAX_LIVE_DECODE_BYTES) {
            return false;
        }

        BitmapFactory.Options stripOpts = new BitmapFactory.Options();
        stripOpts.inPreferredConfig = output.targetConfig;
        stripOpts.inScaled = false;
        Bitmap decoded = decodeJpegWithEoiTrimFallback(candidate.data, candidate.offset, candidate.length, stripOpts);
        if (decoded == null && triedDirect && candidate.scratchBufferBytes == 0L) {
            candidate = buildAndProbeCombinedJpeg(image, dataStart, dataLen,
                tablesStart, tablesEnd, injectAdobeRgb, worstDirectBitmapBytes);
            if (candidate == null || candidate.nativeWidth != output.outWidth || candidate.nativeHeight != output.outHeight
                || worstDirectBitmapBytes + candidate.scratchBufferBytes > MAX_LIVE_DECODE_BYTES) {
                return false;
            }
            decoded = decodeJpegWithEoiTrimFallback(candidate.data, candidate.offset, candidate.length, stripOpts);
        }
        if (decoded == null) return false;

        // inPreferredConfig is a hint; fall back to row conversion if the platform ignored it.
        output.finalBitmap = decoded;
        long allocatedBytes = decoded.getAllocationByteCount();
        if (decoded.getWidth() == output.outWidth && decoded.getHeight() == output.outHeight
            && decoded.getConfig() == output.targetConfig && allocatedBytes <= MAX_OUTPUT_PIXEL_BYTES
            && allocatedBytes + candidate.scratchBufferBytes <= MAX_LIVE_DECODE_BYTES) {
            return true;
        }
        decoded.recycle();
        output.finalBitmap = null;
        return false;
    }

    private static Bitmap decodeJpegWithEoiTrimFallback(byte[] buf, int offset, int length,
                                                        BitmapFactory.Options opts) {
        Bitmap decoded = BitmapFactory.decodeByteArray(buf, offset, length, opts);
        if (decoded != null) {
            return decoded;
        }
        int trimmedLen = trimAfterJpegEoi(buf, offset, length);
        if (trimmedLen > 0 && trimmedLen < length) {
            return BitmapFactory.decodeByteArray(buf, offset, trimmedLen, opts);
        }
        return null;
    }

    private static PreparedJpegStrip probeJpegBoundsWithTrim(byte[] buf, int offset, int length,
                                                             long scratchBufferBytes) {
        // Parse JPEG SOF markers directly in Java before calling BitmapFactory so bounds preflight
        // never allocates pixel/surface memory (even on hosts/shadows whose inJustDecodeBounds
        // decodes eagerly).
        int[] sofDims = new int[2];
        int sofStatus = parseJpegSofDimensions(buf, offset, offset + length, sofDims);
        if (sofStatus > 0) {
            return new PreparedJpegStrip(buf, offset, length, scratchBufferBytes, sofDims[0], sofDims[1]);
        }
        if (sofStatus < 0) {
            // Valid JPEG streams must carry a SOF marker before SOS/EOI; avoid handing malformed
            // or non-SOF streams to BitmapFactory.
            return null;
        }

        // Rare DNL-defined JPEG (SOF height == 0): fall back to platform bounds decoding.
        BitmapFactory.Options boundsOpts = new BitmapFactory.Options();
        boundsOpts.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(buf, offset, length, boundsOpts);
        if (boundsOpts.outWidth > 0 && boundsOpts.outHeight > 0) {
            return new PreparedJpegStrip(buf, offset, length, scratchBufferBytes,
                boundsOpts.outWidth, boundsOpts.outHeight);
        }

        int trimmedLen = trimAfterJpegEoi(buf, offset, length);
        if (trimmedLen > 0 && trimmedLen < length) {
            boundsOpts.outWidth = 0;
            boundsOpts.outHeight = 0;
            BitmapFactory.decodeByteArray(buf, offset, trimmedLen, boundsOpts);
            if (boundsOpts.outWidth > 0 && boundsOpts.outHeight > 0) {
                return new PreparedJpegStrip(buf, offset, trimmedLen, scratchBufferBytes,
                    boundsOpts.outWidth, boundsOpts.outHeight);
            }
        }

        return null;
    }

    /**
     * Parse native width/height from the JPEG Start-Of-Frame (SOF) marker without allocating pixels.
     *
     * @return {@code 1} when positive width/height were written to {@code outWidthHeight},
     *         {@code 0} when SOF declared {@code height == 0} (DNL-defined height requiring fallback),
     *         {@code -1} when no valid SOF marker was found.
     */
    private static int parseJpegSofDimensions(byte[] buf, int start, int end, int[] outWidthHeight) {
        if (buf == null) return -1;
        if (start < 0) start = 0;
        if (end > buf.length) end = buf.length;
        if (end - start < 4) return -1;

        int pos = start;
        if ((buf[pos] & 0xFF) == 0xFF && (buf[pos + 1] & 0xFF) == 0xD8) {
            pos += 2;
        }

        while (pos + 1 < end) {
            while (pos < end && (buf[pos] & 0xFF) != 0xFF) pos++;
            if (pos >= end) return -1;

            while (pos < end && (buf[pos] & 0xFF) == 0xFF) pos++;
            if (pos >= end) return -1;

            int marker = buf[pos++] & 0xFF;
            if (marker == 0x00) {
                continue;
            }
            if (marker == 0xD9 || marker == 0xDA) {
                return -1;
            }
            if (marker == 0xD8 || marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7)) {
                continue;
            }

            if (pos + 1 >= end) return -1;
            int segLen = ((buf[pos] & 0xFF) << 8) | (buf[pos + 1] & 0xFF);
            if (segLen < 2 || pos + segLen > end) return -1;

            if (isJpegSofMarker(marker)) {
                if (segLen < 8) return -1;
                int height = ((buf[pos + 3] & 0xFF) << 8) | (buf[pos + 4] & 0xFF);
                int width = ((buf[pos + 5] & 0xFF) << 8) | (buf[pos + 6] & 0xFF);
                if (width <= 0) return -1;
                if (height <= 0) return 0; // DNL-defined height
                outWidthHeight[0] = width;
                outWidthHeight[1] = height;
                return 1;
            }

            pos += segLen;
        }

        return -1;
    }

    private static boolean isJpegSofMarker(int marker) {
        return (marker >= 0xC0 && marker <= 0xC3)
            || (marker >= 0xC5 && marker <= 0xC7)
            || (marker >= 0xC9 && marker <= 0xCB)
            || (marker >= 0xCD && marker <= 0xCF);
    }

    private static PreparedJpegStrip buildAndProbeCombinedJpeg(byte[] image, int dataStart, int dataLen,
                                                               int tablesStart, int tablesEnd,
                                                               boolean injectAdobeRgb, long heldLiveBytes) {
        int tablesPayloadLen = Math.max(0, tablesEnd - tablesStart);
        if (tablesPayloadLen == 0 && !injectAdobeRgb) {
            return null;
        }

        int headerLen = 2 + (injectAdobeRgb ? ADOBE_APP14_RGB.length : 0);
        long combinedLenLong = (long) headerLen + tablesPayloadLen + dataLen;
        if (combinedLenLong <= 0 || combinedLenLong > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(getErrorMessage(
                "JPEG strip is too large",
                "tablesPayloadLen", tablesPayloadLen,
                "dataLen", dataLen,
                "combinedLen", combinedLenLong
            ));
        }

        long liveWithCombined = checkedAddLong(heldLiveBytes, combinedLenLong, "JPEG combined strip memory");
        if (liveWithCombined > MAX_LIVE_DECODE_BYTES) {
            throw new IllegalArgumentException(getErrorMessage(
                "JPEG strip assembly exceeds memory budget",
                "heldLiveBytes", heldLiveBytes,
                "combinedLen", combinedLenLong,
                "maxLiveDecodeBytes", MAX_LIVE_DECODE_BYTES
            ));
        }

        byte[] combined = new byte[(int) combinedLenLong];
        int pos = 0;
        combined[pos++] = (byte) 0xFF;
        combined[pos++] = (byte) 0xD8;
        if (injectAdobeRgb) {
            System.arraycopy(ADOBE_APP14_RGB, 0, combined, pos, ADOBE_APP14_RGB.length);
            pos += ADOBE_APP14_RGB.length;
        }
        if (tablesPayloadLen > 0) {
            System.arraycopy(image, tablesStart, combined, pos, tablesPayloadLen);
            pos += tablesPayloadLen;
        }
        System.arraycopy(image, dataStart, combined, pos, dataLen);

        return probeJpegBoundsWithTrim(combined, 0, combined.length, combinedLenLong);
    }

    private static Bitmap decodePreparedJpegStrip(int stripIndex, PreparedJpegStrip strip,
                                                  int srcRow, int sampleSize, long outputLiveBytes) {
        long baseLiveBytes = checkedAddLong(outputLiveBytes, strip.scratchBufferBytes, "JPEG base live bytes");
        int stripSampleSize = chooseJpegStripSampleSize(
            strip.nativeWidth, strip.nativeHeight, srcRow, sampleSize, baseLiveBytes);
        if (stripSampleSize < 1) {
            throw new IllegalArgumentException(getErrorMessage(
                "JPEG strip exceeds memory budget",
                "stripIndex", stripIndex,
                "stripWidth", strip.nativeWidth,
                "stripHeight", strip.nativeHeight,
                "sampleSize", sampleSize,
                "baseLiveBytes", baseLiveBytes,
                "maxLiveDecodeBytes", MAX_LIVE_DECODE_BYTES
            ));
        }

        BitmapFactory.Options stripOpts = new BitmapFactory.Options();
        stripOpts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        stripOpts.inScaled = false;
        if (stripSampleSize > 1) {
            stripOpts.inSampleSize = stripSampleSize;
        }
        return decodeJpegWithEoiTrimFallback(strip.data, strip.offset, strip.length, stripOpts);
    }

    /**
     * Pick a power-of-two {@code inSampleSize} for a JPEG strip that respects {@link #MAX_LIVE_DECODE_BYTES},
     * {@link #MAX_BITMAP_DIMENSION}, and {@link #MAX_ROW_BUFFER_BYTES}, or return {@code -1} if the strip
     * cannot fit within budget even at the highest allowed power-of-two sample factor.
     * {@code baseLiveBytes} includes the output Bitmap, its ARGB row and any assembled JPEG stream.
     */
    static int chooseJpegStripSampleSize(int stripWidth, int stripHeight,
                                         int srcRow, int requestedSampleSize,
                                         long baseLiveBytes) {
        if (stripWidth <= 0 || stripHeight <= 0 || requestedSampleSize <= 0) {
            return -1;
        }

        int maxAllowedPowerOfTwo = Integer.highestOneBit(requestedSampleSize);

        // Prefer the highest aligned power-of-two sample factor when it fits; fall back to smaller
        // aligned factors for short/unaligned strips if they still fit within budget.
        int candidate = maxAllowedPowerOfTwo;
        while (candidate > 1 && (srcRow % candidate != 0 || stripHeight < candidate || stripWidth < candidate)) {
            candidate >>>= 1;
        }

        if (isJpegStripDecodeWithinBudget(stripWidth, stripHeight, candidate, baseLiveBytes)) {
            return candidate;
        }

        // If the aligned factor was too small for budget (e.g. tall unaligned strip), scale up by
        // powers of two up to maxAllowedPowerOfTwo until it fits.
        int scaled = Math.max(1, candidate);
        while (scaled < maxAllowedPowerOfTwo) {
            scaled <<= 1;
            if (isJpegStripDecodeWithinBudget(stripWidth, stripHeight, scaled, baseLiveBytes)) {
                return scaled;
            }
        }

        return -1;
    }

    private static boolean isJpegStripDecodeWithinBudget(int stripWidth, int stripHeight,
                                                         int stripSampleSize, long baseLiveBytes) {
        long estW = Math.max(1L, ((long) stripWidth + stripSampleSize - 1L) / stripSampleSize);
        long estH = Math.max(1L, ((long) stripHeight + stripSampleSize - 1L) / stripSampleSize);
        if (estW > MAX_BITMAP_DIMENSION || estH > MAX_BITMAP_DIMENSION) {
            return false;
        }
        long estRowBytes = estW * 4L;
        if (estRowBytes > MAX_ROW_BUFFER_BYTES) {
            return false;
        }
        if (estH > Long.MAX_VALUE / estRowBytes) {
            return false;
        }
        long estBitmapBytes = estRowBytes * estH;
        if (estBitmapBytes > MAX_OUTPUT_PIXEL_BYTES) {
            return false;
        }
        if (baseLiveBytes > MAX_LIVE_DECODE_BYTES) {
            return false;
        }
        long remaining = MAX_LIVE_DECODE_BYTES - baseLiveBytes;
        return estBitmapBytes <= remaining && estRowBytes <= (remaining - estBitmapBytes);
    }

    /// Has JPEG Define Quantization Table (DQT, `0xFF 0xDB`)
    private static boolean hasJpegQuantizationTable(byte[] buf, int start, int end) {
        if (buf == null) return false;

        // Clamp scan bounds to the buffer range.
        if (start < 0) start = 0;
        if (end > buf.length) end = buf.length;
        if (start >= end) return false;

        int pos = start;
        // Skip leading Start of Image (SOI, `0xFF 0xD8`) if present.
        if (pos + 1 < end && (buf[pos] & 0xFF) == 0xFF && (buf[pos + 1] & 0xFF) == 0xD8) {
            pos += 2;
        }

        while (pos + 1 < end) {
            // Scan forward to the next marker prefix byte.
            while (pos < end && (buf[pos] & 0xFF) != 0xFF) pos++;
            if (pos >= end) return false;

            // Skip any `0xFF` fill bytes before the marker type byte.
            while (pos < end && (buf[pos] & 0xFF) == 0xFF) pos++;
            if (pos >= end) return false;

            int marker = buf[pos++] & 0xFF;
            // Ignore stuffed zero bytes or invalid `0x00` marker payloads rather than treating them
            // as length-prefixed segments.
            if (marker == 0x00) {
                continue;
            }
            // DQT (`0xDB`) found before scan data.
            if (marker == 0xDB) {
                return true;
            }
            // Stop at EOI (`0xD9`) or SOS (`0xDA`) since entropy-coded scan follows SOS.
            if (marker == 0xD9 || marker == 0xDA) {
                return false;
            }
            // Markers without a segment length field (SOI, TEM, RST0..RST7).
            if (marker == 0xD8 || marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7)) {
                continue;
            }
            // Read big-endian segment length (includes the 2 length bytes) and advance past the segment.
            if (pos + 1 >= end) return false;
            int segLen = ((buf[pos] & 0xFF) << 8) | (buf[pos + 1] & 0xFF);
            if (segLen < 2 || pos + segLen > end) return false;
            pos += segLen;
        }

        return false;
    }

    /// Trim after JPEG End of Image (EOI, `0xFF 0xD9`).
    private static int trimAfterJpegEoi(byte[] buf, int start, int length) {
        if (buf == null || length < 4 || start < 0 || (long) start + length > buf.length) {
            return length;
        }

        // Skip leading Start of Image (SOI, `0xFF 0xD8`) if present.
        if ((buf[start] & 0xFF) != 0xFF || (buf[start + 1] & 0xFF) != 0xD8) {
            return length;
        }

        int end = start + length;
        int pos = start + 2;

        while (pos + 1 < end) {
            // Scan forward to the next marker prefix byte.
            while (pos < end && (buf[pos] & 0xFF) != 0xFF) pos++;
            if (pos >= end) return length;

            // Skip any `0xFF` fill bytes before the marker type byte.
            while (pos < end && (buf[pos] & 0xFF) == 0xFF) pos++;
            if (pos >= end) return length;

            int marker = buf[pos++] & 0xFF;

            // Return length up to and including End of Image (EOI, `0xFF 0xD9`).
            if (marker == 0xD9) {
                return pos - start;
            }

            if (marker == 0xDA) {
                // Read SOS segment length and skip SOS header before entropy scan.
                if (pos + 1 >= end) return length;
                int sosLen = ((buf[pos] & 0xFF) << 8) | (buf[pos + 1] & 0xFF);
                if (sosLen < 2 || pos + sosLen > end) return length;

                int i = pos + sosLen; // Start of entropy-coded scan data.
                while (i + 1 < end) {
                    // Advance through regular entropy payload bytes until a `0xFF` marker prefix.
                    if ((buf[i] & 0xFF) != 0xFF) {
                        i++;
                        continue;
                    }

                    int next = buf[i + 1] & 0xFF;
                    // Found EOI inside/after scan, return trimmed length including `0xFF 0xD9`.
                    if (next == 0xD9) {
                        return (i + 2) - start;
                    }
                    if (next == 0x00 || (next >= 0xD0 && next <= 0xD7)) {
                        i += 2; // Stuffed byte or RST marker.
                        continue;
                    }
                    if (next == 0xFF) {
                        i++; // Fill byte.
                        continue;
                    }

                    // Any other marker in entropy-coded scan data has no length field or indicates
                    // scan termination/corruption, advance past the 2-byte marker without jumping by length.
                    i += 2;
                }

                return length;
            }

            // Markers without a segment length field (SOI, TEM, RST0..RST7).
            if (marker == 0xD8 || marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7)) {
                continue;
            }

            // Read big-endian segment length and advance past the segment.
            if (pos + 1 >= end) return length;
            int segLen = ((buf[pos] & 0xFF) << 8) | (buf[pos + 1] & 0xFF);
            if (segLen < 2 || pos + segLen > end) return length;
            pos += segLen; // segLen includes the 2 length bytes
        }

        return length;
    }

    /// Has JPEG adobe APP14 marker. See also [#ADOBE_APP14_RGB].
    private static boolean hasJpegAdobeApp14(byte[] buf, int start, int end) {
        if (buf == null) return false;

        // Clamp scan bounds to the buffer range.
        if (start < 0) start = 0;
        if (end > buf.length) end = buf.length;
        if (start >= end) return false;

        int pos = start;

        // Skip leading SOI (`0xFF 0xD8`) if present.
        if (pos + 1 < end && (buf[pos] & 0xFF) == 0xFF && (buf[pos + 1] & 0xFF) == 0xD8) {
            pos += 2;
        }

        while (pos + 3 < end) {
            // Scan forward to the next marker prefix byte.
            while (pos < end && (buf[pos] & 0xFF) != 0xFF) pos++;
            if (pos >= end) return false;

            // Skip any `0xFF` fill bytes before the marker type byte.
            while (pos < end && (buf[pos] & 0xFF) == 0xFF) pos++;
            if (pos >= end) return false;

            int marker = buf[pos++] & 0xFF;

            // Ignore stuffed zero bytes or invalid `0x00` marker payloads rather than treating them
            // as length-prefixed segments.
            if (marker == 0x00) {
                continue;
            }

            // Markers without length.
            if (marker == 0xD8 || marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7)) {
                continue;
            }

            // EOI or SOS reached before APP14.
            if (marker == 0xD9 || marker == 0xDA) {
                return false;
            }

            // Read big-endian segment length (includes the 2 length bytes).
            if (pos + 1 >= end) return false;
            int segLen = ((buf[pos] & 0xFF) << 8) | (buf[pos + 1] & 0xFF);
            pos += 2;

            // Validate segment length and remaining payload bounds.
            if (segLen < 2) return false;
            int payloadLen = segLen - 2;
            if (pos + payloadLen > end) return false;

            // APP14 with "Adobe" signature.
            if (marker == 0xEE && payloadLen >= 12) {
                if (buf[pos] == 'A' && buf[pos + 1] == 'd' && buf[pos + 2] == 'o'
                    && buf[pos + 3] == 'b' && buf[pos + 4] == 'e') {
                    return true;
                }
            }

            // Advance past this segment's payload to the next marker.
            pos += payloadLen;
        }

        return false;
    }

    /**
     * Streaming PackBits strip reader that decodes directly into a single reusable row buffer
     * and fast-forwards over skipped non-sampled rows without allocating a full-strip buffer.
     * Supports runs spanning across row boundaries while enforcing exact strip-length and
     * overflow/truncation checks.
     */
    private static final class PackBitsStripReader {
        private byte[] src;
        private int srcPos;
        private int srcEnd;
        private int srcLength;
        private long expectedBytes;
        private long decodedBytes;
        private int pendingLiteral;
        private int pendingRepeat;
        private byte repeatValue;

        void reset(byte[] src, int srcOffset, int srcLength, long expectedBytes) {
            this.src = src;
            this.srcPos = srcOffset;
            this.srcEnd = srcOffset + srcLength;
            this.srcLength = srcLength;
            this.expectedBytes = expectedBytes;
            this.decodedBytes = 0L;
            this.pendingLiteral = 0;
            this.pendingRepeat = 0;
            this.repeatValue = 0;
        }

        void readBytes(byte[] dst, int length) {
            int dstPos = 0;
            while (dstPos < length) {
                if (pendingLiteral == 0 && pendingRepeat == 0) {
                    loadNextRun();
                }

                if (pendingLiteral > 0) {
                    int step = Math.min(length - dstPos, pendingLiteral);
                    System.arraycopy(src, srcPos, dst, dstPos, step);
                    srcPos += step;
                    dstPos += step;
                    pendingLiteral -= step;
                    decodedBytes += step;
                } else if (pendingRepeat > 0) {
                    int step = Math.min(length - dstPos, pendingRepeat);
                    Arrays.fill(dst, dstPos, dstPos + step, repeatValue);
                    dstPos += step;
                    pendingRepeat -= step;
                    decodedBytes += step;
                }
            }
        }

        void skipBytes(long length) {
            long remaining = length;
            while (remaining > 0L) {
                if (pendingLiteral == 0 && pendingRepeat == 0) {
                    loadNextRun();
                }

                if (pendingLiteral > 0) {
                    int step = (int) Math.min(remaining, pendingLiteral);
                    srcPos += step;
                    pendingLiteral -= step;
                    decodedBytes += step;
                    remaining -= step;
                } else if (pendingRepeat > 0) {
                    int step = (int) Math.min(remaining, pendingRepeat);
                    pendingRepeat -= step;
                    decodedBytes += step;
                    remaining -= step;
                }
            }
        }

        private void loadNextRun() {
            while (srcPos < srcEnd) {
                byte header = src[srcPos++];
                if (header >= 0) {
                    // Header `0...127`: copy the next `(header + 1)` literal bytes verbatim.
                    int count = header + 1;
                    if (srcPos + count > srcEnd || count > expectedBytes - decodedBytes) {
                        throw new IllegalArgumentException(getErrorMessage(
                            "Corrupt or overflowing PackBits literal run",
                            "srcPos", srcPos,
                            "count", count,
                            "srcEnd", srcEnd,
                            "dstPos", decodedBytes,
                            "expectedBytes", expectedBytes
                        ));
                    }
                    pendingLiteral = count;
                    return;
                } else if (header != -128) {
                    // Header `-127...-1`: repeat the next single byte `(-header + 1)` times.
                    // Header `-128` (`0x80`) is a PackBits no-op and is skipped.
                    int count = -header + 1;
                    if (srcPos >= srcEnd || count > expectedBytes - decodedBytes) {
                        throw new IllegalArgumentException(getErrorMessage(
                            "Corrupt or overflowing PackBits repeat run",
                            "srcPos", srcPos,
                            "count", count,
                            "srcEnd", srcEnd,
                            "dstPos", decodedBytes,
                            "expectedBytes", expectedBytes
                        ));
                    }
                    repeatValue = src[srcPos++];
                    pendingRepeat = count;
                    return;
                }
            }

            throw new IllegalArgumentException(getErrorMessage(
                "Truncated PackBits strip data",
                "decodedBytes", decodedBytes,
                "expectedBytes", expectedBytes,
                "srcLength", srcLength
            ));
        }
    }

    ////
    /// Unpremultiplies a single 8-bit color channel component by an 8-bit alpha value.
    ///
    /// For non-opaque pixels (`0 < alpha < 255`), scales the component back to straight
    /// (unpremultiplied) space using rounded integer division and clamps the result
    /// to `255`.
    ////
    private static int unpremultiplyComponent(int component, int alpha) {
        if (alpha <= 0) {
            return 0;
        }
        if (alpha >= 255) {
            return component;
        }
        return Math.min(255, (component * 255 + (alpha / 2)) / alpha);
    }

    private static int readSampleByte(byte[] buf, int offset, boolean lsbFirst) {
        int value = buf[offset] & 0xFF;
        return lsbFirst ? (BIT_REVERSE_TABLE[value] & 0xFF) : value;
    }

    /// Rounded scaling from [0..65535] -> [0..255].
    private static int scaleUInt16To8(int value16) {
        return (value16 * 255 + 32767) / 65535;
    }

    private static long checkedAddLong(long a, long b, String label) {
        if (a < 0 || b < 0 || a > Long.MAX_VALUE - b) {
            throw new IllegalArgumentException(getErrorMessage(
                label + " is too large",
                "a", a,
                "b", b
            ));
        }
        return a + b;
    }

    private static long checkedMultiplyLong(long a, long b, String label) {
        if (a < 0 || b < 0) {
            throw new IllegalArgumentException(getErrorMessage(
                "Invalid " + label,
                "a", a,
                "b", b
            ));
        }

        if (a == 0 || b == 0) {
            return 0;
        }

        if (a > Long.MAX_VALUE / b) {
            throw new IllegalArgumentException(getErrorMessage(
                label + " is too large",
                "a", a,
                "b", b
            ));
        }

        return a * b;
    }

    private static int typeSize(int type) {
        switch (type) {
            case TYPE_BYTE:
            case TYPE_UNDEFINED:
                return 1;
            case TYPE_SHORT:
                return 2;
            case TYPE_LONG:
                return 4;
            default:
                return -1;
        }
    }

    private static int readUInt16(ByteBuffer buffer) {
        ensureRemaining(buffer, 2, "uint16");
        return buffer.getShort() & 0xFFFF;
    }

    private static int readUInt16FromArray(byte[] buf, int offset, boolean bigEndian, boolean lsbFirst) {
        int b0 = readSampleByte(buf, offset, lsbFirst);
        int b1 = readSampleByte(buf, offset + 1, lsbFirst);
        return bigEndian ? ((b0 << 8) | b1) : ((b1 << 8) | b0);
    }

    private static long readUInt32(ByteBuffer buffer) {
        ensureRemaining(buffer, 4, "uint32");
        return buffer.getInt() & 0xFFFFFFFFL;
    }

    private static int resolveByteSliceOffset(int type, long countLong,
                                              int valueFieldPos, int rawValueOrOffset,
                                              int tiffLength, int maxCount, String tagName) {
        if (type != TYPE_BYTE && type != TYPE_UNDEFINED) {
            throw new IllegalArgumentException(getErrorMessage(
                "Unsupported TIFF field type",
                "tag", tagName,
                "type", type
            ));
        }

        if (countLong <= 0 || countLong > maxCount) {
            throw new IllegalArgumentException(getErrorMessage(
                "Invalid or oversized count",
                "tag", tagName,
                "count", countLong,
                "maxCount", maxCount
            ));
        }

        int count = (int) countLong;
        if (count <= 4) {
            if (valueFieldPos < 0 || valueFieldPos + 4 > tiffLength) {
                throw new IllegalArgumentException(getErrorMessage(
                    "Inline value out of bounds",
                    "tag", tagName,
                    "valueFieldPos", valueFieldPos,
                    "tiffLength", tiffLength
                ));
            }
            return valueFieldPos;
        }

        long dataOffset = rawValueOrOffset & 0xFFFFFFFFL;
        long dataEnd = dataOffset + (long) count;
        if (dataEnd < dataOffset || dataEnd > tiffLength || dataOffset > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(getErrorMessage(
                "Value offset out of bounds",
                "tag", tagName,
                "dataOffset", dataOffset,
                "dataEnd", dataEnd,
                "tiffLength", tiffLength
            ));
        }
        return (int) dataOffset;
    }

    private static int readScalarIntValue(ByteBuffer tiff, int type, long count,
                                          int valueFieldPos, int tiffLength, String tagName) {
        long value = readScalarUInt32Value(tiff, type, count, valueFieldPos, tiffLength, tagName);
        if (value > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(getErrorMessage(
                tagName + " value too large",
                "value", value,
                "max", Integer.MAX_VALUE
            ));
        }
        return (int) value;
    }

    private static long readScalarUInt32Value(ByteBuffer tiff, int type, long count,
                                              int valueFieldPos, int tiffLength, String tagName) {
        int typeSize = typeSize(type);
        if (typeSize < 0) {
            throw new IllegalArgumentException(getErrorMessage(
                "Unsupported TIFF field type",
                "tag", tagName,
                "type", type
            ));
        }
        if (count != 1L) {
            throw new IllegalArgumentException(getErrorMessage(
                tagName + " must have exactly one value",
                "count", count
            ));
        }
        if (valueFieldPos < 0 || valueFieldPos + 4 > tiffLength) {
            throw new IllegalArgumentException(getErrorMessage(
                "Inline value out of bounds",
                "tag", tagName,
                "valueFieldPos", valueFieldPos,
                "tiffLength", tiffLength
            ));
        }

        // Scalar BYTE/SHORT/LONG/UNDEFINED (1..4 bytes) always fits inline in the 4-byte value field.
        ByteBuffer src = tiff.duplicate().order(tiff.order());
        src.position(valueFieldPos);
        return readSingleUInt32(src, type, tagName);
    }

    private static int[] readIntValues(ByteBuffer tiff, int type, long countLong,
                                       int valueFieldPos, int rawValueOrOffset,
                                       int tiffLength, int maxCount, String tagName) {
        int typeSize = typeSize(type);
        if (typeSize < 0) {
            throw new IllegalArgumentException(getErrorMessage(
                "Unsupported TIFF field type",
                "tag", tagName,
                "type", type
            ));
        }

        if (countLong <= 0 || countLong > maxCount) {
            throw new IllegalArgumentException(getErrorMessage(
                "Invalid or oversized count",
                "tag", tagName,
                "count", countLong,
                "maxCount", maxCount
            ));
        }

        long totalBytes = checkedMultiplyLong(countLong, typeSize, tagName + " field byte size");
        if (totalBytes > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(getErrorMessage(
                "Field too large",
                "tag", tagName,
                "count", countLong,
                "typeSize", typeSize,
                "totalBytes", totalBytes
            ));
        }

        // `ByteBuffer.duplicate()` shares the same backing array, but resets byte order to big-endian.
        ByteBuffer src = tiff.duplicate().order(tiff.order());
        if (totalBytes <= 4L) {
            if (valueFieldPos < 0 || valueFieldPos + 4 > tiffLength) {
                throw new IllegalArgumentException(getErrorMessage(
                    "Inline value out of bounds",
                    "tag", tagName,
                    "valueFieldPos", valueFieldPos,
                    "tiffLength", tiffLength
                ));
            }
            src.position(valueFieldPos);
        } else {
            long dataOffset = rawValueOrOffset & 0xFFFFFFFFL;
            long dataEnd = dataOffset + totalBytes;
            if (dataEnd < dataOffset || dataEnd > tiffLength || dataOffset > Integer.MAX_VALUE) {
                throw new IllegalArgumentException(getErrorMessage(
                    "Value offset out of bounds",
                    "tag", tagName,
                    "dataOffset", dataOffset,
                    "dataEnd", dataEnd,
                    "tiffLength", tiffLength
                ));
            }
            src.position((int) dataOffset);
        }

        int count = (int) countLong;
        int[] values = new int[count];
        for (int i = 0; i < count; i++) {
            long raw = readSingleUInt32(src, type, tagName);
            if (raw > Integer.MAX_VALUE) {
                throw new IllegalArgumentException(getErrorMessage(
                    tagName + " value too large",
                    "index", i,
                    "value", raw,
                    "max", Integer.MAX_VALUE
                ));
            }
            values[i] = (int) raw;
        }

        return values;
    }

    private static long readSingleUInt32(ByteBuffer src, int type, String tagName) {
        switch (type) {
            case TYPE_BYTE:
            case TYPE_UNDEFINED:
                ensureRemaining(src, 1, tagName);
                return src.get() & 0xFFL;
            case TYPE_SHORT:
                ensureRemaining(src, 2, tagName);
                return src.getShort() & 0xFFFFL;
            case TYPE_LONG:
                ensureRemaining(src, 4, tagName);
                return src.getInt() & 0xFFFFFFFFL;
            default:
                throw new IllegalArgumentException(getErrorMessage(
                    "Unsupported TIFF field type",
                    "tag", tagName,
                    "type", type
                ));
        }
    }

    private static void ensureRemaining(ByteBuffer buffer, int needed, String what) {
        if (buffer.remaining() < needed) {
            throw new IllegalArgumentException(getErrorMessage(
                "Truncated TIFF while reading " + what,
                "remaining", buffer.remaining(),
                "needed", needed
            ));
        }
    }

    private static String getErrorMessage(String message, Object... keyValues) {
        if (message == null) message = "";

        if (keyValues == null || keyValues.length == 0) {
            return message;
        }
        if ((keyValues.length & 1) != 0) {
            return message + ": invalidKeyValuePairs=true, keyValuesLength=" + keyValues.length;
        }

        StringBuilder builder = new StringBuilder(message).append(": ");
        for (int i = 0; i < keyValues.length; i += 2) {
            if (i > 0) {
                builder.append(", ");
            }
            builder.append(String.valueOf(keyValues[i])).append('=').append(String.valueOf(keyValues[i + 1]));
        }

        return builder.toString();
    }

}
