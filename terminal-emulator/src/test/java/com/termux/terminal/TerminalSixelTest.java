package com.termux.terminal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class TerminalSixelTest {

    @Test
    public void growingHeightCanReleaseUnusedWidthWithoutLosingDrawnPixels() {
        TerminalSixel sixel = TerminalSixel.build(null, 8, 6);
        assertNotNull(sixel);
        assertTrue(TerminalBitmap.isValidBitmapSize(5000, 1645));
        assertFalse(TerminalBitmap.isValidBitmapSize(5100, 1645));

        // Growing to 5000 columns reserves 5100. Draw multiple rows to exercise stride changes.
        sixel.setRGBColor(1, 100, 0, 0);
        assertTrue(sixel.readData('~', 5000));
        for (int y = 0; y < 1644; y += TerminalSixel.SIXEL__LINE_LEN) {
            assertTrue(sixel.readData('-', 1));
        }
        sixel.setRGBColor(2, 0, 100, 0);
        assertTrue(sixel.readData('@', 1));

        assertEquals(5000, sixel.getWidth());
        assertEquals(1645, sixel.getHeight());
        for (int y = 0; y < 6; y++) {
            for (int x = 0; x < 5000; x++) {
                assertEquals(0xFFFF0000, sixel.getPixel(x, y));
            }
        }
        assertEquals(0, sixel.getPixel(0, 6));
        assertEquals(0xFF00FF00, sixel.getPixel(0, 1644));
        assertEquals(0, sixel.getPixel(1, 1644));
    }

    @Test
    public void resizeCannotDiscardActualContentToMakeRoom() {
        TerminalSixel sixel = TerminalSixel.build(null, 8, 6);
        assertNotNull(sixel);
        assertTrue(sixel.readData('~', 5100));
        assertFalse(sixel.resize(5000, 1645));
        assertEquals(5100, sixel.getWidth());
        assertEquals(6, sixel.getHeight());
        assertEquals(0xFF000000, sixel.getPixel(5099, 5));
    }
}
