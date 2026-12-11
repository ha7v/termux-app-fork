package com.termux.terminal;

/** Reflow must distinguish an insertion boundary, a written blank and unused wrap padding. */
public class ReflowBoundaryTest extends TerminalTestCase {
    public void testPendingMarginWriteContinuesAfterWidening() {
        withTerminalSized(5, 4).enterString("abcde");
        resize(8, 4).assertCursorAt(0, 5).enterString("X");
        assertEquals("abcdeX", mTerminal.getScreen().getTranscriptText());
        assertCursorAt(0, 6);
    }

    public void testPendingMarginSurvivesWideningAndReturnWithCombiningInput() {
        withTerminalSized(5, 4).enterString("abcde");
        resize(8, 4).resize(5, 4).assertCursorAt(0, 4).enterString("\u0301X");
        assertEquals("abcde\u0301X", mTerminal.getScreen().getTranscriptText());
    }

    public void testExplicitPositionOnWrittenCellStillOverwritesAtNewMargin() {
        withTerminalSized(8, 4).enterString("abcde\033[1;5H");
        resize(5, 4).assertCursorAt(0, 4).enterString("X");
        assertEquals("abcdX", mTerminal.getScreen().getTranscriptText());
    }

    public void testPendingMarginWriteContinuesAfterNarrowingAndWideningAgain() {
        withTerminalSized(8, 4).enterString("abcdefgh");
        resize(5, 4).assertCursorAt(1, 3).enterString("X");
        resize(12, 4).enterString("Y");
        assertEquals("abcdefghXY", mTerminal.getScreen().getTranscriptText());
    }

    public void testPendingBoundaryAtNewMarginRetainsCombiningAndDelayedWrap() {
        withTerminalSized(6, 4).enterString("abcdef");
        resize(3, 4).assertCursorAt(1, 2).enterString("\u0301G");
        assertEquals("abcdef\u0301G", mTerminal.getScreen().getTranscriptText());
        assertCursorAt(2, 1);
    }

    public void testPendingWideGlyphMapsAfterBothCellsAndCombiningStaysOnGlyph() {
        withTerminalSized(5, 4).enterString("abc中");
        resize(8, 4).assertCursorAt(0, 5).enterString("\u0301X");
        assertEquals("abc中\u0301X", mTerminal.getScreen().getTranscriptText());

        withTerminalSized(5, 4).enterString("abc中");
        resize(3, 4).assertCursorAt(1, 2).enterString("\u0301X");
        resize(8, 4).enterString("Y");
        assertEquals("abc中\u0301XY", mTerminal.getScreen().getTranscriptText());
    }

    public void testHeightOnlyResizeRetainsPendingWrap() {
        withTerminalSized(5, 4).enterString("abcde");
        resize(5, 5).enterString("X");
        assertEquals("abcdeX", mTerminal.getScreen().getTranscriptText());
        assertCursorAt(1, 1);
    }

    public void testDisabledAutowrapStillMapsTheOverwriteCell() {
        withTerminalSized(5, 4).enterString("\033[?7labcde");
        resize(8, 4).assertCursorAt(0, 4).enterString("X");
        assertEquals("abcdX", mTerminal.getScreen().getTranscriptText());
    }

    public void testPendingWriteAtHorizontalMarginMapsToInsertionBoundary() {
        withTerminalSized(10, 4).enterString("\033[?69h\033[1;5sabcde");
        resize(12, 4).enterString("X");
        assertEquals("abcdeX", mTerminal.getScreen().getTranscriptText());
    }

    public void testReflowCursorAnchorDoesNotTurnUnwrittenBlankIntoText() {
        withTerminalSized(5, 4).enterString("ABCD");
        resize(8, 4).resize(5, 4).enterString("中");
        assertEquals("ABCD中", mTerminal.getScreen().getTranscriptText());
    }

    public void testWrittenMarginSpaceSurvivesCursorMotionAndReflow() {
        withTerminalSized(5, 4).enterString("ABCD \033[1;5H中");
        assertEquals("ABCD 中", mTerminal.getScreen().getTranscriptText());
        resize(9, 4).resize(5, 4);
        assertEquals("ABCD 中", mTerminal.getScreen().getTranscriptText());
        int[] offset = {-1};
        assertEquals("中", mTerminal.getScreen().getWordAtLocation(0, 1, offset));
        assertEquals(0, offset[0]);
    }

    public void testWrittenTrailingSpaceRemainsWrittenAfterRoundTripResize() {
        withTerminalSized(5, 4).enterString("ABCD \r");
        resize(8, 4).resize(5, 4).enterString("\033[1;5H中");
        assertEquals("ABCD 中", mTerminal.getScreen().getTranscriptText());
    }

    public void testLineAndRectangleEraseReleaseWrittenMarginSpace() {
        for (String erase : new String[]{"\033[K", "\033[?K", "\033[1;5;1;5$z"}) {
            withTerminalSized(5, 4).enterString("ABCD \033[1;5H").enterString(erase).enterString("中");
            assertEquals(erase, "ABCD中", mTerminal.getScreen().getTranscriptText());
        }
    }

    public void testErasingLogicalSuffixBeforePhysicalMarginReleasesItForNarrowing() {
        withTerminalSized(8, 4).enterString("ABCD \033[1;5H\033[X\r");
        resize(5, 4).enterString("\033[1;5H中");
        assertEquals("ABCD中", mTerminal.getScreen().getTranscriptText());
    }

