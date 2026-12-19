package com.termux.terminal.image.format.tiff;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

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
