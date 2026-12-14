package com.termux.terminal;

/**
 * <pre>
 * "CSI ? Pm h", DEC Private Mode Set (DECSET)
 * </pre>
 * <p/>
 * and
 * <p/>
 * <pre>
 * "CSI ? Pm l", DEC Private Mode Reset (DECRST)
 * </pre>
 * <p/>
 * controls various aspects of the terminal
 */
public class DecSetTest extends TerminalTestCase {

    public void testRestoreDecModesPreservesDisabledValuesAndUnrelatedModes() {
        withTerminalSized(8, 3);
        enterString("\033[?25l\033[?2004h\033[?25;2004s");
        enterString("\033[?25h\033[?2004l\033[?1004h\033[?25;2004r");
        assertFalse(mTerminal.isCursorEnabled());
        assertTrue(mTerminal.isBracketedPasteEnabled());
        assertTrue(mTerminal.isSendFocusEventsEnabled());

        // Saving the same flag a second time must overwrite a previously saved true bit.
        enterString("\033[?2004l\033[?2004s\033[?2004h\033[?2004r");
        assertFalse(mTerminal.isBracketedPasteEnabled());
    }

    public void testResetClearsRenditionRepeatAndSavedCharacterSets() {
        for (String reset : new String[]{"\033c", "\033[!p"}) {
            withTerminalSized(8, 4).enterString("\033[1;4m\033(0q\0337").enterString(reset);
            enterString("\033[HX");
            assertEquals(TextStyle.NORMAL, getStyleAt(0, 0));
            enterString("\0338q");
            assertEquals('q', mTerminal.getScreen().getRow(0).mText[0]);
            enterString(reset).enterString("\033[2;1H\033[3b");
            assertLineIs(1, "        ");
        }
    }

    public void testRestoringMouseTrackingDoesNotEnableEveryMutuallyExclusiveMode() {
        withTerminalSized(8, 3);
        enterString("\033[?1002h\033[?1000;1002;1003s\033[?1003h\033[?1000;1002;1003r");
        assertTrue(mTerminal.isMouseTrackingActive());
        assertFalse(mTerminal.isMouseTrackingAnyEvent());
        enterString("\033[?1002l");
        assertFalse(mTerminal.isMouseTrackingActive());
    }

	/** DECSET 25, DECTCEM, controls visibility of the cursor. */
	public void testEnableDisableCursor() {
		withTerminalSized(3, 3);
		assertTrue("Initially the cursor should be enabled", mTerminal.isCursorEnabled());
		enterString("\033[?25l"); // Disable Cursor (DECTCEM).
		assertFalse(mTerminal.isCursorEnabled());
		enterString("\033[?25h"); // Enable Cursor (DECTCEM).
		assertTrue(mTerminal.isCursorEnabled());

		enterString("\033[?25l"); // Disable Cursor (DECTCEM), again.
		assertFalse(mTerminal.isCursorEnabled());
		mTerminal.reset();
		assertTrue("Resetting the terminal should enable the cursor", mTerminal.isCursorEnabled());

		enterString("\033[?25l");
		assertFalse(mTerminal.isCursorEnabled());
		enterString("\033c"); // RIS resetting should enabled cursor.
		assertTrue(mTerminal.isCursorEnabled());
	}

	/** DECSET 2004, controls bracketed paste mode. */
	public void testBracketedPasteMode() {
		withTerminalSized(3, 3);

		mTerminal.paste("a");
		assertEquals("Pasting 'a' should output 'a' when bracketed paste mode is disabled", "a", mOutput.getOutputAndClear());

		enterString("\033[?2004h"); // Enable bracketed paste mode.
		mTerminal.paste("a");
		assertEquals("Pasting when in bracketed paste mode should be bracketed", "\033[200~a\033[201~", mOutput.getOutputAndClear());

		enterString("\033[?2004l"); // Disable bracketed paste mode.
		mTerminal.paste("a");
		assertEquals("Pasting 'a' should output 'a' when bracketed paste mode is disabled", "a", mOutput.getOutputAndClear());

		enterString("\033[?2004h"); // Enable bracketed paste mode, again.
		mTerminal.paste("a");
		assertEquals("Pasting when in bracketed paste mode again should be bracketed", "\033[200~a\033[201~", mOutput.getOutputAndClear());

		mTerminal.paste("\033ab\033cd\033");
		assertEquals("Pasting an escape character should not input it", "\033[200~abcd\033[201~", mOutput.getOutputAndClear());
		mTerminal.paste("\u0081ab\u0081cd\u009F");
		assertEquals("Pasting C1 control codes should not input it", "\033[200~abcd\033[201~", mOutput.getOutputAndClear());

		mTerminal.reset();
		mTerminal.paste("a");
		assertEquals("Terminal reset() should disable bracketed paste mode", "a", mOutput.getOutputAndClear());
	}

	/** DECSET 7, DECAWM, controls wraparound mode. */
	public void testWrapAroundMode() {
		// Default with wraparound:
		withTerminalSized(3, 3).enterString("abcd").assertLinesAre("abc", "d  ", "   ");
		// With wraparound disabled:
		withTerminalSized(3, 3).enterString("\033[?7labcd").assertLinesAre("abd", "   ", "   ");
		enterString("efg").assertLinesAre("abg", "   ", "   ");
		// Re-enabling wraparound:
		enterString("\033[?7hhij").assertLinesAre("abh", "ij ", "   ");
	}

	/** DECSET 1004 focus in/out event reporting with transition deduplication. */
	public void testFocusEventsDecset1004() {
		withTerminalSized(5, 3);
		mTerminal.reportFocusChange(true);
		assertEquals("", mOutput.getOutputAndClear());

		enterString("\033[?1004h");
		assertTrue(mTerminal.isSendFocusEventsEnabled());
		// Redundant focus=true does not emit duplicate CSI I:
		mTerminal.reportFocusChange(true);
		assertEquals("", mOutput.getOutputAndClear());

		mTerminal.reportFocusChange(false);
		assertEquals("\033[O", mOutput.getOutputAndClear());
		mTerminal.reportFocusChange(false);
		assertEquals("", mOutput.getOutputAndClear());

		mTerminal.reportFocusChange(true);
		assertEquals("\033[I", mOutput.getOutputAndClear());

		enterString("\033[?1004l");
		mTerminal.reportFocusChange(false);
		assertEquals("", mOutput.getOutputAndClear());
	}

}
