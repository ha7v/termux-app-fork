package com.termux.terminal;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import android.graphics.Bitmap;

/**
 * A circular buffer of {@link TerminalRow}:s which keeps notes about what is visible on a logical screen and the scroll
 * history.
 * <p>
 * See {@link #externalToInternalRow(int)} for how to map from logical screen rows to array indices.
 */
public final class TerminalBuffer {

    public static final String LOG_TAG = "TerminalBuffer";



    private TerminalSessionClient mClient;

    TerminalRow[] mLines;
    /** The length of {@link #mLines}. */
    int mTotalRows;
    /** The number of rows and columns visible on the screen. */
    int mScreenRows, mColumns;
    /** The number of rows kept in history. */
    private int mActiveTranscriptRows = 0;
    /** The index in the circular buffer where the visible screen starts. */
    private int mScreenFirstRow = 0;


    /**
     * The {@link TerminalSixel} if a sixel command is being processed, from which the final
     * {@link TerminalBitmap} is created.
     */
    private TerminalSixel mTerminalSixel;


    /** Insertion-ordered map from bitmap ID to live {@link TerminalBitmap}, supporting FIFO budget eviction. */
    private final LinkedHashMap<Integer, TerminalBitmap> mTerminalBitmaps;
    /** During reflow some live slices still exist only in the old ring. */
    private boolean mDeferBitmapGc;

    /** Bounded deduplicated table of {@code OSC 8} hyperlinks live in this buffer (lazily allocated). */
    private HyperlinkTable mHyperlinkTable;

    /** Currently open {@code OSC 8} hyperlink ID on this screen (protected as a GC root before cells are written). */
    private int mActiveHyperlinkId;

    /** Monotonic timestamp (ms) of the last {@link TerminalBitmap} garbage collection pass. */
    private volatile long mTerminalBitmapsLastGC;

    /** Total estimated/allocated pixel bytes currently retained in {@link #mTerminalBitmaps}. */
    private volatile long mTerminalBitmapsBytes;

    /** Roving 16-bit cursor for assigning bitmap IDs without immediate reuse of evicted IDs. */
    private int mNextBitmapNum = TERMINAL_BITMAP__NUM_START;

    /** Hard per-buffer budget for retained live bitmap pixel bytes (`32 MiB`). */
    public static final long TERMINAL_BITMAPS_MAX_BYTES = 32L * 1024L * 1024L;
    /** Hard per-buffer cap on retained live bitmap count (`64`). */
    public static final int TERMINAL_BITMAPS_MAX_COUNT = 64;

    private long mMaxTerminalBitmapsBytes = TERMINAL_BITMAPS_MAX_BYTES;
    private int mMaxTerminalBitmapsCount = TERMINAL_BITMAPS_MAX_COUNT;

    /**
     * The bitmap number start for {@link #mTerminalBitmaps} keys.
     *
     * The bitmap number and coordinates are encoded in the `long` {@link TerminalRow#mStyle} for
     * the `TerminalRow` character of a column by {@link TerminalBitmap} via
     * {@link TextStyle#encodeTerminalBitmap(int, int, int)}.
     * The `TerminalRenderer.render()` then checks during rendering terminal output whether a
     * character at a row/coloumn index is a bitmap instead of text by calling
     * `TextStyle.isTerminalBitmap()`.
     */
    public static final int TERMINAL_BITMAP__NUM_START = 0;

    /**
     * The bitmap number end (exclusive) for {@link #mTerminalBitmaps} keys,
     * matching the 16-bit field in {@link TextStyle#encodeTerminalBitmap(int, int, int)}.
     */
    public static final int TERMINAL_BITMAP__NUM_END = TextStyle.MAX_TERMINAL_BITMAP_NUM;




    public TerminalBuffer(int columns, int totalRows, int screenRows) {
        this(null, columns, totalRows, screenRows);
    }

    /**
     * Create a transcript screen.
     *
     * @param client    the {@link TerminalSessionClient}.
     * @param columns    the width of the screen in characters.
     * @param totalRows  the height of the entire text area, in rows of text.
     * @param screenRows the height of just the screen, not including the transcript that holds lines that have scrolled off
     *                   the top of the screen.
     */
    public TerminalBuffer(TerminalSessionClient client, int columns, int totalRows, int screenRows) {
        mClient = client;

        mColumns = columns;
        mTotalRows = Math.max(totalRows, screenRows);
        mScreenRows = screenRows;
        mLines = newScreen(columns, mTotalRows, screenRows, TextStyle.NORMAL);
        mTerminalBitmaps = new LinkedHashMap<>();
        mTerminalBitmapsLastGC = monotonicMillis();
    }

    /** Visible rows exist from the start. Unused history slots have no row or cell arrays. */
    private static TerminalRow[] newScreen(int columns, int capacity, int screenRows, long style) {
        TerminalRow[] lines = new TerminalRow[capacity];
        for (int i = 0; i < screenRows; i++) lines[i] = new TerminalRow(columns, style);
        return lines;
    }

    private static long monotonicMillis() {
        return System.nanoTime() / 1_000_000L;
    }



    public TerminalSessionClient getClient() {
        return mClient;
    }

    synchronized void updateTerminalSessionClient(TerminalSessionClient client) {
        mClient = client;
        if (mTerminalSixel != null) mTerminalSixel.updateTerminalSessionClient(client);
    }


    public String getTranscriptText() {
        return getSelectedText(0, -getActiveTranscriptRows(), mColumns, mScreenRows).trim();
    }

    public String getTranscriptTextWithoutJoinedLines() {
        return getSelectedText(0, -getActiveTranscriptRows(), mColumns, mScreenRows, false).trim();
    }

    public String getTranscriptTextWithFullLinesJoined() {
        return getSelectedText(0, -getActiveTranscriptRows(), mColumns, mScreenRows, true, true).trim();
    }

    public String getSelectedText(int selX1, int selY1, int selX2, int selY2) {
        return getSelectedText(selX1, selY1, selX2, selY2, true);
    }

    public String getSelectedText(int selX1, int selY1, int selX2, int selY2, boolean joinBackLines) {
        return getSelectedText(selX1, selY1, selX2, selY2, joinBackLines, false);
    }

    public String getSelectedText(int selX1, int selY1, int selX2, int selY2, boolean joinBackLines, boolean joinFullLines) {
        final int columns = mColumns;
        if (columns <= 0 || mScreenRows <= 0) return "";

        selY1 = Math.max(selY1, -getActiveTranscriptRows());
        selY2 = Math.min(selY2, mScreenRows - 1);
        if (selY1 > selY2) return "";

        final StringBuilder builder = new StringBuilder();
        // Convert the inclusive end without overflowing a stale Integer.MAX_VALUE coordinate.
        final int endColumn = selX2 >= columns ? columns : selX2 + 1;
        for (int row = selY1; row <= selY2; row++) {
            // After narrowing, the first row may contribute only its line break, not its last cell.
            int x1 = row == selY1 ? Math.max(0, Math.min(columns, selX1)) : 0;
            int x2 = row == selY2 ? Math.max(x1, endColumn) : columns;
            TerminalRow lineObject = mLines[externalToInternalRow(row)];
            boolean lineFillsWidth = false;
            if (x1 < x2) {
                // findStartOfColumn already rounds the left edge down. Round the right edge
                // out too, including when a partial wide glyph follows other selected cells.
                int x1Index = lineObject.findStartOfColumn(x1);
                int x2Index = lineObject.findStartOfColumn(lineObject.snapToGlyphEnd(x2 - 1) + 1);
                int textEnd = lineObject.textEndIndex(x1Index, x2Index);
                if (textEnd > x1Index) builder.append(lineObject.mText, x1Index, textEnd - x1Index);
                lineFillsWidth = textEnd == x2Index;
            } else if (joinFullLines && row < selY2) {
                int end = lineObject.getSpaceUsed();
                lineFillsWidth = lineObject.textEndIndex(0, end) == end;
            }

            if (row < selY2 && (!joinBackLines || !lineObject.isLineWrapped()) && (!joinFullLines || !lineFillsWidth))
                builder.append('\n');
        }
        return builder.toString();
    }

    private boolean rowJoinsNext(int row) {
        TerminalRow lineObject = mLines[externalToInternalRow(row)];
        if (lineObject == null) return false;
        if (lineObject.isLineWrapped()) return true;
        int spaceUsed = lineObject.getSpaceUsed();
        return spaceUsed > 0 && lineObject.mText[spaceUsed - 1] != ' ';
    }

    /** Whether {@code externalRow} wraps or fills directly into {@code externalRow + 1}. */
    public boolean isRowJoinedWithNext(int externalRow) {
        if (externalRow < -mActiveTranscriptRows || externalRow >= mScreenRows - 1) return false;
        return rowJoinsNext(externalRow);
    }

    public String getWordAtLocation(int x, int y) {
        return getWordAtLocation(x, y, null);
    }

