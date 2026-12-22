package com.termux.terminal;

/** Compare overlapping self-copies with the existing cross-row writer and an isolated source. */
public class TerminalRowCopyTest extends TerminalTestCase {
    private static final int COLUMNS = 8;

    private TerminalRow fixture(int kind, boolean links, int wrap) {
        TerminalRow row = new TerminalRow(COLUMNS, TextStyle.NORMAL);
        for (int col = 0; col < COLUMNS - (wrap == 2 ? 1 : 0); col++) {
            row.setChar(col, col == COLUMNS - 1 ? ' ' : 'a' + col,
                TextStyle.encode(col + 1, 10 + col, col % 2 == 0 ? TextStyle.CHARACTER_ATTRIBUTE_BOLD : 0),
                links && col % 3 != 0 ? col + 1 : 0);
        }
        switch (kind) {
            case 1:
                row.setChar(1, '界', row.getStyle(1), links ? 20 : 0);
                row.setChar(2, 0x0308, row.getStyle(1));
                row.setChar(4, 0x1D11E, row.getStyle(4), links ? 21 : 0);
                row.setChar(5, 0x2070E, row.getStyle(5), links ? 22 : 0);
                break;
            case 2:
                row.setChar(2, ' ', TextStyle.encodeTerminalBitmap(3, 1, 2), links ? 23 : 0);
                break;
            case 3:
                // A conservative complex flag remains set after the text becomes single-width again.
                row.setChar(2, 0x1D11E, row.getStyle(2));
                row.setChar(2, 'c', row.getStyle(2), links ? 24 : 0);
                break;
            default:
                break;
        }
        if (wrap != 0) row.setLineWrap(wrap == 2);
        row.recordSemanticMarker(TerminalRow.SEMANTIC_OUTPUT_START, 3);
        row.recordSemanticMarker(TerminalRow.SEMANTIC_COMMAND_FINISHED, 6);
        return row;
    }

    private String selectedWithNextRow(TerminalRow row) {
        TerminalBuffer buffer = new TerminalBuffer(COLUMNS, 2, 2);
        buffer.mLines[0] = row;
        buffer.setChar(0, 1, '中', TextStyle.NORMAL);
        return buffer.getSelectedText(0, 0, COLUMNS - 1, 1);
    }

    private void assertSameRow(String context, TerminalRow expected, TerminalRow actual) {
        assertEquals(context, new String(expected.mText, 0, expected.getSpaceUsed()),
            new String(actual.mText, 0, actual.getSpaceUsed()));
        for (int col = 0; col < COLUMNS; col++) {
            assertEquals(context + " style col=" + col, expected.getStyle(col), actual.getStyle(col));
            assertEquals(context + " link col=" + col, expected.getHyperlinkId(col), actual.getHyperlinkId(col));
            assertEquals(context + " index col=" + col, expected.findStartOfColumn(col), actual.findStartOfColumn(col));
        }
        assertEquals(context, expected.textEndIndex(0, expected.getSpaceUsed()),
            actual.textEndIndex(0, actual.getSpaceUsed()));
        assertEquals(context, expected.isLineWrapped(), actual.isLineWrapped());
        assertEquals(context, selectedWithNextRow(expected), selectedWithNextRow(actual));
        assertEquals(context, expected.mSemanticFlags, actual.mSemanticFlags);
        assertEquals(context, 3, actual.mSemanticMarkers.outputStartCol);
        assertEquals(context, 6, actual.mSemanticMarkers.commandEndCol);
        if (expected.mHyperlinkIds == null) assertNull(context, actual.mHyperlinkIds);
    }

    private void checkCopies(int kind) {
        for (boolean links : new boolean[]{false, true}) {
            for (int wrap = 0; wrap < 3; wrap++) {
                for (int start = 0; start <= COLUMNS; start++) {
                    for (int end = start; end <= COLUMNS; end++) {
                        int length = end - start;
                        for (int destination = 0; destination <= COLUMNS - length; destination++) {
                            TerminalRow actual = fixture(kind, links, wrap);
                            TerminalRow expected = fixture(kind, links, wrap);
                            TerminalRow source = fixture(kind, links, wrap);
                            String context = "kind=" + kind + " links=" + links + " wrap=" + wrap
                                + " source=[" + start + "," + end + ") destination=" + destination;
                            actual.copyInterval(actual, start, end, destination);
                            expected.copyInterval(source, start, end, destination);
                            assertSameRow(context, expected, actual);
                        }
                    }
                }
            }
        }
    }

    public void testOverlappingCopyCarriesWrittenSpacesButReleasesUnwrittenSuffix() {
        TerminalRow row = new TerminalRow(COLUMNS, TextStyle.NORMAL);
        row.setChar(0, 'a', TextStyle.NORMAL);
        row.setChar(1, ' ', TextStyle.NORMAL);
        row.copyInterval(row, 0, 7, 1);
        assertEquals("aa ", new String(row.mText, 0, row.reflowEndIndex()));
        row.copyInterval(row, 7, 8, 2);
        assertEquals("aa", new String(row.mText, 0, row.reflowEndIndex()));
    }

    public void testInsertBlanksClearsFirstHalfOfClippedWideGlyph() {
        withTerminalSized(4, 2).enterString("a界Z\033[H\033[2@").assertLineIs(0, "  a ");
        assertFalse(mTerminal.getScreen().getRow(0).isColumnWritten(3));

        // Even if the clipped half is the only source cell, replace the old destination and its link.
        TerminalRow row = new TerminalRow(4, TextStyle.NORMAL);
        long style = TextStyle.encode(1, 2, 0);
        row.setChar(1, '界', style, 42);
        row.setChar(3, 'Z', TextStyle.NORMAL, 7);
        row.copyInterval(row, 1, 2, 3);
        assertEquals(" 界 ", new String(row.mText, 0, row.getSpaceUsed()));
        assertEquals(style, row.getStyle(3));
        assertEquals(0, row.getHyperlinkId(3));
        assertFalse(row.isColumnWritten(3));
    }

    public void testClippedSecondHalfOfWideGlyphDoesNotCopyItsCombiningMark() {
        TerminalRow source = new TerminalRow(COLUMNS, TextStyle.NORMAL);
        source.setChar(1, '界', TextStyle.NORMAL);
        source.setChar(1, 0x0308, TextStyle.NORMAL);
        source.setChar(3, 'x', TextStyle.NORMAL);
        TerminalRow destination = new TerminalRow(COLUMNS, TextStyle.NORMAL);
        destination.copyInterval(source, 2, 4, 0);
        assertEquals(" x", new String(destination.mText, 0, destination.reflowEndIndex()));
    }

    public void testSingleWidthOverlapsMatchIsolatedSourceIncludingWrittenWrapPadding() {
        checkCopies(0);
    }

    public void testComplexOverlapsKeepExistingWriterSemantics() {
        checkCopies(1);
        checkCopies(3);
    }

    public void testBitmapOverlapsKeepExistingWriterSemantics() {
        checkCopies(2);
    }
}