    public void testErasingFirstHalfOfTrailingWideGlyphReleasesBothCells() {
        withTerminalSized(5, 4).enterString("abc中\033[1;4H\033[X\r");
        resize(4, 4).enterString("\033[1;4H中");
        assertEquals("abc中", mTerminal.getScreen().getTranscriptText());
    }

    public void testOverlappingWideWriteReleasesTheOldGlyphsTrailingCell() {
        withTerminalSized(6, 4).enterString("abcd中\033[1;4H界\033[1;6H中");
        assertEquals("abc界中", mTerminal.getScreen().getTranscriptText());
    }

    public void testSelectiveRectangleEraseKeepsWideProtectionAndErasedCellColor() {
        withTerminalSized(6, 4).enterString("AB\033[1\"q\033[41m中\033[0\"q\033[42m \033[0m\r");
        enterString("\033[1;4;1;5${");
        resize(5, 4);
        assertEquals(1, TextStyle.decodeBackColor(getStyleAt(0, 3)));
        assertEquals(2, TextStyle.decodeBackColor(getStyleAt(0, 4)));
        enterString("\033[1;5H界");
        assertEquals("AB中界", mTerminal.getScreen().getTranscriptText());
    }

    public void testProtectedBlankDoesNotKeepAnErasedCellWritten() {
        int protection = TextStyle.CHARACTER_ATTRIBUTE_PROTECTED;
        for (String erase : new String[]{"\033[?K", "\033[1;4;1;5${"}) {
            withTerminalSized(5, 4).enterString("ABCD \033[1;5H\033[1\"q\033[X\033[0\"q");
            enterString("\033[1;4H").enterString(erase).enterString("\r");
            resize(4, 4);
            assertEquals(erase, protection, TextStyle.decodeEffect(getStyleAt(1, 0)) & protection);
            enterString("\033[1;4H中");
            assertEquals(erase, "ABC中", mTerminal.getScreen().getTranscriptText());
        }
    }

    public void testTrailingStyledLinkedSpacesSurviveShrinkAndGrowth() {
        withTerminalSized(8, 5).enterString("ab\033[41m\033]8;;https://example.org/space\007   \033]8;;\007\033[0m\r");
        resize(4, 5);
        assertEquals(1, TextStyle.decodeBackColor(getStyleAt(1, 0)));
        assertEquals("https://example.org/space", mTerminal.getScreen().getHyperlinkAt(0, 1));
        resize(10, 5);
        for (int column = 2; column < 5; column++) {
            assertEquals(1, TextStyle.decodeBackColor(getStyleAt(0, column)));
            assertEquals("https://example.org/space", mTerminal.getScreen().getHyperlinkAt(column, 0));
        }
        assertEquals(TextStyle.NORMAL, getStyleAt(0, 5));
    }

    public void testErasedStyledSpaceAndBitmapSliceSurviveReflow() {
        withTerminalSized(8, 4).enterString("ab\033[41m\033[K\033[0m\r");
        resize(10, 4);
        for (int column = 2; column < 8; column++) assertEquals(1, TextStyle.decodeBackColor(getStyleAt(0, column)));
        assertEquals(TextStyle.NORMAL, getStyleAt(0, 8));

        withTerminalSized(8, 4).enterString("a\r");
        long bitmap = TextStyle.encodeTerminalBitmap(3, 1, 2);
        mTerminal.getScreen().setChar(5, 0, ' ', bitmap);
        resize(10, 4);
        assertEquals(bitmap, getStyleAt(0, 5));
    }

    public void testClearedRowBackgroundSurvivesWidthChangeWithoutAddingLogicalText() {
        withTerminalSized(5, 4).enterString("\033[41m\033[2J\033[0mA\r");
        resize(8, 4);
        assertEquals("A", mTerminal.getScreen().getTranscriptText());
        for (int column = 1; column < 8; column++) assertEquals(1, TextStyle.decodeBackColor(getStyleAt(0, column)));
        resize(5, 4).enterString("\033[1;5H中");
        assertEquals("A   中", mTerminal.getScreen().getTranscriptText());
    }

    public void testHeightShrinkPreservesDecoratedBlankFooter() {
        withTerminalSized(5, 4).enterString("A\033[4;1H\033[41m  \033[0m\033[H");
        resize(5, 2);
        assertEquals(1, TextStyle.decodeBackColor(getStyleAt(1, 0)));
        assertEquals('A', mTerminal.getScreen().getRow(-2).mText[0]);
    }

    public void testAlternateScreenInsertLineThenShrinkKeepsVisibleText() {
        withTerminalSized(5, 4).enterString("\033[?1049hA\033[H\033[L");
        resize(5, 2).assertLinesAre("     ", "A    ");
    }

    public void testInsertLinePreservesCopiedRowBackgroundWhenWidened() {
        withTerminalSized(5, 4).enterString("\033[41m\033[2K\033[0mABCD\033[H\033[L");
        resize(8, 4).assertLinesAre("        ", "ABCD    ", "        ", "        ");
        for (int column = 4; column < 8; column++) assertEquals(1, TextStyle.decodeBackColor(getStyleAt(1, column)));
    }

    public void testAlternateScreenClearDoesNotMakeUnwrittenMarginSpaceText() {
        withTerminalSized(5, 4).enterString("\033[?1049hABCD中");
        assertEquals("ABCD中", mTerminal.getScreen().getTranscriptText());
    }
}