    /**
     * Return the token delimited by ASCII spaces around {@code (x, y)}, following joined rows only
     * while the token continues. The optional offset is a UTF-16 index within the returned token.
     */
    public String getWordAtLocation(int x, int y, int[] outOffsetInWord) {
        WordRange word = findWordAtLocation(x, y);
        if (outOffsetInWord != null && outOffsetInWord.length > 0) {
            outOffsetInWord[0] = word == null ? -1 : word.offset;
        }
        if (word == null) return "";
        if (word.startRow == word.endRow) {
            return new String(getRow(y).mText, word.startIndex, word.length);
        }

        StringBuilder builder = new StringBuilder(word.length);
        for (int row = word.startRow; row <= word.endRow; row++) {
            TerminalRow line = getRow(row);
            int start = row == word.startRow ? word.startIndex : 0;
            int end = row == word.endRow ? word.endIndex : line.textEndIndex(0, line.getSpaceUsed());
            builder.append(line.mText, start, end - start);
        }
        return builder.toString();
    }

    /**
     * Inclusive cell bounds [x1, y1, x2, y2] of the same joined token as {@link #getWordAtLocation}.
     * Returns null on whitespace, wide-character padding or out-of-range coordinates.
     */
    public int[] getWordBoundsAtLocation(int x, int y) {
        WordRange word = findWordAtLocation(x, y);
        if (word == null) return null;
        int start = getRow(word.startRow).columnAtIndex(word.startIndex);
        int end = getRow(word.endRow).columnAtIndex(word.endIndex);
        return new int[]{start, word.startRow, end - 1, word.endRow};
    }

    /** UTF-16 offsets for a token; only a selection needs to convert its endpoints to columns. */
    private static final class WordRange {
        final int startRow, startIndex, endRow, endIndex, offset, length;

        WordRange(int startRow, int startIndex, int endRow, int endIndex, int offset, int length) {
            this.startRow = startRow;
            this.startIndex = startIndex;
            this.endRow = endRow;
            this.endIndex = endIndex;
            this.offset = offset;
            this.length = length;
        }
    }

    private static boolean endsWithSpaceCell(TerminalRow row, int endIndex) {
        int i = endIndex;
        while (i > 0) {
            int cp = Character.codePointBefore(row.mText, i);
            i -= Character.charCount(cp);
            if (WcWidth.width(cp) > 0) return cp == ' ';
        }
        return false;
    }

    private WordRange findWordAtLocation(int x, int y) {
        if (x < 0 || x >= mColumns || y < -mActiveTranscriptRows || y >= mScreenRows) {
            return null;
        }
        TerminalRow tappedRow = getRow(y);
        int tappedIndex = tappedRow.findStartOfColumn(x);
        int tappedEnd = tappedRow.textEndIndex(0, tappedRow.getSpaceUsed());
        if (tappedIndex >= tappedEnd || tappedRow.mText[tappedIndex] == ' ') return null;

        int startRow = y;
        int startIndex = tappedIndex;
        int offset = 0;
        TerminalRow line = tappedRow;
        while (true) {
            int segmentEnd = startIndex;
            while (startIndex > 0 && line.mText[startIndex - 1] != ' ') startIndex--;
            // Any combining marks immediately after a space belong to that space cell, not the word.
            if (startIndex > 0) {
                while (startIndex < segmentEnd && WcWidth.width(line.mText, startIndex) <= 0) {
                    startIndex += Character.isHighSurrogate(line.mText[startIndex]) ? 2 : 1;
                }
            }
            offset += segmentEnd - startIndex;
            if (startIndex > 0 || startRow == -mActiveTranscriptRows || !rowJoinsNext(startRow - 1)) break;
            TerminalRow previous = getRow(startRow - 1);
            int previousEnd = previous.textEndIndex(0, previous.getSpaceUsed());
            if (previousEnd == 0 || endsWithSpaceCell(previous, previousEnd)) break;
            startRow--;
            startIndex = previousEnd;
            line = previous;
        }

        int endRow = y;
        int endIndex = tappedIndex;
        int wordLength = offset;
        int lineEnd = tappedEnd;
        line = tappedRow;
        while (true) {
            int segmentStart = endIndex;
            while (endIndex < lineEnd && line.mText[endIndex] != ' ') endIndex++;
            wordLength += endIndex - segmentStart;
            if (endIndex < lineEnd || endRow == mScreenRows - 1 || !rowJoinsNext(endRow)) break;
            TerminalRow next = getRow(endRow + 1);
            lineEnd = next.textEndIndex(0, next.getSpaceUsed());
            if (lineEnd == 0 || next.mText[0] == ' ') break;
            endRow++;
            endIndex = 0;
            line = next;
        }

        return new WordRange(startRow, startIndex, endRow, endIndex, offset, wordLength);
    }

    public int getActiveTranscriptRows() {
        return mActiveTranscriptRows;
    }

    public int clampTopRow(int row) {
        return Math.max(-mActiveTranscriptRows, Math.min(0, row));
    }

    public int getActiveRows() {
        return mActiveTranscriptRows + mScreenRows;
    }

    /**
     * Convert a row value from the public external coordinate system to our internal private coordinate system.
     *
     * <pre>
     * - External coordinate system: -mActiveTranscriptRows to mScreenRows-1, with the screen being 0..mScreenRows-1.
     * - Internal coordinate system: the mScreenRows lines starting at mScreenFirstRow comprise the screen, while the
     *   mActiveTranscriptRows lines ending at mScreenFirstRow-1 form the transcript (as a circular buffer).
     *
     * External ↔ Internal:
     *
     * [ ...                            ]     [ ...                                     ]
     * [ -mActiveTranscriptRows         ]     [ mScreenFirstRow - mActiveTranscriptRows ]
     * [ ...                            ]     [ ...                                     ]
     * [ 0 (visible screen starts here) ]  ↔  [ mScreenFirstRow                         ]
     * [ ...                            ]     [ ...                                     ]
     * [ mScreenRows-1                  ]     [ mScreenFirstRow + mScreenRows-1         ]
     * </pre>
     *
     * @param externalRow a row in the external coordinate system.
     * @return The row corresponding to the input argument in the private coordinate system.
     */
    public int externalToInternalRow(int externalRow) {
        if (externalRow < -mActiveTranscriptRows || externalRow > mScreenRows)
            throw new IllegalArgumentException("extRow=" + externalRow + ", mScreenRows=" + mScreenRows + ", mActiveTranscriptRows=" + mActiveTranscriptRows);
        final int internalRow = mScreenFirstRow + externalRow;
        return (internalRow < 0) ? (mTotalRows + internalRow) : (internalRow % mTotalRows);
    }

    /** Get an existing screen or active transcript row by logical coordinate, without allocating or copying. */
    public TerminalRow getRow(int externalRow) {
        // externalToInternalRow also accepts the one-past-screen boundary for ring operations.
        if (externalRow == mScreenRows) throw new IllegalArgumentException("End of screen is not a row: " + externalRow);
        return mLines[externalToInternalRow(externalRow)];
    }

    /**
     * Mark the row as line wrapped.
     *
     * @param row a row in the external coordinate system.
     * @param beforeWideChar Whether the wrap happened because a wide character did not fit in the last
     *                       column and was moved to the next row.
     */
    public void setLineWrap(int row, boolean beforeWideChar) {
        getRow(row).setLineWrap(beforeWideChar);
    }

    public boolean getLineWrap(int row) {
        return getRow(row).isLineWrapped();
    }

    public void clearLineWrap(int row) {
        getRow(row).clearLineWrap();
    }

    /** RIS resets whole rows, including OSC 133 state that survives ordinary ED. */
    void clearScreenAndMetadata(long style) {
        for (int row = 0; row < mScreenRows; row++) getRow(row).clear(style);
    }

    /** A fresh alternate screen has no history, row markers or text to reflow. */
    void resetAlternateScreen(int columns, int rows, long style) {
        if (columns != mColumns || rows != mScreenRows) {
            mColumns = columns;
            mTotalRows = mScreenRows = rows;
            mLines = newScreen(columns, rows, rows, style);
        } else {
            for (TerminalRow row : mLines) row.clear(style);
        }
        mScreenFirstRow = mActiveTranscriptRows = 0;
    }

    /**
     * Resize the visible screen and map the cursor to its new position. A height-only change
     * keeps the existing rows; a width change reflows the active transcript and screen.
     *
     * @param newColumns The number of columns the screen should have.
     * @param newRows    The number of rows the screen should have.
     * @param cursor     An int[2] containing the (column, row) cursor location.
     */
    public void resize(int newColumns, int newRows, int newTotalRows, int[] cursor, long currentStyle, boolean altScreen) {
        resize(newColumns, newRows, newTotalRows, cursor, currentStyle, altScreen, false, false, null, null);
    }

    /** A single-use reflow anchor. The viewport follows the row's first glyph; selections follow cells. */
    public static final class ResizeAnchor {
        final int oldRow, oldCol;
        final boolean inclusiveEnd;
        int row, col;
        boolean placed;
        private boolean clipped;
        private boolean omittedPadding;

        ResizeAnchor(int oldRow) {
            this(oldRow, -1, false);
        }

        public ResizeAnchor(int oldRow, int oldCol) {
            this(oldRow, oldCol, false);
        }

        public ResizeAnchor(int oldRow, int oldCol, boolean inclusiveEnd) {
            this.oldRow = oldRow;
            this.oldCol = oldCol;
            this.inclusiveEnd = inclusiveEnd;
        }

        public int getRow() { return row; }
        public int getColumn() { return col; }
        /** False for an omitted row or clipped blank suffix. Mapped rows can still scroll out of history. */
        public boolean hasCell() { return placed && !clipped; }
        /** True when this anchor targeted a wide-wrap padding cell that disappeared on reflow. */
        public boolean isOmittedPadding() { return omittedPadding; }

