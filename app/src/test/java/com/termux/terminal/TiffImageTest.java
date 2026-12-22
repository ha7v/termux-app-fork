package com.termux.terminal;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import com.termux.terminal.image.format.tiff.TiffImage;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class, sdk = 28)
public class TiffImageTest {
    private static final String JPEG_2X2_BASE64 =
        "/9j/4AAQSkZJRgABAgAAAQABAAD/2wBDAAgGBgcGBQgHBwcJCQgKDBQNDAsLDBkSEw8UHRofHh0aHBwgJC4nICIsIxwcKDcpLDAxNDQ0Hyc5PTgyPC4zNDL/2wBDAQkJCQwLDBgNDRgyIRwhMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjL/wAARCAACAAIDASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAECAxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq8vP09fb3+Pn6/9oADAMBAAIRAxEAPwDmqKKK+SP0g//Z";

    @Test
    public void uncompressedRgbSupportsBothByteOrdersAndSlicedInput() throws Throwable {
        int[] expected = {0xFFFF0000, 0xFF00FF00, 0xFF0000FF, 0xFFFFFFFF};
        byte[] rgb = {(byte) 255, 0, 0, 0, (byte) 255, 0, 0, 0, (byte) 255,
            (byte) 255, (byte) 255, (byte) 255};
        for (ByteOrder order : new ByteOrder[]{ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN}) {
            byte[] image = tiff(order, 2, 2, 1, 3, 8, 2, 2, rgb);
            byte[] sliced = new byte[image.length + 9];
            System.arraycopy(image, 0, sliced, 5, image.length);
            assertTrue(TiffImage.isTiff(sliced, 5, image.length));
            assertFalse(TiffImage.isTiff(sliced, 0, image.length));
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            assertNull(TerminalBitmap.decodeByteArray(sliced, 5, image.length, bounds));
            assertEquals(2, bounds.outWidth);
            assertEquals(2, bounds.outHeight);
            assertEquals("image/tiff", bounds.outMimeType);
            assertPixels(TerminalBitmap.decodeByteArray(sliced, 5, image.length), 2, 2, expected);
        }
    }

    @Test
    public void sampleFormatIsCheckedForEveryChannelBeforeBoundsAndPixelDecode() throws Throwable {
        byte[] gray16 = {0, (byte) 0x80};
        for (int format : new int[]{0, 2, 3, 4, 5}) {
            // Use a supported bit depth so rejection cannot come from BitsPerSample.
            assertInvalidSampleFormat(tiffWithTags(ByteOrder.LITTLE_ENDIAN, 1, 1, 1, 1, 16, 1, 1,
                1, new int[]{format}, gray16));
        }
        assertInvalidSampleFormat(tiffWithTags(ByteOrder.LITTLE_ENDIAN, 1, 1, 1, 1, 32, 1, 1,
            1, new int[]{3}, new byte[]{0, 0, (byte) 0x80, 0x3F})); // IEEE float 1.0
        byte[] unsigned = tiffWithTags(ByteOrder.LITTLE_ENDIAN, 1, 1, 1, 1, 16, 1, 1,
            1, new int[]{1}, gray16);
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        assertNull(TerminalBitmap.decodeByteArray(unsigned, 0, unsigned.length, bounds));
        assertEquals(1, bounds.outWidth);
        assertEquals(1, bounds.outHeight);
        assertPixels(TerminalBitmap.decodeByteArray(unsigned, 0, unsigned.length), 1, 1, gray(128));

        byte[] rgb = {10, 20, 30};
        for (int[] formats : new int[][]{{1}, {1, 1, 1}}) {
            byte[] image = tiffWithTags(ByteOrder.BIG_ENDIAN, 1, 1, 1, 3, 8, 2, 1, 1, formats, rgb);
            assertPixels(TerminalBitmap.decodeByteArray(image, 0, image.length), 1, 1, 0xFF0A141E);
        }
        // Wrong count and a non-unsigned final channel, respectively.
        for (int[] formats : new int[][]{{1, 1}, {1, 1, 2}}) {
            assertInvalidSampleFormat(tiffWithTags(ByteOrder.BIG_ENDIAN, 1, 1, 1, 3, 8, 2, 1, 1, formats, rgb));
        }
    }

