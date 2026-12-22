package com.termux.terminal;

/** Reflow must distinguish an insertion boundary, a written blank and unused wrap padding. */
public class ReflowBoundaryTest extends TerminalTestCase {
    public void testWideGlyphOutsideHorizontalMarginsUsesPhysicalRightEdge() {
        String lastCell = "\033[?69h\033[2;4s\033[1;8H";
        withTerminalSized(8, 3).enterString(lastCell + "界").assertCursorAt(1, 3);
        assertLinesAre("        ", " 界     ", "        ").assertLineWraps(true, false, false);

        withTerminalSized(8, 3).enterString("\033[?7l" + lastCell + "界").assertCursorAt(0, 7);
        assertLinesAre("        ", "        ", "        ").assertLineWraps(false, false, false);

        // IRM shifts to the physical edge, and a delayed wrap there still starts at the left margin.
        withTerminalSized(8, 3).enterString("\033[?69h\033[2;4s\033[1;5Habcd\033[1;5H\033[4h界");
        assertLineIs(0, "    界ab");
        enterString("XY!").assertCursorAt(1, 2);
        assertLineIs(0, "    界XY");
        assertLineIs(1, " !      ");
    }

    public void testSavedWrapAndSemanticBoundaryOutsideHorizontalMarginsUsePhysicalEdge() {
        withTerminalSized(8, 3).enterString("\033[?69h\033[2;4s\033[1;5H\033]133;C\007ab界\033]133;D\007");
        assertEquals("ab界", mTerminal.getScreen().getLastCommandOutput());
        enterString("\0337\033[H\0338!").assertCursorAt(1, 2);
        assertLinesAre("    ab界", " !      ", "        ");
    }

    public void testRejectedWideGlyphDoesNotMutateRow() {
        TerminalRow row = new TerminalRow(4, TextStyle.NORMAL);
        row.setChar(0, 'a', TextStyle.NORMAL);
        org.junit.Assert.assertThrows(IllegalArgumentException.class,
            () -> row.setChar(3, '界', TextStyle.encode(1, 2, 0), 99));
        assertFalse(row.mHasNonOneWidthOrSurrogateChars);
        assertEquals("a   ", new String(row.mText, 0, row.getSpaceUsed()));
        assertEquals(1, row.reflowEndIndex());
        assertEquals(TextStyle.NORMAL, row.getStyle(3));
        assertEquals(0, row.getHyperlinkId(3));
    }

    public void testTrailingBlankDoesNotScrollExactlyFittingAlternateScreenText() {
        withTerminalSized(6, 2).enterString("\033[?1049habcdef");
        resize(3, 2).assertLinesAre("abc", "def").assertCursorAt(1, 2).assertLineWraps(true, false);
        assertEquals("abcdef", mTerminal.getScreen().getTranscriptText());
    }