        boolean tracksRow(int sourceRow) {
            return !placed && (oldRow == sourceRow || (oldCol < 0 && oldRow < sourceRow));
        }

        void shift(int shift) {
            row = oldRow - shift;
            col = oldCol;
            placed = true;
        }

        /** Width zero denotes the unused suffix, which can be clipped but never creates another wrap. */
        void place(int sourceRow, int sourceCol, int width, int outputRow, int outputCol, int columns) {
            if (!tracksRow(sourceRow)) return;
            if (oldCol < 0) {
                if (sourceCol != 0) return;
                col = sourceRow == oldRow ? outputCol : 0;
            } else {
                if (oldCol < sourceCol || (width > 0 && oldCol >= sourceCol + width)) return;
                int mapped = outputCol + (oldCol - sourceCol);
                clipped = mapped >= columns;
                col = Math.min(mapped, columns - 1);
            }
            row = outputRow;
            placed = true;
        }

        /** Omitted wide-wrap padding disappears on reflow and must never expand onto the next glyph. */
        void placeOmittedPadding(int sourceRow, int sourceCol, int outputRow, int outputCol,
                                 int columns, int minOutputRow) {
            if (!tracksRow(sourceRow)) return;
            if (oldCol < 0) {
                if (sourceCol != 0) return;
                row = outputRow;
                col = sourceRow == oldRow ? outputCol : 0;
                placed = true;
                return;
            }
            if (oldCol < sourceCol) return;
            omittedPadding = true;
            if (inclusiveEnd) {
                if (outputCol > 0) {
                    row = outputRow;
                    col = outputCol - 1;
                    clipped = false;
                } else if (outputRow > minOutputRow) {
                    row = outputRow - 1;
                    col = columns - 1;
                    clipped = false;
                } else {
                    row = outputRow;
                    col = 0;
                    clipped = true;
                }
            } else {
                row = outputRow;
                col = Math.min(outputCol, columns - 1);
                clipped = true;
            }
            placed = true;
        }

        void scroll() {
            if (placed) row--;
        }
    }

    /** Keep the per-glyph loop free of anchor scans on unrelated history rows. */
    private static boolean hasAnchorOnRow(ResizeAnchor primary, ResizeAnchor[] extras, int sourceRow) {
        if (primary != null && primary.tracksRow(sourceRow)) return true;
        if (extras != null) {
            for (ResizeAnchor extra : extras) {
                if (extra != null && extra.tracksRow(sourceRow)) return true;
            }
        }
        return false;
    }

    private void placeAnchors(ResizeAnchor primary, ResizeAnchor[] extras, int sourceRow, int sourceCol,
                              int width, int outputRow, int outputCol) {
        if (primary != null) primary.place(sourceRow, sourceCol, width, outputRow, outputCol, mColumns);
        if (extras != null) {
            for (ResizeAnchor extra : extras) {
                if (extra != null) extra.place(sourceRow, sourceCol, width, outputRow, outputCol, mColumns);
            }
        }
    }

    private void placeOmittedPaddingAnchors(ResizeAnchor primary, ResizeAnchor[] extras, int sourceRow,
                                            int sourceCol, int outputRow, int outputCol) {
        int minOutputRow = -mActiveTranscriptRows;
        if (primary != null) primary.placeOmittedPadding(sourceRow, sourceCol, outputRow, outputCol, mColumns, minOutputRow);
        if (extras != null) {
            for (ResizeAnchor extra : extras) {
                if (extra != null) extra.placeOmittedPadding(sourceRow, sourceCol, outputRow, outputCol, mColumns, minOutputRow);
            }
        }
    }

    private static void scrollAnchors(ResizeAnchor primary, ResizeAnchor[] extras) {
        if (primary != null) primary.scroll();
        if (extras != null) {
            for (ResizeAnchor extra : extras) {
                if (extra != null) extra.scroll();
            }
        }
    }