    private static void assertInvalidSampleFormat(byte[] image) {
        for (boolean boundsOnly : new boolean[]{true, false}) {
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = boundsOnly;
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> TerminalBitmap.decodeByteArray(image, 0, image.length, options));
            assertTrue(error.getMessage(), error.getMessage().contains("SampleFormat"));
        }
    }

    @Test
    public void uncompressedAndPackBitsWriteDistinctRowsAcrossStripsInBothConfigs() throws Throwable {
        byte[] first = {-1, 0, 0, 0, -1, 0, 0, 0, -1, -1, -1, -1};
        byte[] second = {0, 0, 0, -1, 0, 0, 0, -1, 0, 0, 0, -1};
        byte[] raw = tiff(ByteOrder.LITTLE_ENDIAN, 2, 4, 1, 3, 8, 2, 2, first, second);
        byte[] packed = tiff(ByteOrder.LITTLE_ENDIAN, 2, 4, 32773, 3, 8, 2, 2,
            ByteBuffer.allocate(13).put((byte) 11).put(first).array(),
            ByteBuffer.allocate(13).put((byte) 11).put(second).array());
        int[] expected = {0xFFFF0000, 0xFF00FF00, 0xFF0000FF, 0xFFFFFFFF,
            0xFF000000, 0xFFFF0000, 0xFF00FF00, 0xFF0000FF};
        assertRowsInBothConfigs(raw, 2, 4, expected);
        assertRowsInBothConfigs(packed, 2, 4, expected);
    }

    @Test
    public void rgb565OutputIsBudgetedAtTwoBytesPerPixel() throws Throwable {
        // One row over the ARGB_8888 limit still fits comfortably as RGB_565.
        byte[] image = buildSolidPackBitsTiff(4096, 2049, (byte) 255);
        assertThrows(IllegalArgumentException.class,
            () -> TerminalBitmap.decodeByteArray(image, 0, image.length));
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inPreferredConfig = Bitmap.Config.RGB_565;
        Bitmap bitmap = TerminalBitmap.decodeByteArray(image, 0, image.length, options);
        assertNotNull(bitmap);
        try {
            assertEquals(Bitmap.Config.RGB_565, bitmap.getConfig());
            assertEquals(0xFFFFFFFF, bitmap.getPixel(4095, 2048));
        } finally {
            bitmap.recycle();
        }
        byte[] oversized = buildSolidPackBitsTiff(4096, 4097, (byte) 255);
        assertThrows(IllegalArgumentException.class,
            () -> TerminalBitmap.decodeByteArray(oversized, 0, oversized.length, options));
    }

    @Test
    public void uncompressedLsbFillOrderDecodesWithoutFullStripCopyAcrossBitDepths() throws Throwable {
        // 8-bit grayscale with FillOrder=2 (LSB-to-MSB):
        // bit-reversed(0x80)=0x01, bit-reversed(0x40)=0x02, bit-reversed(0x01)=0x80, bit-reversed(0xFF)=0xFF
        byte[] lsb8 = tiffWithTags(ByteOrder.LITTLE_ENDIAN, 4, 2, 1, 1, 8, 1, 2, 2, null,
            new byte[]{(byte) 0x80, (byte) 0x40, (byte) 0x01, (byte) 0xFF,
                (byte) 0x20, (byte) 0x10, (byte) 0x08, (byte) 0x04});
        assertPixels(TerminalBitmap.decodeByteArray(lsb8, 0, lsb8.length), 4, 2,
            gray(0x01, 0x02, 0x80, 0xFF, 0x04, 0x08, 0x10, 0x20));

        BitmapFactory.Options sampledOpts = new BitmapFactory.Options();
        sampledOpts.inSampleSize = 2;
        assertPixels(TerminalBitmap.decodeByteArray(lsb8, 0, lsb8.length, sampledOpts), 2, 1,
            gray(0x01, 0x80));

        // 1-bit bilevel (BlackIsZero, photometric=1) with FillOrder=2:
        // byte 0x05 (0000_0101) reversed -> 0xA0 (1010_0000) -> pixels [1, 0, 1, 0] -> [255, 0, 255, 0]
        byte[] lsb1 = tiffWithTags(ByteOrder.BIG_ENDIAN, 4, 1, 1, 1, 1, 1, 1, 2, null,
            new byte[]{0x05});
        assertPixels(TerminalBitmap.decodeByteArray(lsb1, 0, lsb1.length), 4, 1,
            gray(255, 0, 255, 0));
    }

    @Test
    public void packBitsCombinesLiteralRepeatAndNoopRunsAcrossStrips() throws Throwable {
        byte[] image = tiff(ByteOrder.LITTLE_ENDIAN, 4, 2, 32773, 1, 8, 1, 1,
            new byte[]{-128, 1, 10, 20, -1, 30}, new byte[]{-3, 40});
        assertPixels(TerminalBitmap.decodeByteArray(image, 0, image.length), 4, 2,
            gray(10, 20, 30, 30, 40, 40, 40, 40));
    }

    @Test
    public void packBitsStreamingHandlesCrossRowRunsAndStillDetectsTailTruncationOrOverflow() throws Throwable {
        // Single repeat run (-5 -> 6 bytes of 77) spanning across row 0 (width=4) into row 1, followed by 2 literals.
        byte[] crossRow = tiff(ByteOrder.LITTLE_ENDIAN, 4, 2, 32773, 1, 8, 1, 2,
            new byte[]{-5, 77, 1, 88, 99});
        assertPixels(TerminalBitmap.decodeByteArray(crossRow, 0, crossRow.length), 4, 2,
            gray(77, 77, 77, 77, 77, 77, 88, 99));

        BitmapFactory.Options sample2 = new BitmapFactory.Options();
        sample2.inSampleSize = 2;
        assertPixels(TerminalBitmap.decodeByteArray(crossRow, 0, crossRow.length, sample2), 2, 1,
            gray(77, 77));

        // Even when row 1 is skipped by sampling (sampleSize=2), truncation in skipped tail rows must fail.
        byte[] truncatedTail = tiff(ByteOrder.LITTLE_ENDIAN, 4, 2, 32773, 1, 8, 1, 2,
            new byte[]{-3, 10, -1, 20}); // only 6 bytes instead of 8
        assertThrows(IllegalArgumentException.class,
            () -> TerminalBitmap.decodeByteArray(truncatedTail, 0, truncatedTail.length, sample2));

        // Overflowing repeat run in skipped tail row must also fail.
        byte[] overflowingTail = tiff(ByteOrder.LITTLE_ENDIAN, 4, 2, 32773, 1, 8, 1, 2,
            new byte[]{-3, 10, -4, 20}); // 4 + 5 = 9 bytes > 8
        assertThrows(IllegalArgumentException.class,
            () -> TerminalBitmap.decodeByteArray(overflowingTail, 0, overflowingTail.length, sample2));
    }

    @Test
    public void samplingUsesTheSameGridAcrossStripBoundaries() throws Throwable {
        byte[] image = tiff(ByteOrder.BIG_ENDIAN, 3, 3, 32773, 1, 8, 1, 1,
            new byte[]{2, 10, 20, 30}, new byte[]{2, 40, 50, 60}, new byte[]{2, 70, 80, 90});
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = 2;
        assertPixels(TerminalBitmap.decodeByteArray(image, 0, image.length, options), 2, 2,
            gray(10, 30, 70, 90));
    }

    @Test
    public void largeSingleStripPackBitsDecodesSampledOutputWithRowDistinctPixels() throws Throwable {
        // 16384x16384 single-strip PackBits (256 MiB logical strip, 4 MiB compressed).
        // Each 128-row band carries a distinct grayscale value (band * 2) so sampling verifies row alignment.
        int width = 16384;
        int height = 16384;
        byte[] image = buildBandedPackBitsTiff(width, height, 128);

        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        assertNull(TerminalBitmap.decodeByteArray(image, 0, image.length, bounds));
        assertEquals(width, bounds.outWidth);
        assertEquals(height, bounds.outHeight);

        BitmapFactory.Options decode = new BitmapFactory.Options();
        decode.inSampleSize = 128;
        Bitmap bitmap = TerminalBitmap.decodeByteArray(image, 0, image.length, decode);
        assertNotNull(bitmap);
        try {
            assertEquals(128, bitmap.getWidth());
            assertEquals(128, bitmap.getHeight());
            int[] px = pixels(bitmap);
            for (int y = 0; y < 128; y++) {
                int v = (y * 2) & 0xFF;
                int expected = 0xFF000000 | (v << 16) | (v << 8) | v;
                assertEquals("row " + y + " col 0", expected, px[y * 128]);
                assertEquals("row " + y + " col 127", expected, px[y * 128 + 127]);
            }
        } finally {
            bitmap.recycle();
        }

        // Unsampled 16384x16384 (1 GiB ARGB) must be rejected cleanly by output budget without OOM.
        assertThrows(IllegalArgumentException.class,
            () -> TerminalBitmap.decodeByteArray(image, 0, image.length, new BitmapFactory.Options()));

        // End-to-end TerminalBitmap.build() downsampling this 16384x16384 TIFF to 64x64 must succeed.
        TerminalBuffer screen = new TerminalBuffer(20, 20, 20);
        TerminalBitmap terminalBitmap = TerminalBitmap.build(screen, 1, image, 0, 0, 8, 8,
            64, 64, true, null, 20, 20);
        assertNotNull(terminalBitmap);
        assertEquals(64, terminalBitmap.getWidth());
        assertEquals(64, terminalBitmap.getHeight());
        assertTrue(TextStyle.isTerminalBitmap(screen.getStyleAt(0, 0)));
    }

    @Test
    public void packBitsBombsAndMalformedMetadataAreRejectedBeforeLargeAllocations() {
        // 1. Wide single-row PackBits bomb (8 MiB single row > MAX_ROW_BUFFER_BYTES = 4 MiB).
        byte[] wideRowBomb = buildSolidPackBitsTiff(8 * 1024 * 1024, 1, (byte) 55);
        BitmapFactory.Options highSample = new BitmapFactory.Options();
        highSample.inSampleSize = 4096;
        assertThrows(IllegalArgumentException.class,
            () -> TerminalBitmap.decodeByteArray(wideRowBomb, 0, wideRowBomb.length, highSample));

        // Ensure TerminalBitmap.build() rejects it cleanly without throwing or mutating screen cells.
        TerminalBuffer screen = new TerminalBuffer(10, 10, 10);
        assertNull(TerminalBitmap.build(screen, 1, wideRowBomb, 0, 0, 8, 8, 64, 64, true, null, 10, 10));
        assertFalse(TextStyle.isTerminalBitmap(screen.getStyleAt(0, 0)));

        // 2. Shared-strip PackBits amplification bomb: 8 strips pointing to same 4 MiB compressed strip -> 2 GiB logical.
        byte[] sharedStripBomb = buildSharedStripPackBitsBomb(16384, 16384, 8);
        BitmapFactory.Options bombSample = new BitmapFactory.Options();
        bombSample.inSampleSize = 1024;
        assertThrows(IllegalArgumentException.class,
            () -> TerminalBitmap.decodeByteArray(sharedStripBomb, 0, sharedStripBomb.length, bombSample));

        // 3. Scalar tag amplification (ImageWidth count = 10,000,000, type = BYTE).
        byte[] scalarCountBomb = buildSingleEntryIfdTiff(256, 1, 10_000_000, 0);
        assertThrows(IllegalArgumentException.class,
            () -> TerminalBitmap.decodeByteArray(scalarCountBomb, 0, scalarCountBomb.length));

        // 4. StripOffsets count exceeding MAX_STRIP_COUNT.
        byte[] stripCountBomb = buildSingleEntryIfdTiff(273, 4, TiffImage.MAX_STRIP_COUNT + 1, 0);
        assertThrows(IllegalArgumentException.class,
            () -> TerminalBitmap.decodeByteArray(stripCountBomb, 0, stripCountBomb.length));

        // 5. BitsPerSample count exceeding MAX_SAMPLES_TAG_COUNT.
        byte[] bpsCountBomb = buildSingleEntryIfdTiff(258, 3, TiffImage.MAX_SAMPLES_TAG_COUNT + 1, 0);
        assertThrows(IllegalArgumentException.class,
            () -> TerminalBitmap.decodeByteArray(bpsCountBomb, 0, bpsCountBomb.length));

        // 6. JPEGTables exceeding MAX_JPEG_TABLES_BYTES.
        byte[] jpegTablesBomb = buildSingleEntryIfdTiff(347, 7, TiffImage.MAX_JPEG_TABLES_BYTES + 1, 0);
        assertThrows(IllegalArgumentException.class,
            () -> TerminalBitmap.decodeByteArray(jpegTablesBomb, 0, jpegTablesBomb.length));

        // 7. Huge dimension multiplication overflow (width = Integer.MAX_VALUE, height = 2).
        byte[] overflowDims = tiff(ByteOrder.LITTLE_ENDIAN, Integer.MAX_VALUE, 2, 1, 1, 8, 1, 2, new byte[]{0});
        assertThrows(IllegalArgumentException.class,
            () -> TerminalBitmap.decodeByteArray(overflowDims, 0, overflowDims.length));
    }

    @Test
    public void jpegStripsAndPlatformPngJpegFallbackDecode() throws Throwable {
        int color = 0xFFCC3300;
        byte[] jpeg = android.util.Base64.decode(JPEG_2X2_BASE64, android.util.Base64.DEFAULT);
        Bitmap platformJpeg = TerminalBitmap.decodeByteArray(jpeg, 0, jpeg.length);
        assertNotNull(platformJpeg);
        int[] expected = pixels(platformJpeg);
        platformJpeg.recycle();
        byte[] image = tiff(ByteOrder.LITTLE_ENDIAN, 2, 2, 7, 3, 8, 6, 2, jpeg);
        assertPixels(TerminalBitmap.decodeByteArray(image, 0, image.length), 2, 2, expected);

        // Multi-strip JPEG with sampling (2 strips of 2x2 -> 2x4, sampleSize=2 -> 1x2) and RGB_565 config.
        byte[] multiStripJpeg = tiff(ByteOrder.LITTLE_ENDIAN, 2, 4, 7, 3, 8, 6, 2, jpeg, jpeg);
        BitmapFactory.Options sampledJpegOpts = new BitmapFactory.Options();
        sampledJpegOpts.inSampleSize = 2;
        sampledJpegOpts.inPreferredConfig = Bitmap.Config.RGB_565;
        Bitmap sampledJpeg = TerminalBitmap.decodeByteArray(multiStripJpeg, 0, multiStripJpeg.length, sampledJpegOpts);
        assertNotNull(sampledJpeg);
        try {
            assertEquals(1, sampledJpeg.getWidth());
            assertEquals(2, sampledJpeg.getHeight());
            assertEquals(Bitmap.Config.RGB_565, sampledJpeg.getConfig());
        } finally {
            sampledJpeg.recycle();
        }

        byte[] png = android.util.Base64.decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAIAAAABCAYAAAD0In+KAAAADklEQVR4XmM4Y8zwH4QBEZED/SbddrEAAAAASUVORK5CYII=",
            android.util.Base64.DEFAULT);
        assertFalse(TiffImage.isTiff(png, 0, png.length));
        assertPixels(TerminalBitmap.decodeByteArray(png, 0, png.length), 2, 1, color, color);
    }

    @Test
    public void jpegStripsWriteDistinctRowsInBothConfigs() throws Throwable {
        byte[] first = jpeg2x2(0, 32, 64, 96);
        byte[] second = jpeg2x2(128, 160, 192, 255);
        byte[] image = tiff(ByteOrder.LITTLE_ENDIAN, 2, 4, 7, 3, 8, 6, 2, first, second);
        // Compare with the platform JPEG decoder, allowing for the codec's lossy compression.
        int[] expected = new int[8];
        for (int i = 0; i < 2; i++) {
            byte[] strip = i == 0 ? first : second;
            Bitmap decoded = BitmapFactory.decodeByteArray(strip, 0, strip.length);
            assertNotNull(decoded);
            try {
                decoded.getPixels(expected, i * 4, 2, 0, 0, 2, 2);
            } finally {
                decoded.recycle();
            }
        }
        assertRowsInBothConfigs(image, 2, 4, expected);

        byte[] direct = tiff(ByteOrder.LITTLE_ENDIAN, 2, 2, 7, 3, 8, 6, 2, first);
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inPreferredConfig = Bitmap.Config.RGB_565;
        Bitmap platform = BitmapFactory.decodeByteArray(first, 0, first.length, options);
        assertNotNull(platform);
        Bitmap bitmap = TerminalBitmap.decodeByteArray(direct, 0, direct.length, options);
        assertNotNull(bitmap);
        try {
            assertEquals(Bitmap.Config.RGB_565, bitmap.getConfig());
            assertArrayEquals(pixels(platform), pixels(bitmap));
        } finally {
            bitmap.recycle();
            platform.recycle();
        }
    }

    private static byte[] jpeg2x2(int... shades) {
        Bitmap source = Bitmap.createBitmap(gray(shades), 2, 2, Bitmap.Config.ARGB_8888);
        try {
            ByteArrayOutputStream encoded = new ByteArrayOutputStream();
            assertTrue(source.compress(Bitmap.CompressFormat.JPEG, 100, encoded));
            return encoded.toByteArray();
        } finally {
            source.recycle();
        }
    }

    @Test
    public void jpegPreflightReservesTheArgbOutputRowEvenForRgb565() {
        // Strip Bitmap + its own ARGB row = 4 MiB. A 32 MiB output leaves no room for its row.
        byte[] strip = jpegWithDimensions(2048, 511);
        for (Bitmap.Config config : new Bitmap.Config[]{Bitmap.Config.ARGB_8888, Bitmap.Config.RGB_565}) {
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inPreferredConfig = config;
            int height = config == Bitmap.Config.RGB_565 ? 8192 : 4096;
            byte[][] strips = new byte[(height + 510) / 511][];
            Arrays.fill(strips, strip);
            byte[] image = tiff(ByteOrder.LITTLE_ENDIAN, 2048, height, 7, 3, 8, 6, 511, strips);
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> TerminalBitmap.decodeByteArray(image, 0, image.length, options));
            assertTrue(error.getMessage(), error.getMessage().startsWith("JPEG strip exceeds memory budget"));
        }
    }

    private static byte[] jpegWithDimensions(int width, int height) {
        byte[] jpeg = android.util.Base64.decode(JPEG_2X2_BASE64, android.util.Base64.DEFAULT);
        for (int i = 0; i + 8 < jpeg.length; i++) {
            if ((jpeg[i] & 0xFF) == 0xFF && (jpeg[i + 1] & 0xFF) == 0xC0) {
                ByteBuffer.wrap(jpeg).putShort(i + 5, (short) height).putShort(i + 7, (short) width);
                return jpeg;
            }
        }
        throw new AssertionError("Expected SOF0 marker in JPEG fixture");
    }

    @Test
    public void oversizedJpegStripIsRejectedBeforePixelDecodeInRobolectric() {
        // Patch SOF0 dimensions in a valid JPEG stream to declare 8192x8192 inside a 256x256 TIFF.
        byte[] hugeJpeg = jpegWithDimensions(8192, 8192);
        byte[] maliciousJpegTiff = tiff(ByteOrder.LITTLE_ENDIAN, 256, 256, 7, 3, 8, 6, 256, hugeJpeg);
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
            () -> TerminalBitmap.decodeByteArray(maliciousJpegTiff, 0, maliciousJpegTiff.length));
        assertTrue("Expected budget rejection, got: " + error.getMessage(),
            error.getMessage() != null && error.getMessage().contains("exceeds memory budget"));

        // TerminalBitmap.build() must cleanly reject it without crashing or mutating cells.
        TerminalBuffer screen = new TerminalBuffer(10, 10, 10);
        assertNull(TerminalBitmap.build(screen, 1, maliciousJpegTiff, 0, 0, 8, 8,
            256, 256, true, null, 10, 10));
        assertFalse(TextStyle.isTerminalBitmap(screen.getStyleAt(0, 0)));
    }

    @Test
    public void sixteenBitSamplesWorkInBothByteOrdersAndWithPackBits() throws Throwable {
        // Two 16-bit grayscale pixels: 0xFFFF -> 255, 0x0000 -> 0.
        byte[] leRaw = {(byte) 0xFF, (byte) 0xFF, 0x00, 0x00};
        byte[] leTiff = tiff(ByteOrder.LITTLE_ENDIAN, 2, 1, 1, 1, 16, 1, 1, leRaw);
        assertPixels(TerminalBitmap.decodeByteArray(leTiff, 0, leTiff.length), 2, 1, gray(255, 0));

        // Big-endian 16-bit grayscale via PackBits: 0x8000 -> 128, 0xFFFF -> 255.
        byte[] bePackBits = {1, (byte) 0x80, 0x00, -1, (byte) 0xFF};
        byte[] beTiff = tiff(ByteOrder.BIG_ENDIAN, 2, 1, 32773, 1, 16, 1, 1, bePackBits);
        assertPixels(TerminalBitmap.decodeByteArray(beTiff, 0, beTiff.length), 2, 1, gray(128, 255));
    }

    @Test
    public void truncatedAndUnsupportedImagesAreRejected() {
        byte[] valid = tiff(ByteOrder.LITTLE_ENDIAN, 2, 1, 1, 1, 8, 1, 1, new byte[]{10, 20});
        assertThrows(IllegalArgumentException.class,
            () -> TerminalBitmap.decodeByteArray(Arrays.copyOf(valid, 10), 0, 10));
        assertThrows(IllegalArgumentException.class,
            () -> TerminalBitmap.decodeByteArray(valid, 0, valid.length - 1));
        byte[] unsupported = tiff(ByteOrder.LITTLE_ENDIAN, 2, 1, 5, 1, 8, 1, 1, new byte[]{10, 20});
        assertThrows(IllegalArgumentException.class,
            () -> TerminalBitmap.decodeByteArray(unsupported, 0, unsupported.length));
        byte[] shortRun = tiff(ByteOrder.LITTLE_ENDIAN, 2, 1, 32773, 1, 8, 1, 1, new byte[]{-1});
        assertThrows(IllegalArgumentException.class,
            () -> TerminalBitmap.decodeByteArray(shortRun, 0, shortRun.length));
    }

    @Test
    public void terminalLayoutKeepsPixelContentAndRejectsImagesOverSessionBudget() {
        byte[] image = tiff(ByteOrder.LITTLE_ENDIAN, 2, 2, 1, 1, 8, 1, 2,
            new byte[]{10, 20, 30, 40});
        TerminalBuffer screen = new TerminalBuffer(4, 4, 4);
        TerminalBitmap bitmap = TerminalBitmap.build(screen, 1, image, 0, 0, 1, 1,
            0, 0, true, null, 4, 4);
        assertNotNull(bitmap);
        assertPixels(bitmap.getBitmap(), 2, 2, gray(10, 20, 30, 40));
        assertTrue(TextStyle.isTerminalBitmap(screen.getStyleAt(1, 1)));

        TerminalBuffer limited = new TerminalBuffer(4, 4, 4);
        limited.setTerminalBitmapBudgetForTest(8, 64);
        assertNull(TerminalBitmap.build(limited, 1, image, 0, 0, 1, 1,
            0, 0, true, null, 4, 4));
        assertFalse(TextStyle.isTerminalBitmap(limited.getStyleAt(0, 0)));
    }

    private static int[] gray(int... values) {
        int[] result = new int[values.length];
        for (int i = 0; i < values.length; i++) result[i] = 0xFF000000 | values[i] * 0x010101;
        return result;
    }

    private static int[] pixels(Bitmap bitmap) {
        int[] result = new int[bitmap.getWidth() * bitmap.getHeight()];
        bitmap.getPixels(result, 0, bitmap.getWidth(), 0, 0, bitmap.getWidth(), bitmap.getHeight());
        return result;
    }

    private static void assertRowsInBothConfigs(byte[] image, int width, int height, int[] expected) throws Throwable {
        for (Bitmap.Config config : new Bitmap.Config[]{Bitmap.Config.ARGB_8888, Bitmap.Config.RGB_565}) {
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inPreferredConfig = config;
            Bitmap bitmap = TerminalBitmap.decodeByteArray(image, 0, image.length, options);
            assertNotNull(bitmap);
            Bitmap reference = Bitmap.createBitmap(expected, width, height, config);
            try {
                assertTrue(bitmap.isMutable());
                assertEquals(config, bitmap.getConfig());
                assertEquals(width, bitmap.getWidth());
                assertEquals(height, bitmap.getHeight());
                assertArrayEquals(pixels(reference), pixels(bitmap));
            } finally {
                reference.recycle();
                bitmap.recycle();
            }
        }
    }

    private static void assertPixels(Bitmap bitmap, int width, int height, int... expected) {
        assertNotNull(bitmap);
        try {
            assertEquals(width, bitmap.getWidth());
            assertEquals(height, bitmap.getHeight());
            assertArrayEquals(expected, pixels(bitmap));
        } finally {
            bitmap.recycle();
        }
    }

    private static byte[] buildBandedPackBitsTiff(int width, int height, int bandRows) {
        int runsPerRow = width / 128;
        int compressedBytes = height * runsPerRow * 2;
        int stripOffset = 8 + 2 + 10 * 12 + 4;
        ByteBuffer data = ByteBuffer.allocate(stripOffset + compressedBytes).order(ByteOrder.LITTLE_ENDIAN);
        data.putShort((short) 0x4949).putShort((short) 42).putInt(8).putShort((short) 10);
        entry(data, 256, 1, width);
        entry(data, 257, 1, height);
        entry(data, 258, 1, 8);
        entry(data, 259, 1, 32773);
        entry(data, 262, 1, 1);
        entry(data, 273, 1, stripOffset);
        entry(data, 277, 1, 1);
        entry(data, 278, 1, height);
        entry(data, 279, 1, compressedBytes);
        entry(data, 284, 1, 1);
        data.putInt(0);
        for (int y = 0; y < height; y++) {
            byte val = (byte) (((y / bandRows) * 2) & 0xFF);
            for (int r = 0; r < runsPerRow; r++) {
                data.put((byte) -127).put(val);
            }
        }
        return data.array();
    }

    private static byte[] buildSolidPackBitsTiff(int width, int height, byte fill) {
        long unpackedBytes = (long) width * height;
        int runs = (int) (unpackedBytes / 128L);
        int rem = (int) (unpackedBytes % 128L);
        int compressedBytes = runs * 2 + (rem > 0 ? 2 : 0);
        int stripOffset = 8 + 2 + 10 * 12 + 4;
        ByteBuffer data = ByteBuffer.allocate(stripOffset + compressedBytes).order(ByteOrder.LITTLE_ENDIAN);
        data.putShort((short) 0x4949).putShort((short) 42).putInt(8).putShort((short) 10);
        entry(data, 256, 1, width);
        entry(data, 257, 1, height);
        entry(data, 258, 1, 8);
        entry(data, 259, 1, 32773);
        entry(data, 262, 1, 1);
        entry(data, 273, 1, stripOffset);
        entry(data, 277, 1, 1);
        entry(data, 278, 1, height);
        entry(data, 279, 1, compressedBytes);
        entry(data, 284, 1, 1);
        data.putInt(0);
        for (int i = 0; i < runs; i++) {
            data.put((byte) -127).put(fill);
        }
        if (rem > 0) {
            data.put((byte) -(rem - 1)).put(fill);
        }
        return data.array();
    }

    private static byte[] buildSharedStripPackBitsBomb(int width, int rowsPerStrip, int stripCount) {
        int height = rowsPerStrip * stripCount;
        int compressedStripBytes = (width * rowsPerStrip) / 128 * 2;
        int metaEnd = 8 + 2 + 10 * 12 + 4;
        int stripDataOffset = metaEnd + stripCount * 8;
        ByteBuffer data = ByteBuffer.allocate(stripDataOffset + compressedStripBytes).order(ByteOrder.LITTLE_ENDIAN);
        data.putShort((short) 0x4949).putShort((short) 42).putInt(8).putShort((short) 10);
        entry(data, 256, 1, width);
        entry(data, 257, 1, height);
        entry(data, 258, 1, 8);
        entry(data, 259, 1, 32773);
        entry(data, 262, 1, 1);
        entry(data, 273, stripCount, metaEnd);
        entry(data, 277, 1, 1);
        entry(data, 278, 1, rowsPerStrip);
        entry(data, 279, stripCount, metaEnd + stripCount * 4);
        entry(data, 284, 1, 1);
        data.putInt(0);
        for (int i = 0; i < stripCount; i++) data.putInt(stripDataOffset);
        for (int i = 0; i < stripCount; i++) data.putInt(compressedStripBytes);
        while (data.hasRemaining()) data.put((byte) -127).put((byte) 7);
        return data.array();
    }

    private static byte[] buildSingleEntryIfdTiff(int tag, int type, int count, int valueOrOffset) {
        ByteBuffer data = ByteBuffer.allocate(8 + 2 + 12 + 4).order(ByteOrder.LITTLE_ENDIAN);
        data.putShort((short) 0x4949).putShort((short) 42).putInt(8).putShort((short) 1);
        data.putShort((short) tag).putShort((short) type).putInt(count).putInt(valueOrOffset);
        data.putInt(0);
        return data.array();
    }

    private static byte[] tiff(ByteOrder order, int width, int height, int compression,
                               int samples, int bits, int photometric, int rowsPerStrip, byte[]... strips) {
        return tiffWithTags(order, width, height, compression, samples, bits, photometric, rowsPerStrip, 1, null, strips);
    }

    private static byte[] tiffWithTags(ByteOrder order, int width, int height, int compression,
                                       int samples, int bits, int photometric, int rowsPerStrip,
                                       int fillOrder, int[] sampleFormats, byte[]... strips) {
        int entryCount = 10 + (fillOrder == 1 ? 0 : 1) + (sampleFormats == null ? 0 : 1);
        int metadataEnd = 8 + 2 + entryCount * 12 + 4;
        int formatsStart = metadataEnd + (strips.length > 1 ? strips.length * 8 : 0);
        int pixelsStart = formatsStart + (sampleFormats != null && sampleFormats.length > 2 ? sampleFormats.length * 2 : 0);
        int total = pixelsStart;
        for (byte[] strip : strips) total += strip.length;
        ByteBuffer data = ByteBuffer.allocate(total).order(order);
        data.putShort((short) (order == ByteOrder.LITTLE_ENDIAN ? 0x4949 : 0x4D4D));
        data.putShort((short) 42).putInt(8).putShort((short) entryCount);
        entry(data, 256, 1, width);
        entry(data, 257, 1, height);
        entry(data, 258, 1, bits);
        entry(data, 259, 1, compression);
        entry(data, 262, 1, photometric);
        if (fillOrder != 1) {
            entry(data, 266, 1, fillOrder);
        }
        entry(data, 273, strips.length, strips.length == 1 ? pixelsStart : metadataEnd);
        entry(data, 277, 1, samples);
        entry(data, 278, 1, rowsPerStrip);
        entry(data, 279, strips.length, strips.length == 1 ? strips[0].length : metadataEnd + strips.length * 4);
        entry(data, 284, 1, 1);
        if (sampleFormats != null) {
            data.putShort((short) 339).putShort((short) 3).putInt(sampleFormats.length);
            if (sampleFormats.length > 2) {
                data.putInt(formatsStart);
            } else {
                data.putShort((short) sampleFormats[0]);
                data.putShort((short) (sampleFormats.length == 2 ? sampleFormats[1] : 0));
            }
        }
        data.putInt(0);
        if (strips.length > 1) {
            int offset = pixelsStart;
            for (byte[] strip : strips) {
                data.putInt(offset);
                offset += strip.length;
            }
            for (byte[] strip : strips) data.putInt(strip.length);
        }
        if (sampleFormats != null && sampleFormats.length > 2) {
            for (int format : sampleFormats) data.putShort((short) format);
        }
        for (byte[] strip : strips) data.put(strip);
        return data.array();
    }

    private static void entry(ByteBuffer data, int tag, int count, int value) {
        int type = tag == 258 || tag == 259 || tag == 262 || tag == 266 || tag == 277 || tag == 284 ? 3 : 4;
        data.putShort((short) tag).putShort((short) type).putInt(count);
        if (type == 3) data.putShort((short) value).putShort((short) 0);
        else data.putInt(value);
    }
}
