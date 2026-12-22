package com.termux.terminal.image.format.tiff;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import android.graphics.BitmapFactory;

import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

public class TiffImageBudgetTest {

    @Test
    public void chooseJpegStripSampleSizeEnforcesLiveSetBudgetAndAlignment() {
        // Malicious 8192x8192 JPEG strip inside an unsampled 256x256 TIFF (256 MiB > 36 MiB).
        assertEquals(-1, TiffImage.chooseJpegStripSampleSize(8192, 8192, 0, 1, 256L * 256L * 4L));

        // Legitimate 16384x16384 JPEG strip with sampleSize=128 -> picks 128 (128x128 = 64 KiB).
        assertEquals(128, TiffImage.chooseJpegStripSampleSize(16384, 16384, 0, 128, 128L * 128L * 4L));

        // Small unaligned strip (height=3, srcRow=3, sampleSize=4) stays at 1 for exact row sampling.
        assertEquals(1, TiffImage.chooseJpegStripSampleSize(16, 3, 3, 4, 64L));

        // Tall unaligned strip (8192x4095, srcRow=4095, sampleSize=16): scale=2 fits (32 MiB + 1 MiB <= 36 MiB).
        assertEquals(2, TiffImage.chooseJpegStripSampleSize(8192, 4095, 4095, 16, 512L * 512L * 4L));

        // Taller unaligned strip (8192x8191, srcRow=8191, sampleSize=16): scale=2 is 64 MiB (over budget),
        // so planner must scale up to 4 (2048x2048 = 16 MiB).
        int scaled = TiffImage.chooseJpegStripSampleSize(8192, 8191, 8191, 16, 512L * 512L * 4L);
        assertEquals(4, scaled);

        // Strip whose minimum allowed downsampled size still exceeds remaining live budget is rejected.
        assertEquals(-1, TiffImage.chooseJpegStripSampleSize(8192, 8192, 0, 2, 16L * 1024L * 1024L));
    }

    @Test
    public void jpegLiveSetIncludesBothTheOutputRowAndTheStripRow() {
        long rowBytes = 2048L * 4L;
        long outputLiveBytes = TiffImage.MAX_OUTPUT_PIXEL_BYTES + rowBytes;
        // Exactly 36 MiB: 32 MiB output + 1 output row + 510 strip rows + 1 strip row.
        assertEquals(1, TiffImage.chooseJpegStripSampleSize(2048, 510, 0, 1, outputLiveBytes));
        assertEquals(-1, TiffImage.chooseJpegStripSampleSize(2048, 511, 0, 1, outputLiveBytes));
        // An unaligned second strip must switch from 1 to 2 to recover that row's space.
        assertEquals(2, TiffImage.chooseJpegStripSampleSize(2048, 511, 1, 2, outputLiveBytes));
    }

    @Test
    public void packBitsLiveSetIncludesTheOutputRowBeforeCheckingCumulativeWork() {
        // 16-bit RGBA at sample size 32: 4 MiB input row, 64 KiB ARGB output row.
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = 32;
        byte[] atLimit = minimalHeader(524288, 511 * 32, 32773, 4, 16, 2);
        IllegalArgumentException atLimitError = assertThrows(IllegalArgumentException.class,
            () -> TiffImage.decodeByteArray(atLimit, 0, atLimit.length, options));
        // 511 output rows + scratch row = 32 MiB. Only the separate 1 GiB work cap rejects it.
        assertTrue(atLimitError.getMessage(), atLimitError.getMessage().contains("PackBits decompressed data"));

        byte[] overLimit = minimalHeader(524288, 512 * 32, 32773, 4, 16, 2);
        IllegalArgumentException overLimitError = assertThrows(IllegalArgumentException.class,
            () -> TiffImage.decodeByteArray(overLimit, 0, overLimit.length, options));
        assertTrue(overLimitError.getMessage(), overLimitError.getMessage().contains("PackBits live memory"));
    }