    /** Map the cursor, returning whether the new position is a delayed wrap at the right margin. */
    boolean resize(int newColumns, int newRows, int newTotalRows, int[] cursor, long currentStyle,
                   boolean altScreen, boolean autoWrap, boolean cursorAfterCell, ResizeAnchor anchor,
                   ResizeAnchor[] extraAnchors) {
        newTotalRows = Math.max(newTotalRows, newRows);
        if (newColumns == mColumns) {
            int shift = resizeRows(newRows, newTotalRows, cursor, currentStyle, altScreen);
            if (anchor != null) anchor.shift(shift);
            if (extraAnchors != null) {
                for (ResizeAnchor extra : extraAnchors) {
                    if (extra != null) extra.shift(shift);
                }
            }
            return finishResize(cursor, anchor, cursorAfterCell);
        }

        boolean pendingWrap;
        mDeferBitmapGc = true;
        try {
            // Copy away old state and update new:
            TerminalRow[] oldLines = mLines;
            mLines = newScreen(newColumns, newTotalRows, newRows, currentStyle);

            final int oldColumns = mColumns;
            final int oldActiveTranscriptRows = mActiveTranscriptRows;
            final int oldScreenFirstRow = mScreenFirstRow;
            final int oldScreenRows = mScreenRows;
            final int oldTotalRows = mTotalRows;
            mTotalRows = newTotalRows;
            mScreenRows = newRows;
            mActiveTranscriptRows = mScreenFirstRow = 0;
            mColumns = newColumns;

            int newCursorRow = -1;
            int newCursorColumn = -1;
            int oldCursorRow = cursor[1];
            int oldCursorColumn = cursor[0];
            boolean newCursorPlaced = false;

            int currentOutputExternalRow = 0;
            int currentOutputExternalColumn = 0;

            // Loop over every character in the initial state.
            // Blank lines should be skipped only if at end of transcript (just as is done in the "fast" resize), so we
            // keep track how many blank lines we have skipped if we later on find a non-blank line.
            boolean pendingNewline = false;
            int skippedBlankLines = 0;
            for (int externalOldRow = -oldActiveTranscriptRows; externalOldRow < oldScreenRows; externalOldRow++) {
                // Do what externalToInternalRow() does but for the old state:
                int internalOldRow = oldScreenFirstRow + externalOldRow;
                internalOldRow = (internalOldRow < 0) ? (oldTotalRows + internalOldRow) : (internalOldRow % oldTotalRows);

                TerminalRow oldLine = oldLines[internalOldRow];
                boolean cursorAtThisRow = externalOldRow == oldCursorRow && oldCursorColumn >= 0 && oldCursorColumn < oldColumns;
                int textEnd = oldLine == null ? 0 : oldLine.reflowEndIndex();
                if (oldLine == null || (!cursorAtThisRow && textEnd == 0 && oldLine.mSemanticFlags == 0)) {
                    skippedBlankLines++;
                    continue;
                }

                // Only commit a hard break if more content follows. Each interior blank then
                // consumes one row; a trailing blank must never scroll out a line of text.
                while (pendingNewline || skippedBlankLines > 0) {
                    if (pendingNewline) {
                        if (currentOutputExternalRow == mScreenRows - 1) {
                            if (newCursorPlaced) newCursorRow--;
                            scrollAnchors(anchor, extraAnchors);
                            scrollDownOneLine(0, mScreenRows, currentStyle);
                        } else {
                            currentOutputExternalRow++;
                        }
                        currentOutputExternalColumn = 0;
                    }
                    if (skippedBlankLines == 0) break;
                    int blankSourceRow = externalOldRow - skippedBlankLines;
                    skippedBlankLines--;
                    placeAnchors(anchor, extraAnchors, blankSourceRow, 0, 0, currentOutputExternalRow, currentOutputExternalColumn);
                    int blankSlot = (oldScreenFirstRow + blankSourceRow + oldTotalRows) % oldTotalRows;
                    TerminalRow blankRow = oldLines[blankSlot];
                    if (blankRow != null) getRow(currentOutputExternalRow).copyBlankStyleFrom(blankRow, currentOutputExternalColumn);
                    pendingNewline = true;
                }

                int cursorGlyphColumn = oldCursorColumn;
                boolean cursorAfterGlyph = cursorAfterCell;
                // An ordinary cursor just past written text is already an insertion boundary.
                // Attach it to the glyph on its left, not to a blank that could wrap onto a new row.
                if (cursorAtThisRow && !cursorAfterCell && autoWrap && !oldLine.isLineWrapped()
                    && oldLine.isAtWrittenEnd(oldCursorColumn)) {
                    cursorGlyphColumn--;
                    cursorAfterGlyph = true;
                }
                // A cursor elsewhere may anchor some of the unwritten cells on an unwrapped row.
                if (cursorAtThisRow && !oldLine.isLineWrapped()) {
                    int index = oldLine.findStartOfColumn(cursorGlyphColumn);
                    textEnd = Math.max(textEnd, index + Character.charCount(Character.codePointAt(oldLine.mText, index)));
                } else if (cursorAtThisRow && textEnd < oldLine.getSpaceUsed() && oldCursorColumn == oldColumns - 1
                    && externalOldRow + 1 < oldScreenRows) {
                    // The cursor was on the omitted wide-wrap padding. Map the same logical
                    // boundary as the start of the continuation, after wrapping to the new width.
                    oldCursorRow++;
                    oldCursorColumn = 0;
                    cursorAtThisRow = false;
                }

                final TerminalRow.SemanticRowMarkers oldSemanticMarkers = oldLine.mSemanticMarkers;
                final boolean[] semanticMapped = (oldLine.mSemanticFlags != 0 && oldSemanticMarkers != null)
                    ? new boolean[5] : null;
                if (oldLine.mSemanticFlags != 0 && oldSemanticMarkers == null) {
                    getRow(currentOutputExternalRow).mSemanticFlags |= oldLine.mSemanticFlags;
                }

                final boolean hasAnchors = hasAnchorOnRow(anchor, extraAnchors, externalOldRow);
                int currentOldCol = 0;
                long styleAtCol = 0;
                int hyperlinkAtCol = 0;
                for (int i = 0; i < textEnd; i++) {
                    // Note that looping over java character, not cells.
                    char c = oldLine.mText[i];
                    int codePoint = (Character.isHighSurrogate(c)) ? Character.toCodePoint(c, oldLine.mText[++i]) : c;
                    int displayWidth = WcWidth.width(codePoint);
                    // Use the last style if this is a zero-width character:
                    if (displayWidth > 0) {
                        styleAtCol = oldLine.getStyle(currentOldCol);
                        hyperlinkAtCol = oldLine.getHyperlinkId(currentOldCol);
                    }

                    // Line wrap as necessary:
                    if (currentOutputExternalColumn + displayWidth > mColumns) {
                        setLineWrap(currentOutputExternalRow, currentOutputExternalColumn == mColumns - 1 && displayWidth == 2);
                        if (currentOutputExternalRow == mScreenRows - 1) {
                            if (newCursorPlaced) newCursorRow--;
                            scrollAnchors(anchor, extraAnchors);
                            scrollDownOneLine(0, mScreenRows, currentStyle);
                        } else {
                            currentOutputExternalRow++;
                        }
                        currentOutputExternalColumn = 0;
                    }

                    // A glyph (even the first one) may wrap before either of its cells is placed.
                    if (hasAnchors && displayWidth > 0) {
                        placeAnchors(anchor, extraAnchors, externalOldRow, currentOldCol, displayWidth,
                            currentOutputExternalRow, currentOutputExternalColumn);
                    }
                    if (displayWidth > 0 && semanticMapped != null) {
                        remapSemanticMarkersUpToCol(oldSemanticMarkers, semanticMapped, currentOldCol, false,
                            currentOutputExternalRow, currentOutputExternalColumn);
                    }

                    int offsetDueToCombiningChar = ((displayWidth <= 0 && currentOutputExternalColumn > 0) ? 1 : 0);
                    int outputColumn = currentOutputExternalColumn - offsetDueToCombiningChar;
                    getRow(currentOutputExternalRow).setChar(outputColumn, codePoint, styleAtCol,
                        hyperlinkAtCol, oldLine.isColumnWritten(currentOldCol - (displayWidth <= 0 ? 1 : 0)));

                    if (displayWidth > 0) {
                        if (cursorAtThisRow && cursorGlyphColumn >= currentOldCol && cursorGlyphColumn < currentOldCol + displayWidth) {
                            newCursorColumn = currentOutputExternalColumn
                                + (cursorAfterGlyph ? displayWidth : cursorGlyphColumn - currentOldCol);
                            newCursorRow = currentOutputExternalRow;
                            newCursorPlaced = true;
                        }
                        currentOldCol += displayWidth;
                        currentOutputExternalColumn += displayWidth;
                    }
                }
                if (cursorAtThisRow && !newCursorPlaced) {
                    // Padding with no surviving continuation at the very end of the buffer.
                    newCursorColumn = Math.min(currentOutputExternalColumn, mColumns - 1);
                    newCursorRow = currentOutputExternalRow;
                    newCursorPlaced = true;
                }
                if (semanticMapped != null) {
                    remapSemanticMarkersUpToCol(oldSemanticMarkers, semanticMapped, Integer.MAX_VALUE, true,
                        currentOutputExternalRow, currentOutputExternalColumn);
                }
                // The unused suffix is row background, not an extension of its logical text.
                if (hasAnchors) {
                    if (oldLine.isLineWrapped()) {
                        placeOmittedPaddingAnchors(anchor, extraAnchors, externalOldRow, currentOldCol,
                            currentOutputExternalRow, currentOutputExternalColumn);
                    } else {
                        placeAnchors(anchor, extraAnchors, externalOldRow, currentOldCol, 0,
                            currentOutputExternalRow, currentOutputExternalColumn);
                    }
                }
                pendingNewline = !oldLine.isLineWrapped();
                if (pendingNewline) {
                    getRow(currentOutputExternalRow).copyBlankStyleFrom(oldLine, currentOutputExternalColumn);
                }
            }

            // Trailing blank rows can still have a background from ED/EL. Preserve it where
            // there is room, without scrolling text into history or creating written spaces.
            int firstBlankRow = currentOutputExternalRow + (pendingNewline ? 1 : 0);
            for (int i = 0; i < skippedBlankLines && firstBlankRow + i < mScreenRows; i++) {
                int oldRow = oldScreenRows - skippedBlankLines + i;
                int outCol = i == 0 && !pendingNewline ? currentOutputExternalColumn : 0;
                placeAnchors(anchor, extraAnchors, oldRow, 0, 0, firstBlankRow + i, outCol);
                TerminalRow blank = oldLines[(oldScreenFirstRow + oldRow + oldTotalRows) % oldTotalRows];
                if (blank != null && (blank.mHasExplicitBlankStyle || blank.getStyle(0) != TextStyle.NORMAL))
                    getRow(firstBlankRow + i).copyBlankStyleFrom(blank, outCol);
            }
            if (extraAnchors != null) {
                for (ResizeAnchor extra : extraAnchors) {
                    if (extra != null && !extra.placed) extra.row = mScreenRows;
                }
            }

            pendingWrap = newCursorColumn == mColumns;
            cursor[0] = Math.min(newCursorColumn, mColumns - 1);
            cursor[1] = newCursorRow;
        } finally {
            mDeferBitmapGc = false;
        }
        if (getTerminalBitmapsCount() != 0) doTerminalBitmapsGC(0);
        return finishResize(cursor, anchor, pendingWrap);
    }

    private boolean finishResize(int[] cursor, ResizeAnchor anchor, boolean pendingWrap) {
        if (anchor != null && anchor.oldCol < 0) anchor.row = clampTopRow(anchor.row);

        // Handle cursor scrolling off screen:
        if (cursor[0] < 0 || cursor[1] < 0) {
            cursor[0] = cursor[1] = 0;
            pendingWrap = false;
        }
        return pendingWrap;
    }

    /** Return the actual ring shift, after accounting for disposable blank rows below the cursor. */
    private int resizeRows(int newRows, int newTotalRows, int[] cursor, long style, boolean altScreen) {
        int shift = Math.max(mScreenRows - newRows, -mActiveTranscriptRows);
        // Only discard a blank suffix below the cursor, never a blank above a non-blank footer.
        for (int r = mScreenRows - 1; shift > 0 && r > cursor[1]; r--) {
            TerminalRow row = getRow(r);
            if (row.isLineWrapped() || row.mSemanticFlags != 0 || row.reflowEndIndex() != 0) break;
            shift--;
        }

        int history = altScreen ? 0 : Math.min(mActiveTranscriptRows + shift, newTotalRows - newRows);
        boolean discardedRows = history < mActiveTranscriptRows + shift || newRows + shift < mScreenRows;
        if (newTotalRows != mTotalRows) {
            // A different ring modulus (e.g. alternate screen resize) requires moving the
            // surviving references while their OLD logical coordinates are still valid.
            TerminalRow[] resized = new TerminalRow[newTotalRows];
            for (int r = -history; r < newRows; r++) {
                int oldRow = r + shift;
                resized[r + history] = oldRow < mScreenRows ? getRow(oldRow) : new TerminalRow(mColumns, style);
            }
            mLines = resized;
            mScreenFirstRow = history;
        } else {
            for (int r = mScreenRows; r < newRows + shift; r++) {
                int slot = (mScreenFirstRow + r) % mTotalRows;
                if (mLines[slot] == null) mLines[slot] = new TerminalRow(mColumns, style);
                else mLines[slot].clear(style);
            }
            mScreenFirstRow = externalToInternalRow(shift);
        }
        mTotalRows = newTotalRows;
        mScreenRows = newRows;
        mActiveTranscriptRows = history;
        cursor[1] -= shift;
        if (discardedRows && getTerminalBitmapsCount() != 0) doTerminalBitmapsGC(0);
        return shift;
    }

    /**
     * Block copy lines and associated metadata from one location to another in the circular buffer, taking wraparound
     * into account.
     *
     * @param srcInternal The first line to be copied.
     * @param len         The number of lines to be copied.
     */
    private void blockCopyLinesDown(int srcInternal, int len) {
        if (len == 0) return;
        int totalRows = mTotalRows;

        int start = len - 1;
        // Save away line to be overwritten:
        TerminalRow lineToBeOverWritten = mLines[(srcInternal + start + 1) % totalRows];
        // Do the copy from bottom to top.
        for (int i = start; i >= 0; --i)
            mLines[(srcInternal + i + 1) % totalRows] = mLines[(srcInternal + i) % totalRows];
        // Put back overwritten line, now above the block:
        mLines[(srcInternal) % totalRows] = lineToBeOverWritten;
    }