    public void testCellAnchorsTrackWideGlyphHalvesInteriorBlanksAndTrailingSpace() {
        withTerminalSized(8, 6).enterString("abc界\u0301d\r\n\r\nok");
        TerminalBuffer screen = mTerminal.getScreen();
        TerminalBuffer.ResizeAnchor[] anchors = {
            new TerminalBuffer.ResizeAnchor(0, 3), new TerminalBuffer.ResizeAnchor(0, 4),
            new TerminalBuffer.ResizeAnchor(0, 6), new TerminalBuffer.ResizeAnchor(0, 7),
            new TerminalBuffer.ResizeAnchor(1, 2), new TerminalBuffer.ResizeAnchor(3, 1),
            new TerminalBuffer.ResizeAnchor(5, 0)
        };
        screen.resize(4, 6, screen.mTotalRows, new int[]{2, 2}, TextStyle.NORMAL, false, true, false, null, anchors);
        // abc / 界́d / [interior blank] / ok / [two trailing blanks]
        int[][] expected = {{1, 0}, {1, 1}, {1, 3}, {1, 3}, {2, 2}, {4, 1}};
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i][0], anchors[i].getRow());
            assertEquals(expected[i][1], anchors[i].getColumn());
            assertEquals(i != 3, anchors[i].hasCell()); // The fourth anchor clips at the new right edge.
        }
        assertFalse(anchors[6].placed); // No room for the final trailing blank; do not scroll to fit it.
    }

    public void testExplicitDefaultTrailingBackgroundSurvivesActiveGreenSgr() {
        for (String erase : new String[]{"\033[2K", "\033[2J"}) {
            withTerminalSized(6, 3).enterString("\033[2;1H\033[0m" + erase + "\033[HA\033[42m");
            for (int columns : new int[]{8, 4}) {
                resize(columns, 3);
                for (int col = 0; col < columns; col++) {
                    assertEquals(TextStyle.NORMAL, getStyleAt(1, col));
                    if (erase.equals("\033[2K")) assertBackgroundColorAt(2, col, 2);
                    else assertEquals(TextStyle.NORMAL, getStyleAt(2, col));
                }
            }
        }
    }

    public void testLineMovesCarryWrapAndSemanticMarkersAndClearVacatedRows() {
        String output = "$\033]133;C\007abcdef\033]133;D\007!";
        for (String move : new String[]{"\033[L", "\033[T"}) {
            withTerminalSized(5, 4).enterString(output + "\033[H" + move);
            assertLinesAre("     ", "$abcd", "ef!  ", "     ").assertLineWraps(false, true, false, false);
            TerminalBuffer screen = mTerminal.getScreen();
            assertEquals(0, screen.getSemanticFlags(0));
            assertNull(screen.getRow(0).mSemanticMarkers);
            assertEquals(TerminalRow.SEMANTIC_OUTPUT_START, screen.getSemanticFlags(1));
            assertEquals(TerminalRow.SEMANTIC_COMMAND_FINISHED, screen.getSemanticFlags(2));
            assertEquals("abcdef", screen.getLastCommandOutput());
            resize(8, 4).assertLineIs(1, "$abcdef!");
            assertEquals("abcdef", screen.getLastCommandOutput());
        }

        withTerminalSized(5, 4).enterString("\033[3;1H" + output + "\033[H\033[M");
        assertLinesAre("     ", "$abcd", "ef!  ", "     ").assertLineWraps(false, true, false, false);
        TerminalBuffer screen = mTerminal.getScreen();
        assertEquals(0, screen.getSemanticFlags(3));
        assertNull(screen.getRow(3).mSemanticMarkers);
        assertEquals("abcdef", screen.getLastCommandOutput());
    }

    public void testRectangularCopyLeavesWrapAndSemanticMarkersOnTheirOwnRows() {
        withTerminalSized(5, 4).enterString("\033]133;C\007abcdef\033]133;D\007\033[1;1;1;5;1;3;1;1$v");
        assertLineIs(2, "abcde");
        assertLineWraps(true, false, false, false);
        assertEquals(0, mTerminal.getScreen().getSemanticFlags(2));
        assertEquals("abcdef", mTerminal.getScreen().getLastCommandOutput());
    }

    public void testMainScreenPendingWriteSurvivesResizeInsideFullScreenProgram() {
        for (int columns : new int[] {3, 5, 8}) {
            withTerminalSized(5, 4).enterString("abc中\033[?1049h\033[Heditor");
            resize(columns, 5).enterString("\033[?1049l\u0301X");
            assertEquals("columns=" + columns, "abc中\u0301X", mTerminal.getScreen().getTranscriptText());
        }
    }

    public void testExplicitPositionAtMarginStillOverwritesAfterAlternateScreen() {
        withTerminalSized(5, 4).enterString("abcde\033[1;5H\033[?1049h\033[Heditor");
        resize(8, 4).enterString("\033[?1049lX");
        assertEquals("abcdX", mTerminal.getScreen().getTranscriptText());
    }

    public void testAlternateScreenDoesNotInheritPendingWriteAtRightMargin() {
        withTerminalSized(5, 3).enterString("abcde\033[?1049hX");
        assertLinesAre("    X", "     ", "     ");
        enterString("\033[?1049lF");
        assertEquals("abcdeF", mTerminal.getScreen().getTranscriptText());
    }

    public void testReenteringAlternateScreenStartsWithNoOldCommandMarkers() {
        withTerminalSized(5, 4).enterString("\033[?1049h\033]133;C\007answer\033]133;D\007");
        assertTrue(mTerminal.getScreen().hasSemanticCommandOutput());
        enterString("\033[?1049l\033[?1049h");
        assertFalse(mTerminal.getScreen().hasSemanticCommandOutput());
    }

    public void testEnteringStaleAlternateScreenDoesNotReflowTheMainCursorThroughOldText() {
        withTerminalSized(5, 4).enterString("\033[?1049h12345678901234567890\033[?1049l");
        resize(3, 5).placeCursorAndAssert(4, 2);
        enterString("\033[?1049h").assertCursorAt(4, 2);
        assertEquals("", mTerminal.getScreen().getTranscriptText());
        enterString("\033[?1049l").assertCursorAt(4, 2);
    }

    public void testSavedCursorKeepsDelayedWrapInSameScreen() {
        withTerminalSized(5, 4).enterString("abcde\0337\033[H\0338\u0301X");
        assertEquals("abcde\u0301X", mTerminal.getScreen().getTranscriptText());
    }

    public void testDisablingAutowrapCancelsPendingWriteBeforeReflow() {
        withTerminalSized(5, 3).enterString("abcde\033[?7l");
        resize(8, 3).enterString("X");
        assertEquals("abcdX", mTerminal.getScreen().getTranscriptText());
    }

    public void testWidthChangeRetainsTrailingErasedRowBackgroundsWithoutAddingHistory() {
        withTerminalSized(5, 4).enterString("A\033[3;1H\033[41m\033[2K\033[4;1H\033[42m\033[2K\033[0m\033[H");
        for (int columns : new int[]{8, 4, 6}) {
            resize(columns, 4).assertCursorAt(0, 0);
            for (int column = 0; column < columns; column++) {
                assertEquals(1, TextStyle.decodeBackColor(getStyleAt(2, column)));
                assertEquals(2, TextStyle.decodeBackColor(getStyleAt(3, column)));
            }
            assertEquals(0, mTerminal.getScreen().getActiveTranscriptRows());
            assertEquals("A", mTerminal.getScreen().getTranscriptText());
        }
    }

    public void testTrailingBackgroundsOnlyFillAvailableRowsAfterWrapping() {
        withTerminalSized(6, 4).enterString("\033[41m\033[2J\033[0mabcdef");
        resize(3, 4).assertCursorAt(1, 2);
        assertEquals("abcdef", mTerminal.getScreen().getTranscriptText());
        assertEquals(0, mTerminal.getScreen().getActiveTranscriptRows());
        assertEquals(1, TextStyle.decodeBackColor(getStyleAt(2, 0)));
        assertEquals(1, TextStyle.decodeBackColor(getStyleAt(3, 0)));
    }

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

    public void testShiftFullLinesClearsBrokenSoftWrapsAtRegionBoundaries() {
        // Scroll down (SD) inside top 2 rows evicts continuation 'x'; row 1 must not stay soft-wrapped into fixed footer.
        withTerminalSized(4, 4).enterString("abcdx\r\nfoot\033[1;2r\033[T");
        assertEquals("abcd\nfoot", mTerminal.getScreen().getSelectedText(0, 1, 3, 2));
        resize(8, 4).assertLinesAre("        ", "abcd    ", "foot    ", "        ");

        // Insert line (IL) inside a scroll region also clears the broken wrap against the fixed footer.
        withTerminalSized(4, 4).enterString("abcdx\r\nfoot\033[1;2r\033[H\033[L");
        assertEquals("abcd\nfoot", mTerminal.getScreen().getSelectedText(0, 1, 3, 2));

        // Delete line (DL) on row 1 splits row 0 from its continuation 'x', and moves row 2 above a new blank row.
        withTerminalSized(4, 4).enterString("abcdx\r\nefghy\033[2;3r\033[2;1H\033[M");
        assertLineWraps(false, false, false, false);
    }

    public void testWideWrapFromPhysicalLastColumnReevaluatesHorizontalRightMargin() {
        // Horizontal region is cols 2..3 (width 2). Wrapping '界' from physical col 8 into the region
        // fills cols 2..3 and sets pending-wrap so 'Z' wraps onto row 3 inside the region rather than col 4.
        withTerminalSized(8, 3).enterString("\033[?69h\033[2;3s\033[1;8H界Z");
        assertLinesAre("        ", " 界     ", " Z      ");
    }
}