    @Test
    public void ifdTagCountLimitsAndMultiplicationOverflowsAreRejectedBeforeAllocation() {
        // Scalar tag with huge count (ImageWidth count=10_000_000, type=BYTE).
        byte[] hugeScalar = singleEntryIfd(256, 1, 10_000_000, 0);
        assertThrows(IllegalArgumentException.class,
            () -> TiffImage.decodeByteArray(hugeScalar, 0, hugeScalar.length, null));

        // StripOffsets exceeding MAX_STRIP_COUNT.
        byte[] hugeStrips = singleEntryIfd(273, 4, TiffImage.MAX_STRIP_COUNT + 1, 0);
        assertThrows(IllegalArgumentException.class,
            () -> TiffImage.decodeByteArray(hugeStrips, 0, hugeStrips.length, null));

        // BitsPerSample exceeding MAX_SAMPLES_TAG_COUNT.
        byte[] hugeBps = singleEntryIfd(258, 3, TiffImage.MAX_SAMPLES_TAG_COUNT + 1, 0);
        assertThrows(IllegalArgumentException.class,
            () -> TiffImage.decodeByteArray(hugeBps, 0, hugeBps.length, null));

        byte[] hugeFormat = singleEntryIfd(339, 3, TiffImage.MAX_SAMPLES_TAG_COUNT + 1, 0);
        IllegalArgumentException formatError = assertThrows(IllegalArgumentException.class,
            () -> TiffImage.decodeByteArray(hugeFormat, 0, hugeFormat.length, null));
        assertTrue(formatError.getMessage(), formatError.getMessage().contains("oversized count"));
        assertTrue(formatError.getMessage(), formatError.getMessage().contains("SampleFormat"));

        // JPEGTables exceeding MAX_JPEG_TABLES_BYTES.
        byte[] hugeTables = singleEntryIfd(347, 7, TiffImage.MAX_JPEG_TABLES_BYTES + 1, 0);
        assertThrows(IllegalArgumentException.class,
            () -> TiffImage.decodeByteArray(hugeTables, 0, hugeTables.length, null));

        // Dimension multiplication overflow (width = 600_000_000, samples = 4, bitDepth = 16 -> stride overflow).
        byte[] strideOverflow = minimalHeader(600_000_000, 1, 1, 4, 16, 2);
        assertThrows(IllegalArgumentException.class,
            () -> TiffImage.decodeByteArray(strideOverflow, 0, strideOverflow.length, null));
    }

    private static byte[] singleEntryIfd(int tag, int type, int count, int valueOrOffset) {
        ByteBuffer buf = ByteBuffer.allocate(8 + 2 + 12 + 4).order(ByteOrder.LITTLE_ENDIAN);
        buf.putShort((short) 0x4949).putShort((short) 42).putInt(8).putShort((short) 1);
        buf.putShort((short) tag).putShort((short) type).putInt(count).putInt(valueOrOffset);
        buf.putInt(0);
        return buf.array();
    }

    private static byte[] minimalHeader(int width, int height, int compression, int samples, int bits, int photometric) {
        int stripOffset = 8 + 2 + 10 * 12 + 4;
        ByteBuffer buf = ByteBuffer.allocate(stripOffset + 1).order(ByteOrder.LITTLE_ENDIAN);
        buf.putShort((short) 0x4949).putShort((short) 42).putInt(8).putShort((short) 10);
        putEntry(buf, 256, 4, width);
        putEntry(buf, 257, 4, height);
        putEntry(buf, 258, 3, bits);
        putEntry(buf, 259, 3, compression);
        putEntry(buf, 262, 3, photometric);
        putEntry(buf, 273, 4, stripOffset);
        putEntry(buf, 277, 3, samples);
        putEntry(buf, 278, 4, height);
        putEntry(buf, 279, 4, 1);
        putEntry(buf, 284, 3, 1);
        buf.putInt(0);
        buf.put((byte) 0);
        return buf.array();
    }

    private static void putEntry(ByteBuffer buf, int tag, int type, int value) {
        buf.putShort((short) tag).putShort((short) type).putInt(1);
        if (type == 3) {
            buf.putShort((short) value).putShort((short) 0);
        } else {
            buf.putInt(value);
        }
    }
}