    /**
     * Scroll the screen down one line. To scroll the whole screen of a 24 line screen, the arguments would be (0, 24).
     *
     * @param topMargin    First line that is scrolled.
     * @param bottomMargin One line after the last line that is scrolled.
     * @param style        the style for the newly exposed line.
     */
    public void scrollDownOneLine(int topMargin, int bottomMargin, long style) {
        if (topMargin > bottomMargin - 1 || topMargin < 0 || bottomMargin > mScreenRows)
            throw new IllegalArgumentException("topMargin=" + topMargin + ", bottomMargin=" + bottomMargin + ", mScreenRows=" + mScreenRows);

        // Copy the fixed topMargin lines one line down so that they remain on screen in same position:
        blockCopyLinesDown(mScreenFirstRow, topMargin);
        // Copy the fixed mScreenRows-bottomMargin lines one line down so that they remain on screen in same
        // position:
        blockCopyLinesDown(externalToInternalRow(bottomMargin), mScreenRows - bottomMargin);

        // Update the screen location in the ring buffer:
        mScreenFirstRow = (mScreenFirstRow + 1) % mTotalRows;
        // Note that the history has grown if not already full:
        if (mActiveTranscriptRows < mTotalRows - mScreenRows) mActiveTranscriptRows++;

        // Blank the newly revealed line above the bottom margin:
        int blankRow = externalToInternalRow(bottomMargin - 1);
        if (mLines[blankRow] == null) {
            mLines[blankRow] = new TerminalRow(mColumns, style);
        } else {
            // Remove bitmaps that are completely scrolled out.
            if (!mDeferBitmapGc && mLines[blankRow].mHasTerminalBitmap) {
                removeScrolledOutTerminalBitmaps(blankRow);
            }
            mLines[blankRow].clear(style);
        }
    }

    /** Move whole rows within [top, bottom), down for positive shifts and up for negative ones.
     * Swap from the far end so the displaced rows can be cleared and reused without aliasing. */
    void shiftFullLines(int top, int bottom, int shift, long style) {
        if (top >= bottom || shift == 0) return;
        int count = Math.min(Math.abs(shift), bottom - top);
        boolean down = shift > 0;
        for (int i = 0; i < bottom - top - count; i++) {
            int destRow = down ? bottom - 1 - i : top + i;
            int dest = externalToInternalRow(destRow);
            int source = externalToInternalRow(down ? destRow - count : destRow + count);
            TerminalRow displaced = mLines[dest];
            mLines[dest] = mLines[source];
            mLines[source] = displaced;
        }
        int firstBlank = down ? top : bottom - count;
        for (int i = 0; i < count; i++) {
            TerminalRow row = getRow(firstBlank + i);
            row.clear(style);
            row.mHasExplicitBlankStyle = true;
        }
        // Soft wraps link adjacent rows; clear any wrap whose continuation was displaced or evicted.
        if (top > -mActiveTranscriptRows) {
            getRow(top - 1).clearLineWrap();
        }
        int lastSurvivedRow = down ? bottom - 1 : bottom - count - 1;
        if (lastSurvivedRow >= top) {
            getRow(lastSurvivedRow).clearLineWrap();
        }
    }

    /**
     * Block copy characters from one position in the screen to another. The two positions can overlap. All characters
     * of the source and destination must be within the bounds of the screen, or else an InvalidParameterException will
     * be thrown.
     *
     * @param sx source X coordinate
     * @param sy source Y coordinate
     * @param w  width
     * @param h  height
     * @param dx destination X coordinate
     * @param dy destination Y coordinate
     */
    public void blockCopy(int sx, int sy, int w, int h, int dx, int dy) {
        if (w == 0) return;
        if (sx < 0 || sx + w > mColumns || sy < 0 || sy + h > mScreenRows || dx < 0 || dx + w > mColumns || dy < 0 || dy + h > mScreenRows)
            throw new IllegalArgumentException();
        boolean copyingUp = sy > dy;
        for (int y = 0; y < h; y++) {
            int y2 = copyingUp ? y : (h - (y + 1));
            getRow(dy + y2).copyInterval(getRow(sy + y2), sx, sx + w, dx);
        }
    }

    /**
     * Block set characters. All characters must be within the bounds of the screen, or else and
     * InvalidParemeterException will be thrown. Typically this is called with a "val" argument of 32 to clear a block
     * of characters.
     */
    public void blockSet(int sx, int sy, int w, int h, int val, long style) {
        if (sx < 0 || sx + w > mColumns || sy < 0 || sy + h > mScreenRows) {
            throw new IllegalArgumentException(
                "Illegal arguments! blockSet(" + sx + ", " + sy + ", " + w + ", " + h + ", " + val + ", " + mColumns + ", " + mScreenRows + ")");
        }
        for (int y = 0; y < h; y++) {
            if (val == ' ') {
                TerminalRow row = getRow(sy + y);
                row.erase(sx, sx + w, style, TerminalRow.EraseMode.ALL);
                if (w > 0 && sx + w == mColumns) row.clearLineWrap();
            } else {
                for (int x = 0; x < w; x++) setChar(sx + x, sy + y, val, style);
            }
        }
    }

    /** Legacy access by internal slot. Screen and transcript consumers should use {@link #getRow(int)}. */
    public TerminalRow allocateFullLineIfNecessary(int row) {
        return (mLines[row] == null) ? (mLines[row] = new TerminalRow(mColumns, 0)) : mLines[row];
    }

    public void setChar(int column, int row, int codePoint, long style) {
        setChar(column, row, codePoint, style, 0);
    }

    public void setChar(int column, int row, int codePoint, long style, int hyperlinkId) {
        if (row  < 0 || row >= mScreenRows || column < 0 || column >= mColumns)
            throw new IllegalArgumentException("TerminalBuffer.setChar(): row=" + row + ", column=" + column + ", mScreenRows=" + mScreenRows + ", mColumns=" + mColumns);
        getRow(row).setChar(column, codePoint, style, hyperlinkId);
    }

    public long getStyleAt(int externalRow, int column) {
        return getRow(externalRow).getStyle(column);
    }

    /** Support for http://vt100.net/docs/vt510-rm/DECCARA and http://vt100.net/docs/vt510-rm/DECCARA */
    public void setOrClearEffect(int bits, boolean setOrClear, boolean reverse, boolean rectangular, int leftMargin, int rightMargin, int top, int left,
                                 int bottom, int right) {
        for (int y = top; y < bottom; y++) {
            TerminalRow line = mLines[externalToInternalRow(y)];
            int startOfLine = (rectangular || y == top) ? left : leftMargin;
            int endOfLine = (rectangular || y + 1 == bottom) ? right : rightMargin;
            for (int x = startOfLine; x < endOfLine; x++) {
                long currentStyle = line.getStyle(x);
                if (TextStyle.isTerminalBitmap(currentStyle)) {
                    continue;
                }
                int foreColor = TextStyle.decodeForeColor(currentStyle);
                int backColor = TextStyle.decodeBackColor(currentStyle);
                int effect = TextStyle.decodeEffect(currentStyle);
                if (reverse) {
                    // Clear out the bits to reverse and add them back in reversed:
                    effect = (effect & ~bits) | (bits & ~effect);
                } else if (setOrClear) {
                    effect |= bits;
                } else {
                    effect &= ~bits;
                }
                line.mStyle[x] = TextStyle.encode(foreColor, backColor, effect);
            }
        }
    }

    public synchronized void clearTranscript() {
        if (mScreenFirstRow < mActiveTranscriptRows) {
            Arrays.fill(mLines, mTotalRows + mScreenFirstRow - mActiveTranscriptRows, mTotalRows, null);
            Arrays.fill(mLines, 0, mScreenFirstRow, null);
        } else {
            Arrays.fill(mLines, mScreenFirstRow - mActiveTranscriptRows, mScreenFirstRow, null);
        }
        mActiveTranscriptRows = 0;
        doTerminalBitmapsGC(0);
        gcHyperlinks();
    }

    /** Return the currently open {@code OSC 8} hyperlink ID for this buffer, or {@code 0} if closed. */
    public int getActiveHyperlinkId() {
        return mActiveHyperlinkId;
    }

    /** Update the currently open {@code OSC 8} hyperlink ID for this buffer (protected from GC). */
    public void setActiveHyperlinkId(int hyperlinkId) {
        mActiveHyperlinkId = hyperlinkId > 0 ? hyperlinkId : 0;
    }

    /** Clear all {@code OSC 8} hyperlink entries and active link state (e.g. on alt-screen entry/exit). */
    public void clearHyperlinks() {
        mActiveHyperlinkId = 0;
        if (mHyperlinkTable != null) {
            mHyperlinkTable.clear();
        }
    }

    /**
     * Register an {@code OSC 8} URI in this buffer's hyperlink table in {@code O(1)} time,
     * evicting the oldest entry if the table is full without scanning history rows.
     */
    public int registerHyperlink(String uri) {
        if (mHyperlinkTable == null) {
            mHyperlinkTable = new HyperlinkTable();
        }
        if (mHyperlinkTable.isIdSpaceExhausted()) {
            compactHyperlinkIds();
        }
        int id = mHyperlinkTable.register(uri, mActiveHyperlinkId);
        if (id == -1) {
            compactHyperlinkIds();
            id = mHyperlinkTable.register(uri, mActiveHyperlinkId);
        }
        return id > 0 ? id : 0;
    }

