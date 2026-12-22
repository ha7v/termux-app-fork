package com.termux.terminal;

/** Reading positions belong to the session, including when there is no attached view. */
public class ViewportTest extends TerminalTestCase {

    private void assertTop(int row, String text) {
        assertEquals(row, mTerminal.getTopRow());
        assertEquals(text, mTerminal.getSelectedText(0, row, mTerminal.mColumns - 1, row));
    }

    private void numberedRows(int first, int end) {
        StringBuilder text = new StringBuilder();
        for (int i = first; i < end; i++) {
            if (i > 0) text.append("\r\n");
            text.append("row").append(i);
        }
        enterString(text.toString());
    }

    public void testDetachedReadingPositionTracksTheRingAndClampsWhenEvicted() {
        mTerminal = new TerminalEmulator(mOutput, 10, 4, 10, 20, 100, null);
        numberedRows(0, 100);
        assertTop(0, "row96");
        mTerminal.setTopRow(-90);
        assertTop(-90, "row6");
        numberedRows(100, 106);
        assertTop(-96, "row6");
        numberedRows(106, 305);
        assertTop(-96, "row205");
        mTerminal.setTopRow(Integer.MIN_VALUE);
        assertTop(-96, "row205");
        mTerminal.setTopRow(123);
        numberedRows(305, 306);
        assertTop(0, "row302");
    }

    public void testFullWidthDecstbmRotatesHistoryButHorizontalMarginsDoNot() {
        withTerminalSized(8, 5);
        numberedRows(0, 9);
        mTerminal.setTopRow(-2);
        enterString("\033[2;4r\033[4;1H\n");
        assertTop(-3, "row2");
        assertHistoryStartsWith("row5    ", "row3    ");
        assertLinesAre("row4    ", "row6    ", "row7    ", "        ", "row8    ");
        enterString("\033[?69h\033[2;7s\033[4;2H\n");
        assertTop(-3, "row2");
        assertEquals(5, mTerminal.getScreen().getActiveTranscriptRows());
    }

    public void testAlternateScreenDoesNotMoveMainEvenOnResetAndDelayedResize() {
        withTerminalSized(8, 5);
        numberedRows(0, 12);
        mTerminal.setTopRow(-4);
        enterString("\033[?1049h");
        mTerminal.setTopRow(-1);
        numberedRows(0, 100);
        assertEquals(0, mTerminal.getTopRow());
        assertEquals(0, mTerminal.getScreen().getActiveTranscriptRows());
        mTerminal.reset();
        assertFalse(mTerminal.isAlternateBufferActive());
        assertTop(-4, "row3");
        assertEquals(0, mTerminal.getScrollCounter());
        enterString("\033[?1049h");
        resize(8, 3);
        assertEquals(0, mTerminal.getTopRow());
        mTerminal.paste("alt");
        enterString("\033[?1049l");
        assertTop(-6, "row3");
        mTerminal.reset();
        assertTop(-6, "row3");
        enterString("\033[3J\r\nmore");
        assertEquals(0, mTerminal.getTopRow());
    }

    public void testResetAfterAlternateScreenResizeReflowsMainAndDropsAlternateResources() {
        withTerminalSized(8, 4).enterString("ABCDEFGH");
        TerminalBuffer main = mTerminal.getScreen();
        enterString("\033[?1049h");
        resize(4, 5);
        enterString("\033[2;1H\033Pq!10~\033\\");
        enterString("\033[H\033]8;;https://example.org\007link\033[5;4H");
        TerminalBuffer alt = mTerminal.getScreen();
        alt.sixelStart(8, 8);
        assertNotNull(alt.getActiveSixel());
        assertEquals(1, alt.getTerminalBitmapsCount());
        assertNotNull(alt.getHyperlinkAt(0, 0));
        mTerminal.reset();
        assertSame(main, mTerminal.getScreen());
        assertEquals(4, main.mColumns);
        assertEquals(5, main.mScreenRows);
        assertEquals("ABCD\nEFGH", main.getTranscriptTextWithoutJoinedLines());
        assertNull(alt.getActiveSixel());
        assertEquals(0, alt.getTerminalBitmapsCount());
        assertNull(alt.getHyperlinkAt(0, 0));
        assertEquals(0, alt.getActiveHyperlinkId());
        assertInvariants();
        enterString("\033[H!");
        assertTop(0, "!BCD");
    }

    public void testFollowLockInputAndRepliesAreIndependent() {
        withTerminalSized(8, 3);
        numberedRows(0, 6);
        assertTop(0, "row3");
        mTerminal.toggleAutoScrollDisabled();
        numberedRows(6, 7);
        mTerminal.paste("locked");
        mTerminal.sendUserInput("x");
        assertTop(-1, "row3");
        mTerminal.toggleAutoScrollDisabled();
        enterString("\033[6n\033[?1004h\033[?1006h");
        mTerminal.reportFocusChange(true);
        mTerminal.sendMouseEvent(TerminalEmulator.MOUSE_WHEELUP_BUTTON, 1, 1, true);
        mTerminal.sendUserInput("");
        assertTop(-1, "row3");
        mTerminal.paste("paste");
        assertTop(0, "row4");
        mTerminal.setTopRow(-2);
        mTerminal.sendUserInput("\r");
        assertTop(0, "row4");
    }

