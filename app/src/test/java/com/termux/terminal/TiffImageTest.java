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

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class, sdk = 28)
public class TiffImageTest {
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
    public void packBitsCombinesLiteralRepeatAndNoopRunsAcrossStrips() throws Throwable {
        byte[] image = tiff(ByteOrder.LITTLE_ENDIAN, 4, 2, 32773, 1, 8, 1, 1,
            new byte[]{-128, 1, 10, 20, -1, 30}, new byte[]{-3, 40});
        assertPixels(TerminalBitmap.decodeByteArray(image, 0, image.length), 4, 2,
            gray(10, 20, 30, 30, 40, 40, 40, 40));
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
    public void jpegStripsAndPlatformPngJpegFallbackDecode() throws Throwable {
        int color = 0xFFCC3300;
        byte[] jpeg = android.util.Base64.decode(
            "/9j/4AAQSkZJRgABAgAAAQABAAD/2wBDAAgGBgcGBQgHBwcJCQgKDBQNDAsLDBkSEw8UHRofHh0aHBwgJC4nICIsIxwcKDcpLDAxNDQ0Hyc5PTgyPC4zNDL/2wBDAQkJCQwLDBgNDRgyIRwhMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjL/wAARCAACAAIDASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAECAxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq8vP09fb3+Pn6/9oADAMBAAIRAxEAPwDmqKKK+SP0g//Z", android.util.Base64.DEFAULT);
        Bitmap platformJpeg = TerminalBitmap.decodeByteArray(jpeg, 0, jpeg.length);
        assertNotNull(platformJpeg);
        int[] expected = pixels(platformJpeg);
        platformJpeg.recycle();
        byte[] image = tiff(ByteOrder.LITTLE_ENDIAN, 2, 2, 7, 3, 8, 6, 2, jpeg);
        assertPixels(TerminalBitmap.decodeByteArray(image, 0, image.length), 2, 2, expected);
        byte[] png = android.util.Base64.decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAIAAAABCAYAAAD0In+KAAAADklEQVR4XmM4Y8zwH4QBEZED/SbddrEAAAAASUVORK5CYII=",
            android.util.Base64.DEFAULT);
        assertFalse(TiffImage.isTiff(png, 0, png.length));
        assertPixels(TerminalBitmap.decodeByteArray(png, 0, png.length), 2, 1, color, color);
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

    private static byte[] tiff(ByteOrder order, int width, int height, int compression,
                               int samples, int bits, int photometric, int rowsPerStrip, byte[]... strips) {
        int entryCount = 10;
        int metadataEnd = 8 + 2 + entryCount * 12 + 4;
        int pixelsStart = metadataEnd + (strips.length > 1 ? strips.length * 8 : 0);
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
        entry(data, 273, strips.length, strips.length == 1 ? pixelsStart : metadataEnd);
        entry(data, 277, 1, samples);
        entry(data, 278, 1, rowsPerStrip);
        entry(data, 279, strips.length, strips.length == 1 ? strips[0].length : metadataEnd + strips.length * 4);
        entry(data, 284, 1, 1);
        data.putInt(0);
        if (strips.length > 1) {
            int offset = pixelsStart;
            for (byte[] strip : strips) {
                data.putInt(offset);
                offset += strip.length;
            }
            for (byte[] strip : strips) data.putInt(strip.length);
        }
        for (byte[] strip : strips) data.put(strip);
        return data.array();
    }

    private static void entry(ByteBuffer data, int tag, int count, int value) {
        int type = tag == 258 || tag == 259 || tag == 262 || tag == 277 || tag == 284 ? 3 : 4;
        data.putShort((short) tag).putShort((short) type).putInt(count);
        if (type == 3) data.putShort((short) value).putShort((short) 0);
        else data.putInt(value);
    }
}