    private void compactHyperlinkIds() {
        if (mHyperlinkTable == null) return;
        gcHyperlinks();
        HashMap<Integer, Integer> remap = mHyperlinkTable.compactIds();
        for (int extRow = -mActiveTranscriptRows; extRow < mScreenRows; extRow++) {
            TerminalRow line = mLines[externalToInternalRow(extRow)];
            if (line == null || line.mHyperlinkIds == null) continue;
            int[] ids = line.mHyperlinkIds;
            boolean hasLive = false;
            for (int col = 0; col < ids.length; col++) {
                int oldId = ids[col];
                if (oldId > 0) {
                    Integer mapped = remap.get(oldId);
                    if (mapped != null) {
                        ids[col] = mapped;
                        hasLive = true;
                    } else {
                        ids[col] = 0;
                    }
                }
            }
            if (!hasLive) {
                line.mHyperlinkIds = null;
            }
        }
        if (mActiveHyperlinkId > 0) {
            Integer mapped = remap.get(mActiveHyperlinkId);
            mActiveHyperlinkId = mapped != null ? mapped : 0;
        }
    }

    /** Return the {@code OSC 8} hyperlink URI at {@code (column, externalRow)}, or {@code null}. */
    public String getHyperlinkAt(int column, int externalRow) {
        if (mHyperlinkTable == null || column < 0 || column >= mColumns || externalRow < -mActiveTranscriptRows || externalRow >= mScreenRows) {
            return null;
        }
        TerminalRow line = mLines[externalToInternalRow(externalRow)];
        if (line == null) return null;
        return mHyperlinkTable.getUri(line.getHyperlinkId(column));
    }

    /** Collect all {@code OSC 8} hyperlinks currently live in the transcript and visible screen. */
    public LinkedHashSet<CharSequence> collectHyperlinks() {
        LinkedHashSet<CharSequence> out = new LinkedHashSet<>();
        if (mHyperlinkTable == null || mHyperlinkTable.isEmpty()) return out;
        for (int extRow = -mActiveTranscriptRows; extRow < mScreenRows; extRow++) {
            TerminalRow line = mLines[externalToInternalRow(extRow)];
            mHyperlinkTable.collectRowHyperlinks(line, out);
        }
        return out;
    }

    /** Append {@code OSC 8} hyperlink URIs referenced on {@code externalRow} in left-to-right order. */
    public void collectRowHyperlinks(int externalRow, LinkedHashSet<CharSequence> out) {
        if (mHyperlinkTable == null || mHyperlinkTable.isEmpty()
            || externalRow < -mActiveTranscriptRows || externalRow >= mScreenRows) {
            return;
        }
        mHyperlinkTable.collectRowHyperlinks(mLines[externalToInternalRow(externalRow)], out);
    }

    /**
     * Reclaim hyperlink table entries no longer referenced by any active row or open {@code OSC 8}
     * link state. Called on explicit transcript clears (when only visible screen rows remain).
     */
    public void gcHyperlinks() {
        if (mHyperlinkTable == null || mHyperlinkTable.isEmpty()) return;
        HashSet<Integer> referenced = new HashSet<>();
        for (int extRow = -mActiveTranscriptRows; extRow < mScreenRows; extRow++) {
            TerminalRow line = mLines[externalToInternalRow(extRow)];
            if (line == null || line.mHyperlinkIds == null) continue;
            int[] ids = line.mHyperlinkIds;
            for (int col = 0; col < ids.length; col++) {
                int id = ids[col];
                if (id > 0) referenced.add(id);
            }
        }
        mHyperlinkTable.retainOnly(referenced, mActiveHyperlinkId);
    }

    /** Record an {@code OSC 133} semantic flag on {@code externalRow} at column {@code 0}. */
    public void addSemanticFlag(int externalRow, byte flag) {
        addSemanticFlag(externalRow, 0, flag);
    }

    /** Record an {@code OSC 133} semantic flag and its exact column anchor on {@code externalRow}. */
    public void addSemanticFlag(int externalRow, int column, byte flag) {
        if (externalRow < -mActiveTranscriptRows || externalRow >= mScreenRows) return;
        getRow(externalRow).recordSemanticMarker(flag, column);
    }

    private void remapSemanticMarkersUpToCol(TerminalRow.SemanticRowMarkers oldMarkers, boolean[] mapped,
                                             int oldColLimit, boolean flushAll, int outRow, int outCol) {
        if (outRow < -mActiveTranscriptRows || outRow >= mScreenRows) return;
        boolean hasSeparateInitialPrompt = oldMarkers.promptStartCol >= 0
            && oldMarkers.promptStartCol != oldMarkers.nextPromptAfterOutputCol;
        if (hasSeparateInitialPrompt && !mapped[0] && (flushAll || oldMarkers.promptStartCol <= oldColLimit)) {
            getRow(outRow).setRemappedSemanticMarker(0, outCol);
            mapped[0] = true;
        }
        if (oldMarkers.commandStartCol >= 0 && !mapped[1] && (flushAll || oldMarkers.commandStartCol <= oldColLimit)) {
            getRow(outRow).setRemappedSemanticMarker(1, outCol);
            mapped[1] = true;
        }
        if (oldMarkers.outputStartCol >= 0 && !mapped[2] && (flushAll || oldMarkers.outputStartCol <= oldColLimit)) {
            getRow(outRow).setRemappedSemanticMarker(2, outCol);
            mapped[2] = true;
        }
        if (oldMarkers.commandEndCol >= 0 && !mapped[3] && (flushAll || oldMarkers.commandEndCol <= oldColLimit)) {
            getRow(outRow).setRemappedSemanticMarker(3, outCol);
            mapped[3] = true;
        }
        if (oldMarkers.nextPromptAfterOutputCol >= 0 && !mapped[4] && (flushAll || oldMarkers.nextPromptAfterOutputCol <= oldColLimit)) {
            getRow(outRow).setRemappedSemanticMarker(4, outCol);
            mapped[4] = true;
        }
    }

    private static boolean isBlankFromColumn(TerminalRow line, int startColumn) {
        if (line == null) return true;
        if (startColumn <= 0) return line.isBlank();
        int spaceUsed = line.getSpaceUsed();
        int startIndex = line.findStartOfColumn(startColumn);
        for (int i = startIndex; i < spaceUsed; i++) {
            if (line.mText[i] != ' ') return false;
        }
        return true;
    }

    public byte getSemanticFlags(int externalRow) {
        if (externalRow < -mActiveTranscriptRows || externalRow >= mScreenRows) return 0;
        TerminalRow line = mLines[externalToInternalRow(externalRow)];
        return line != null ? line.mSemanticFlags : 0;
    }

    /**
     * Find the nearest row marked with {@link TerminalRow#SEMANTIC_PROMPT_START} ({@code OSC 133;A})
     * strictly above ({@code upward == true}) or below ({@code upward == false}) {@code fromExternalRow}.
     *
     * @return the external row index, or {@code null} if none exists in that direction.
     */
    public Integer findPromptRow(int fromExternalRow, boolean upward) {
        if (upward) {
            int start = Math.min(mScreenRows - 1, fromExternalRow - 1);
            for (int r = start; r >= -mActiveTranscriptRows; r--) {
                if ((getSemanticFlags(r) & TerminalRow.SEMANTIC_PROMPT_START) != 0) {
                    return r;
                }
            }
        } else {
            int start = Math.max(-mActiveTranscriptRows, fromExternalRow + 1);
            for (int r = start; r < mScreenRows; r++) {
                if ((getSemanticFlags(r) & TerminalRow.SEMANTIC_PROMPT_START) != 0) {
                    return r;
                }
            }
        }
        return null;
    }

    /** Whether at least one {@code OSC 133;C} command-output boundary exists in the buffer. */
    public boolean hasSemanticCommandOutput() {
        for (int r = mScreenRows - 1; r >= -mActiveTranscriptRows; r--) {
            if ((getSemanticFlags(r) & TerminalRow.SEMANTIC_OUTPUT_START) != 0) {
                return true;
            }
        }
        return false;
    }