    public void testHeightOnlyUsesActualShiftBelowCursorAndPullsBackHistory() {
        withTerminalSized(8, 7);
        numberedRows(0, 13);
        mTerminal.setTopRow(-4);
        // Three erasable rows at the bottom: shrinking by three does not move anything.
        enterString("\033[5;1H\033[J\033[4;1H");
        resize(8, 4);
        assertTop(-4, "row2");
        // Now there is no blank suffix left: the same operation must rotate the ring.
        resize(8, 2);
        assertTop(-6, "row2");
        resize(8, 6);
        assertTop(-2, "row2");
        resize(8, 10);
        assertTop(0, "row0");
    }

    public void testHeightAndWidthFollowAtBottomUnlessLocked() {
        withTerminalSized(8, 5);
        numberedRows(0, 8);
        resize(8, 4);
        assertTop(0, "row4");
        resize(3, 4);
        assertEquals(0, mTerminal.getTopRow());

        withTerminalSized(8, 5);
        numberedRows(0, 8);
        mTerminal.toggleAutoScrollDisabled();
        resize(8, 4);
        assertTop(-1, "row3");
        resize(3, 4);
        assertTop(-6, "row");
        assertLineIs(-5, "3  ");
    }

    public void testReflowMapsFirstOutputRowIncludingContinuationWrap() {
        withTerminalSized(8, 3).enterString("01234567\r\nABCDEFGH\r\nIJKLMNOP\r\nQRSTUVWX\r\nzzzzzzzz");
        mTerminal.setTopRow(-1);
        assertTop(-1, "ABCDEFGH");
        resize(4, 3);
        assertTop(-5, "ABCD");
        resize(8, 3);
        assertTop(-1, "ABCDEFGH");

        withTerminalSized(4, 3).enterString("abcdefghijkl\r\nx\r\ny\r\nz");
        mTerminal.setTopRow(-2);
        assertTop(-2, "efgh");
        resize(2, 3);
        assertTop(-4, "ef");
        resize(6, 3);
        assertTop(-2, "abcdef");
    }

    public void testReflowRestoresBlankAnchorAndClampsIfReflowEvictsIt() {
        withTerminalSized(8, 3).enterString("abc\r\n\r\n\r\nABCDEFGH\r\nijklmnop\r\nqrstuvwx");
        mTerminal.setTopRow(-2);
        resize(4, 3);
        assertTop(-5, "");
        assertLineIs(-4, "    ");
        assertLineIs(-3, "ABCD");

        mTerminal = new TerminalEmulator(mOutput, 10, 4, 10, 20, 100, null);
        numberedRows(0, 112);
        mTerminal.setTopRow(-96);
        resize(3, 4);
        assertTop(-96, "row");
        assertLineIs(-95, "62 ");
        enterString("\033c");
        assertEquals(0, mTerminal.getTopRow());
    }

    public void testDecstrSoftResetStaysInAlternateScreenWhileHardResetLeavesIt() {
        withTerminalSized(8, 3).enterString("MAIN");
        enterString("\033[?1049h\033[!p\033[HXYZ");
        assertTrue("DECSTR (CSI ! p) must stay in alternate screen", mTerminal.isAlternateBufferActive());
        assertEquals("XYZ", mTerminal.getScreen().getTranscriptText().trim());
        enterString("\033[?1049l");
        assertFalse(mTerminal.isAlternateBufferActive());
        assertEquals("Main screen must stay intact after DECSTR + redraw inside alt screen",
            "MAIN", mTerminal.getScreen().getTranscriptText().trim());
        // Leaving alternate screen after DECSTR must restore the saved main cursor (col 4), not (0, 0).
        enterString("!");
        assertEquals("MAIN!", mTerminal.getScreen().getTranscriptText().trim());

        // Hard reset (RIS / ESC c) and public reset() must still escape a stuck alternate screen.
        enterString("\033[?1049hALT");
        assertTrue(mTerminal.isAlternateBufferActive());
        mTerminal.reset();
        assertFalse(mTerminal.isAlternateBufferActive());
        assertEquals("MAIN!", mTerminal.getScreen().getTranscriptText().trim());
    }

    public void testClearTranscriptAndHardResetReleaseAutoScrollLockWhileDecstrPreservesIt() {
        withTerminalSized(8, 3);
        numberedRows(0, 6);
        mTerminal.toggleAutoScrollDisabled();
        assertTrue(mTerminal.isAutoScrollDisabled());

        // Soft DECSTR (CSI ! p) must NOT clear user's scroll lock.
        enterString("\033[!p");
        assertTrue(mTerminal.isAutoScrollDisabled());

        // Inline TUI SIGWINCH replay pattern: CSI 3 J (clear scrollback) + CSI 2 J + CSI H + full transcript replay.
        // Releasing stale scroll-lock on CSI 3 J ensures the replayed conversation lands at the bottom (0)
        // instead of pinning to line 1 at -activeTranscriptRows.
        enterString("\033[3J\033[2J\033[H");
        assertFalse(mTerminal.isAutoScrollDisabled());
        numberedRows(0, 12);
        assertTop(0, "row9");

        // Hard reset() also clears stale scroll-lock.
        mTerminal.toggleAutoScrollDisabled();
        assertTrue(mTerminal.isAutoScrollDisabled());
        mTerminal.reset();
        assertFalse(mTerminal.isAutoScrollDisabled());
    }
}