    /**
     * Extract the text output of the most recent command delimited by {@code OSC 133;C} (output start)
     * and {@code OSC 133;D} / {@code OSC 133;A} (command finished / next prompt), using exact column
     * boundaries so outputs without a trailing newline are preserved and subsequent prompts excluded.
     *
     * @return the command output string (possibly empty {@code ""} for zero-output commands), or
     *         {@code null} if no {@code OSC 133;C} marker is present.
     */
    public String getLastCommandOutput() {
        int cRow = Integer.MIN_VALUE;
        for (int r = mScreenRows - 1; r >= -mActiveTranscriptRows; r--) {
            if ((getSemanticFlags(r) & TerminalRow.SEMANTIC_OUTPUT_START) != 0) {
                cRow = r;
                break;
            }
        }
        if (cRow == Integer.MIN_VALUE) return null;

        TerminalRow cRowObj = mLines[externalToInternalRow(cRow)];
        TerminalRow.SemanticRowMarkers cMarkers = cRowObj != null ? cRowObj.mSemanticMarkers : null;
        int startRow = cRow;
        int startCol = (cMarkers != null && cMarkers.outputStartCol >= 0) ? cMarkers.outputStartCol : 0;

        int endRow = Integer.MIN_VALUE;
        int endCol = mColumns;

        // First check for an OSC 133;D or post-C OSC 133;A on the same row as OSC 133;C.
        if (cMarkers != null) {
            int sameRowEnd = -1;
            if (cMarkers.commandEndCol >= 0) {
                sameRowEnd = cMarkers.commandEndCol;
            }
            if (cMarkers.nextPromptAfterOutputCol >= 0) {
                sameRowEnd = (sameRowEnd < 0)
                    ? cMarkers.nextPromptAfterOutputCol
                    : Math.min(sameRowEnd, cMarkers.nextPromptAfterOutputCol);
            }
            if (sameRowEnd >= 0) {
                endRow = cRow;
                endCol = sameRowEnd;
            }
        }

        // Otherwise scan subsequent rows for the first OSC 133;D or OSC 133;A boundary.
        if (endRow == Integer.MIN_VALUE) {
            for (int r = cRow + 1; r < mScreenRows; r++) {
                byte flags = getSemanticFlags(r);
                if ((flags & (TerminalRow.SEMANTIC_COMMAND_FINISHED | TerminalRow.SEMANTIC_PROMPT_START)) == 0) {
                    continue;
                }
                TerminalRow rowObj = mLines[externalToInternalRow(r)];
                TerminalRow.SemanticRowMarkers markers = rowObj != null ? rowObj.mSemanticMarkers : null;
                int dCol = -1;
                if ((flags & TerminalRow.SEMANTIC_COMMAND_FINISHED) != 0) {
                    dCol = (markers != null && markers.commandEndCol >= 0) ? markers.commandEndCol : 0;
                }
                int aCol = -1;
                if ((flags & TerminalRow.SEMANTIC_PROMPT_START) != 0) {
                    aCol = (markers != null && markers.promptStartCol >= 0) ? markers.promptStartCol : 0;
                }
                int boundaryCol;
                if (dCol >= 0 && aCol >= 0) {
                    boundaryCol = Math.min(dCol, aCol);
                } else {
                    boundaryCol = (dCol >= 0) ? dCol : aCol;
                }
                endRow = r;
                endCol = boundaryCol;
                break;
            }
        }

        // Running command with no D/A yet: extend to the last non-blank row at or after cRow.
        if (endRow == Integer.MIN_VALUE) {
            for (int r = mScreenRows - 1; r >= cRow; r--) {
                TerminalRow rowObj = mLines[externalToInternalRow(r)];
                boolean hasText = (r == cRow)
                    ? (startCol < mColumns && !isBlankFromColumn(rowObj, startCol))
                    : (rowObj != null && !rowObj.isBlank());
                if (hasText) {
                    endRow = r;
                    endCol = mColumns;
                    break;
                }
            }
            if (endRow == Integer.MIN_VALUE) return "";
        }

        // A boundary at column 0 of endRow means output ended with a newline on the previous row.
        if (endCol == 0) {
            endRow--;
            endCol = mColumns;
        }

        if (endRow < startRow || (endRow == startRow && endCol <= startCol)) {
            return "";
        }

        // If OSC 133;C was emitted inline at the end of a prompt/command line before a newline,
        // skip the trailing blank tail on startRow so the output does not begin with a stray
        // newline. Keep a blank startRow intact when OSC 133;C started at column 0 of a dedicated
        // output row, since that blank row is a real leading blank line of command output.
        boolean inlineOnCommandRow = startCol > 0
            || (cRowObj != null
                && (cRowObj.mSemanticFlags & (TerminalRow.SEMANTIC_PROMPT_START | TerminalRow.SEMANTIC_COMMAND_START)) != 0);
        if (startRow < endRow && (startCol >= mColumns
            || (inlineOnCommandRow && !getLineWrap(startRow) && isBlankFromColumn(cRowObj, startCol)))) {
            startRow++;
            startCol = 0;
            if (endRow < startRow || (endRow == startRow && endCol <= startCol)) {
                return "";
            }
        }

        return getSelectedText(startCol, startRow, endCol - 1, endRow, true, false);
    }



    public synchronized TerminalBitmap getTerminalBitmap(long style) {
        int bitmapNum = TextStyle.getTerminalBitmapNum(style);
        return bitmapNum >= TERMINAL_BITMAP__NUM_START ? mTerminalBitmaps.get(bitmapNum) : null;
    }

    synchronized int getTerminalBitmapsCount() {
        return mTerminalBitmaps.size();
    }

    synchronized long getTerminalBitmapsBytes() {
        return mTerminalBitmapsBytes;
    }

    /** Maximum pixel bytes allowed for any single bitmap in this buffer. */
    synchronized long getMaxSingleBitmapBytes() {
        return Math.min(TerminalBitmap.MAX_SINGLE_BITMAP_BYTES, mMaxTerminalBitmapsBytes);
    }

    /** Package-private hook for unit tests to exercise hard-budget eviction deterministically. */
    synchronized void setTerminalBitmapBudgetForTest(long maxBytes, int maxCount) {
        mMaxTerminalBitmapsBytes = Math.max(1L, maxBytes);
        mMaxTerminalBitmapsCount = Math.max(1, maxCount);
    }

    public synchronized void clearTerminalBitmaps() {
        mTerminalBitmaps.clear();
        mTerminalBitmapsBytes = 0;
    }

    public synchronized void sixelStart(int width, int height) {
        mTerminalSixel = TerminalSixel.build(getClient(), width, height);
    }

    synchronized TerminalSixel getActiveSixel() {
        return mTerminalSixel;
    }

    public synchronized TerminalBitmap sixelEnd(int x, int y, int cellW, int cellH, boolean scrollEnabled,
                                                TerminalBitmap.ScrollHandler scrollHandler, int bottomMargin, int rightMargin) {
        if (mTerminalSixel == null) return null;

        if (mTerminalBitmapsBytes >= mMaxTerminalBitmapsBytes || mTerminalBitmaps.size() >= mMaxTerminalBitmapsCount) {
            doTerminalBitmapsGC(0);
        }

        int bitmapNum = getFreeTerminalBitmapNum();
        if (bitmapNum < TERMINAL_BITMAP__NUM_START) {
            Logger.logError(mClient, LOG_TAG, "Cannot create more than " + TERMINAL_BITMAP__NUM_END + " bitmaps");
            mTerminalSixel = null;
            return null;
        }

        TerminalBitmap terminalBitmap = TerminalBitmap.build(this, bitmapNum, mTerminalSixel,
            x, y, cellW, cellH, scrollEnabled, scrollHandler, bottomMargin, rightMargin);
        mTerminalSixel = null;
        if (terminalBitmap == null || (TerminalBitmap.BITMAP_RUNTIME_AVAILABLE && terminalBitmap.getBitmap() == null)) {
            return null;
        }
        registerTerminalBitmap(bitmapNum, terminalBitmap);
        return terminalBitmap;
    }

    /** Clears the {@link #mTerminalSixel} by setting it to `null`. */
    public synchronized void sixelClear() {
        mTerminalSixel = null;
    }

    /**
     * Clears the {@link #mTerminalSixel} by setting it to `null` and logs error.
     * Call this on error if further sixel commands/data should be parsed to prevent them from
     * printing on terminal, but sixel rendering should be ignored.
     */
    public synchronized void sixelIgnore() {
        Logger.logError(mClient, LOG_TAG, "Ignoring sixel rendering");
        mTerminalSixel = null;
    }

    public synchronized boolean sixelReadData(int codePoint, int repeat) {
        //  If an error occurred during processing (like OOM), then remaining sixel command is
        //  completely read, but is ignored.
        if (mTerminalSixel != null) {
            if (!mTerminalSixel.readData(codePoint, repeat)) {
                sixelIgnore();
                return false;
            }
        }
        return true;
    }

    public synchronized boolean sixelResize(int sixelWidth, int sixelHeight) {
        //  If an error occurred during processing (like OOM), then remaining sixel command is
        //  completely read, but is ignored.
        if (mTerminalSixel == null) {
            return false;
        }
        if (!mTerminalSixel.resize(sixelWidth, sixelHeight)) {
            sixelIgnore();
            return false;
        }
        return true;
    }

    public synchronized void sixelSetColor(int color) {
        if (mTerminalSixel != null)
            mTerminalSixel.setColor(color);
    }

    public synchronized void sixelSetRGBColor(int color, int r, int g, int b) {
        if (mTerminalSixel != null)
            mTerminalSixel.setRGBColor(color, r, g, b);
    }

    private synchronized int getFreeTerminalBitmapNum() {
        int num = findFreeTerminalBitmapNumOnce();
        if (num >= TERMINAL_BITMAP__NUM_START) {
            return num;
        }
        doTerminalBitmapsGC(0);
        return findFreeTerminalBitmapNumOnce();
    }

    private int findFreeTerminalBitmapNumOnce() {
        int span = TERMINAL_BITMAP__NUM_END - TERMINAL_BITMAP__NUM_START;
        if (mTerminalBitmaps.size() >= span) {
            return -1;
        }
        for (int i = 0; i < span; i++) {
            int candidate = mNextBitmapNum;
            mNextBitmapNum++;
            if (mNextBitmapNum >= TERMINAL_BITMAP__NUM_END) {
                mNextBitmapNum = TERMINAL_BITMAP__NUM_START;
            }
            if (!mTerminalBitmaps.containsKey(candidate)) {
                return candidate;
            }
        }
        return -1;
    }

    private void registerTerminalBitmap(int bitmapNum, TerminalBitmap terminalBitmap) {
        mTerminalBitmaps.put(bitmapNum, terminalBitmap);
        mTerminalBitmapsBytes += terminalBitmap.getByteCount();
        boolean overBudget = mTerminalBitmapsBytes > mMaxTerminalBitmapsBytes
            || mTerminalBitmaps.size() > mMaxTerminalBitmapsCount;
        if (terminalBitmap.overwroteBitmap() || overBudget) {
            doTerminalBitmapsGC(0);
            if (mTerminalBitmapsBytes > mMaxTerminalBitmapsBytes
                || mTerminalBitmaps.size() > mMaxTerminalBitmapsCount) {
                evictOldestTerminalBitmaps(bitmapNum);
            }
        } else {
            doTerminalBitmapsGC(30000);
        }
    }

    /**
     * Enforce the hard per-buffer live bitmap budget by FIFO-evicting the oldest retained bitmaps
     * (never the just-registered {@code protectedBitmapNum}) and clearing their cell references.
     */
    private void evictOldestTerminalBitmaps(int protectedBitmapNum) {
        Set<Integer> evictedNums = null;
        Iterator<Map.Entry<Integer, TerminalBitmap>> it = mTerminalBitmaps.entrySet().iterator();
        while (it.hasNext() && (mTerminalBitmapsBytes > mMaxTerminalBitmapsBytes
            || mTerminalBitmaps.size() > mMaxTerminalBitmapsCount)) {
            Map.Entry<Integer, TerminalBitmap> entry = it.next();
            int candidateNum = entry.getKey();
            if (candidateNum == protectedBitmapNum) continue;
            TerminalBitmap evicted = entry.getValue();
            it.remove();
            if (evicted != null) {
                mTerminalBitmapsBytes = Math.max(0L, mTerminalBitmapsBytes - evicted.getByteCount());
            }
            if (evictedNums == null) evictedNums = new HashSet<>(4);
            evictedNums.add(candidateNum);
        }
        if (mTerminalBitmaps.isEmpty()) {
            mTerminalBitmapsBytes = 0L;
        }
        if (evictedNums == null) return;

        for (int line = 0; line < mLines.length; line++) {
            TerminalRow row = mLines[line];
            if (row == null || !row.mHasTerminalBitmap) continue;
            boolean rowStillHasBitmap = false;
            for (int col = 0; col < mColumns; col++) {
                long style = row.getStyle(col);
                int bitmapNum = TextStyle.getTerminalBitmapNum(style);
                if (bitmapNum >= TERMINAL_BITMAP__NUM_START) {
                    if (evictedNums.contains(bitmapNum)) {
                        row.setChar(col, ' ', TextStyle.NORMAL);
                    } else {
                        rowStillHasBitmap = true;
                    }
                }
            }
            if (!rowStillHasBitmap) {
                row.mHasTerminalBitmap = false;
            }
        }
    }

    public synchronized TerminalBitmap addTerminalBitmapForImage(byte[] image, int x, int y, int cellW, int cellH,
                                                                 int width, int height, boolean shouldPreserveAspectRatio,
                                                                 TerminalBitmap.ScrollHandler scrollHandler,
                                                                 int bottomMargin, int rightMargin) {
        if (mTerminalBitmapsBytes >= mMaxTerminalBitmapsBytes || mTerminalBitmaps.size() >= mMaxTerminalBitmapsCount) {
            doTerminalBitmapsGC(0);
        }

        int bitmapNum = getFreeTerminalBitmapNum();
        if (bitmapNum < TERMINAL_BITMAP__NUM_START) {
            Logger.logError(mClient, LOG_TAG, "Cannot create more than " + TERMINAL_BITMAP__NUM_END + " bitmaps");
            return null;
        }

        TerminalBitmap terminalBitmap = TerminalBitmap.build(this, bitmapNum, image, x, y,
            cellW, cellH, width, height, shouldPreserveAspectRatio,
            scrollHandler, bottomMargin, rightMargin);
        if (terminalBitmap == null || (TerminalBitmap.BITMAP_RUNTIME_AVAILABLE && terminalBitmap.getBitmap() == null)) {
            return null;
        }
        registerTerminalBitmap(bitmapNum, terminalBitmap);
        return terminalBitmap;
    }

    /** Remove bitmaps on {@code row} that are no longer referenced by any other live row in this buffer. */
    public synchronized void removeScrolledOutTerminalBitmaps(int row) {
        if (row < 0 || row >= mLines.length || mLines[row] == null || !mLines[row].mHasTerminalBitmap) {
            return;
        }
        Set<Integer> bitmapsToRemove = null;

        for (int column = 0; column < mColumns; column++) {
            long columnStyle = mLines[row].getStyle(column);
            int bitmapNum = TextStyle.getTerminalBitmapNum(columnStyle);
            if (bitmapNum >= TERMINAL_BITMAP__NUM_START) {
                if (bitmapsToRemove == null) bitmapsToRemove = new HashSet<>(4);
                bitmapsToRemove.add(bitmapNum);
            }
        }

        if (bitmapsToRemove == null) {
            mLines[row].mHasTerminalBitmap = false;
            return;
        }

        // Fast path: check the adjacent circular row first, which resolves contiguous multi-row bitmaps in O(mColumns).
        int nextRow = (row + 1) % mTotalRows;
        if (nextRow != row) {
            TerminalRow nextLine = mLines[nextRow];
            if (nextLine != null && nextLine.mHasTerminalBitmap) {
                for (int column = 0; column < mColumns; column++) {
                    int bitmapNum = TextStyle.getTerminalBitmapNum(nextLine.getStyle(column));
                    if (bitmapNum >= TERMINAL_BITMAP__NUM_START) {
                        bitmapsToRemove.remove(bitmapNum);
                    }
                }
                if (bitmapsToRemove.isEmpty()) return;
            }
        }

        // Exact fallback for split bitmaps or non-contiguous scroll regions: check any remaining bitmap-bearing rows.
        for (int line = 0; line < mLines.length && !bitmapsToRemove.isEmpty(); line++) {
            if (line == row || line == nextRow) continue;
            TerminalRow candidateRow = mLines[line];
            if (candidateRow != null && candidateRow.mHasTerminalBitmap) {
                for (int column = 0; column < mColumns; column++) {
                    int bitmapNum = TextStyle.getTerminalBitmapNum(candidateRow.getStyle(column));
                    if (bitmapNum >= TERMINAL_BITMAP__NUM_START) {
                        bitmapsToRemove.remove(bitmapNum);
                    }
                }
            }
        }

        for (Integer bitmapNum : bitmapsToRemove) {
            TerminalBitmap removed = mTerminalBitmaps.remove(bitmapNum);
            if (removed != null) {
                mTerminalBitmapsBytes = Math.max(0L, mTerminalBitmapsBytes - removed.getByteCount());
            }
        }
        if (mTerminalBitmaps.isEmpty()) {
            mTerminalBitmapsBytes = 0L;
        }
    }

    /** Lock-free fast check before acquiring synchronization on per-byte terminal input paths. */
    public void maybeGCBitmaps(int timeDelta) {
        if (mTerminalBitmapsBytes <= 0L) {
            return;
        }
        if (timeDelta > 0 && monotonicMillis() - mTerminalBitmapsLastGC < timeDelta) {
            return;
        }
        doTerminalBitmapsGC(timeDelta);
    }

    public synchronized void doTerminalBitmapsGC(int timeDelta) {
        long now = monotonicMillis();
        if (mTerminalBitmaps.isEmpty()) {
            mTerminalBitmapsBytes = 0L;
            mTerminalBitmapsLastGC = now;
            return;
        }
        if (timeDelta > 0 && now - mTerminalBitmapsLastGC < timeDelta) {
            return;
        }

        Set<Integer> bitmapsToKeep = new HashSet<>();

        for (int line = 0; line < mLines.length; line++) {
            TerminalRow row = mLines[line];
            if (row != null && row.mHasTerminalBitmap) {
                boolean rowStillHasBitmap = false;
                for (int column = 0; column < mColumns; column++) {
                    long style = row.getStyle(column);
                    int bitmapNum = TextStyle.getTerminalBitmapNum(style);
                    if (bitmapNum >= TERMINAL_BITMAP__NUM_START) {
                        bitmapsToKeep.add(bitmapNum);
                        rowStillHasBitmap = true;
                    }
                }
                if (!rowStillHasBitmap) {
                    row.mHasTerminalBitmap = false;
                }
            }
        }

        long retainedBytes = 0L;
        Iterator<Map.Entry<Integer, TerminalBitmap>> it = mTerminalBitmaps.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Integer, TerminalBitmap> entry = it.next();
            TerminalBitmap bitmap = entry.getValue();
            if (bitmap == null || !bitmapsToKeep.contains(entry.getKey())) {
                it.remove();
            } else {
                retainedBytes += bitmap.getByteCount();
            }
        }

        mTerminalBitmapsBytes = retainedBytes;
        mTerminalBitmapsLastGC = monotonicMillis();
    }

}
