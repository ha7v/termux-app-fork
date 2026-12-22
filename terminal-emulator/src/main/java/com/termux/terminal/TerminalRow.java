package com.termux.terminal;

import java.util.Arrays;

/**
 * A row in a terminal, composed of a fixed number of cells.
 * <p>
 * The text in the row is stored in a char[] array, {@link #mText}, for quick access during rendering.
 */
public final class TerminalRow {

    private static final float SPARE_CAPACITY_FACTOR = 1.5f;

    /**
     * Max combining characters that can exist in a column, that are separate from the base character
     * itself. Any additional combining characters will be ignored and not added to the column.
     *
     * There does not seem to be limit in unicode standard for max number of combination characters
     * that can be combined but such characters are primarily under 10.
     *
     * "Section 3.6 Combination" of unicode standard contains combining characters info.
     * - https://www.unicode.org/versions/Unicode15.0.0/ch03.pdf
     * - https://en.wikipedia.org/wiki/Combining_character#Unicode_ranges
     * - https://stackoverflow.com/questions/71237212/what-is-the-maximum-number-of-unicode-combined-characters-that-may-be-needed-to
     *
     * UAX15-D3 Stream-Safe Text Format limits to max 30 combining characters.
     * > The value of 30 is chosen to be significantly beyond what is required for any linguistic or technical usage.
     * > While it would have been feasible to chose a smaller number, this value provides a very wide margin,
     * > yet is well within the buffer size limits of practical implementations.
     * - https://unicode.org/reports/tr15/#Stream_Safe_Text_Format
     * - https://stackoverflow.com/a/11983435/14686958
     *
     * We choose the value 15 because it should be enough for terminal based applications and keep
     * the memory usage low for a terminal row, won't affect performance or cause terminal to
     * lag or hang, and will keep malicious applications from causing harm. The value can be
     * increased if ever needed for legitimate applications.
     */
    private static final int MAX_COMBINING_CHARACTERS_PER_COLUMN = 15;

    /** The number of columns in this terminal row. */
    private final int mColumns;
    /** The text filling this terminal row. */
    public char[] mText;
    /** The number of java chars used in {@link #mText}. */
    private int mSpaceUsed;
    /** Exclusive end of the written prefix (interior gaps are part of the prefix). */
    private int mWrittenColumns;
    /** Style of unused cells, kept separately from explicit cell attributes during reflow. */
    private long mBlankStyle;
    /** An explicit erase to the margin can select NORMAL even when the active SGR later changes. */
    boolean mHasExplicitBlankStyle;
    private enum Wrap { NONE, SOFT, WIDE_PADDING }
    /** WIDE_PADDING ends in one unwritten space: the next wide glyph did not fit. */
    private Wrap mWrap;
    /** The style bits of each cell in the row. See {@link TextStyle}. */
    final long[] mStyle;
    /** If this row might contain chars with width != 1, used for deactivating fast path */
    boolean mHasNonOneWidthOrSurrogateChars;
    /** If this row has a {@link TerminalBitmap}. Used for performance only. */
    public boolean mHasTerminalBitmap;
    /** Lazy per-column {@code OSC 8} hyperlink IDs ({@code null} when row has no hyperlinks). */
    int[] mHyperlinkIds;
    /** {@code OSC 133} FinalTerm semantic shell integration flags for this row. */
    byte mSemanticFlags;
    /** Lazily allocated per-row column anchors for {@code OSC 133} markers ({@code null} on unmarked rows). */
    SemanticRowMarkers mSemanticMarkers;

    static final class SemanticRowMarkers {
        int promptStartCol = -1;
        int commandStartCol = -1;
        int outputStartCol = -1;
        int commandEndCol = -1;
        int nextPromptAfterOutputCol = -1;
    }

    public static final byte SEMANTIC_PROMPT_START = 1;
    public static final byte SEMANTIC_COMMAND_START = 1 << 1;
    public static final byte SEMANTIC_OUTPUT_START = 1 << 2;
    public static final byte SEMANTIC_COMMAND_FINISHED = 1 << 3;

    void recordSemanticMarker(byte flag, int column) {
        int clampedCol = Math.max(0, Math.min(mColumns, column));
        mSemanticFlags |= flag;
        if (mSemanticMarkers == null) {
            mSemanticMarkers = new SemanticRowMarkers();
        }
        SemanticRowMarkers m = mSemanticMarkers;
        switch (flag) {
            case SEMANTIC_PROMPT_START:
                if (m.promptStartCol < 0) {
                    m.promptStartCol = clampedCol;
                }
                if (m.outputStartCol >= 0 && m.nextPromptAfterOutputCol < 0) {
                    m.nextPromptAfterOutputCol = clampedCol;
                }
                break;
            case SEMANTIC_COMMAND_START:
                m.commandStartCol = clampedCol;
                break;
            case SEMANTIC_OUTPUT_START:
                m.outputStartCol = clampedCol;
                // A fresh OSC 133;C starts a newer command on this row, superseding any earlier D/A.
                m.commandEndCol = -1;
                m.nextPromptAfterOutputCol = -1;
                break;
            case SEMANTIC_COMMAND_FINISHED:
                if (m.commandEndCol < 0) {
                    m.commandEndCol = clampedCol;
                }
                break;
            default:
                break;
        }
    }

    /**
     * Write a remapped {@code OSC 133} marker slot during {@link TerminalBuffer#resize} reflow
     * without letting a later column replay of {@code C} wipe {@code D}/{@code nextA} markers that
     * carriage return ({@code \r}) placed to the left of {@code C} on the original row.
     */
    void setRemappedSemanticMarker(int slot, int column) {
        int clampedCol = Math.max(0, Math.min(mColumns, column));
        if (mSemanticMarkers == null) {
            mSemanticMarkers = new SemanticRowMarkers();
        }
        SemanticRowMarkers m = mSemanticMarkers;
        switch (slot) {
            case 0: // Initial prompt start (OSC 133;A)
                mSemanticFlags |= SEMANTIC_PROMPT_START;
                if (m.promptStartCol < 0) m.promptStartCol = clampedCol;
                break;
            case 1: // Command start (OSC 133;B)
                mSemanticFlags |= SEMANTIC_COMMAND_START;
                m.commandStartCol = clampedCol;
                break;
            case 2: // Output start (OSC 133;C)
                mSemanticFlags |= SEMANTIC_OUTPUT_START;
                m.outputStartCol = clampedCol;
                break;
            case 3: // Command finished (OSC 133;D)
                mSemanticFlags |= SEMANTIC_COMMAND_FINISHED;
                if (m.commandEndCol < 0) m.commandEndCol = clampedCol;
                break;
            case 4: // Post-output prompt start (OSC 133;A after C)
                mSemanticFlags |= SEMANTIC_PROMPT_START;
                if (m.promptStartCol < 0) m.promptStartCol = clampedCol;
                if (m.nextPromptAfterOutputCol < 0) m.nextPromptAfterOutputCol = clampedCol;
                break;
            default:
                break;
        }
    }

    /**
     * Cached cell-boundary cursor {@code (mCachedColumn -> mCachedCharIndex)} for {@code O(1)}
     * sequential column lookups on rows containing wide, surrogate, or combining characters.
     * Invariant: {@code mCachedColumn} is always the start column of a character (never the second
     * column of a wide character) and {@code mCachedCharIndex} is its start index in {@link #mText}.
     */
    private int mCachedColumn;
    private int mCachedCharIndex;

    /** Construct a blank row (containing only whitespace, ' ') with a specified style. */
    public TerminalRow(int columns, long style) {
        mColumns = columns;
        mText = new char[(int) (SPARE_CAPACITY_FACTOR * columns)];
        mStyle = new long[columns];
        clear(style);
    }

    /** NOTE: The sourceX2 is exclusive. */
    public void copyInterval(TerminalRow line, int sourceX1, int sourceX2, int destinationX) {
        final int length = sourceX2 - sourceX1;
        if (length <= 0) return;
        // A clipped wide glyph still replaces its destination cell, but not with written text.
        final int clippedSourceX2 = line.glyphStartAt(sourceX2);
        int destinationEnd = destinationX + length;
        int written = Math.min(clippedSourceX2, line.mWrittenColumns) - sourceX1;
        replaceWrittenColumns(glyphStartAt(destinationX), glyphEndBefore(destinationEnd),
            written > 0 ? destinationX + written : 0);
        if (sourceX1 == 0 && sourceX2 == line.mColumns && destinationX == 0 && destinationEnd == mColumns) {
            mBlankStyle = line.mBlankStyle;
            mHasExplicitBlankStyle = line.mHasExplicitBlankStyle;
        }
        if (this == line && !mHasNonOneWidthOrSurrogateChars && !mHasTerminalBitmap) {
            // Each cell is exactly one UTF-16 unit. arraycopy preserves overlapping source cells.
            System.arraycopy(mText, sourceX1, mText, destinationX, length);
            System.arraycopy(mStyle, sourceX1, mStyle, destinationX, length);
            if (mHyperlinkIds != null) {
                System.arraycopy(mHyperlinkIds, sourceX1, mHyperlinkIds, destinationX, length);
            }
            return;
        }
        mHasNonOneWidthOrSurrogateChars |= line.mHasNonOneWidthOrSurrogateChars;
        boolean startsInsideWideGlyph = line.glyphStartAt(sourceX1) != sourceX1;
        final int x1 = line.findStartOfColumn(sourceX1 + (startsInsideWideGlyph ? 1 : 0));
        final int x2 = line.findStartOfColumn(clippedSourceX2);
        final char[] sourceChars = (this == line) ? Arrays.copyOf(line.mText, line.mText.length) : line.mText;
        final long[] sourceStyles = (this == line) ? Arrays.copyOf(line.mStyle, line.mStyle.length) : line.mStyle;
        final int[] sourceLinks = (line.mHyperlinkIds == null) ? null :
            ((this == line) ? Arrays.copyOf(line.mHyperlinkIds, line.mHyperlinkIds.length) : line.mHyperlinkIds);
        if (startsInsideWideGlyph) {
            // A clipped second half is a blank, not a base for the omitted glyph's combining marks.
            setChar(destinationX++, ' ', sourceStyles[sourceX1], sourceLinks == null ? 0 : sourceLinks[sourceX1], false);
            sourceX1++;
        }
        int latestNonCombiningWidth = 0;
        for (int i = x1; i < x2; i++) {
            char sourceChar = sourceChars[i];
            int codePoint = Character.isHighSurrogate(sourceChar) ? Character.toCodePoint(sourceChar, sourceChars[++i]) : sourceChar;
            int w = WcWidth.width(codePoint);
            if (w > 0) {
                destinationX += latestNonCombiningWidth;
                sourceX1 += latestNonCombiningWidth;
                latestNonCombiningWidth = w;
            }
            int linkId = (sourceLinks != null) ? sourceLinks[sourceX1] : 0;
            setChar(destinationX, codePoint, sourceStyles[sourceX1], linkId, false);
        }
        if (clippedSourceX2 < sourceX2) {
            setChar(destinationEnd - 1, ' ', sourceStyles[clippedSourceX2], 0, false);
        }
    }

    public int getSpaceUsed() {
        return mSpaceUsed;
    }

    boolean isLineWrapped() {
        return mWrap != Wrap.NONE;
    }

    void setLineWrap(boolean beforeWideChar) {
        // A space already written at the margin remains text after cursor motion cancels autowrap.
        mWrap = beforeWideChar && mWrittenColumns < mColumns && mText[mSpaceUsed - 1] == ' '
            ? Wrap.WIDE_PADDING : Wrap.SOFT;
    }

    void clearLineWrap() {
        mWrap = Wrap.NONE;
    }

    /** Exclusive UTF-16 end for text extraction. A soft wrap preserves even written trailing spaces. */
    int textEndIndex(int start, int end) {
        if (end == mSpaceUsed && isLineWrapped()) {
            return mWrap == Wrap.WIDE_PADDING ? Math.max(start, end - 1) : end;
        }
        while (end > start && mText[end - 1] == ' ') end--;
        return end;
    }

    /** Reflow retains written cells and their attributes, independently of copy-text trimming. */
    int reflowEndIndex() {
        int end = textEndIndex(0, mSpaceUsed);
        if (isLineWrapped()) return end;
        end = Math.max(end, findStartOfColumn(mWrittenColumns));
        for (int column = mColumns - 1; column >= mWrittenColumns; column--) {
            if (mStyle[column] != mBlankStyle || getHyperlinkId(column) != 0) {
                end = Math.max(end, findStartOfColumn(column + 1));
                break;
            }
        }
        return end;
    }

    void copyBlankStyleFrom(TerminalRow source, int startColumn) {
        mBlankStyle = source.mBlankStyle;
        mHasExplicitBlankStyle = source.mHasExplicitBlankStyle;
        Arrays.fill(mStyle, startColumn, mColumns, mBlankStyle);
    }

    boolean isColumnWritten(int column) {
        return column >= 0 && column < mWrittenColumns;
    }

    boolean isAtWrittenEnd(int column) {
        return column > 0 && column == mWrittenColumns;
    }

    enum EraseMode { ALL, UNPROTECTED, UNPROTECTED_KEEP_STYLE }

    /** Replace cells without making erased blanks part of the written prefix. */
    void erase(int startColumn, int endColumn, long style, EraseMode mode) {
        if (startColumn >= endColumn) return;
        boolean keepCellStyle = mode == EraseMode.UNPROTECTED_KEEP_STYLE;
        int start = glyphStartAt(startColumn);
        int end = glyphEndBefore(endColumn);
        int keptWrittenEnd = 0;
        boolean uniformClear = startColumn == 0 && endColumn == mColumns && !keepCellStyle;
        for (int column = startColumn; column < endColumn; column++) {
            long cellStyle = mStyle[column];
            if (mode != EraseMode.ALL) {
                // Erasing one half also removes the glyph, so respect protection on either half.
                int glyphStart = glyphStartAt(column);
                int glyphEnd = glyphEndBefore(column + 1);
                int effects = TextStyle.decodeEffect(mStyle[glyphStart]) | TextStyle.decodeEffect(mStyle[glyphEnd - 1]);
                if ((effects & TextStyle.CHARACTER_ATTRIBUTE_PROTECTED) != 0) {
                    // Protection does not make a previously erased or unwritten blank part of the prefix.
                    if (glyphStart < mWrittenColumns) keptWrittenEnd = Math.min(glyphEnd, mWrittenColumns);
                    uniformClear = false;
                    column = glyphEnd - 1;
                    continue;
                }
            }
            long eraseStyle = keepCellStyle && !TextStyle.isTerminalBitmap(cellStyle) ? cellStyle : style;
            setChar(column, ' ', eraseStyle, 0, false);
        }
        replaceWrittenColumns(start, end, keptWrittenEnd);
        if (uniformClear) mBlankStyle = style;
        if (endColumn == mColumns) mHasExplicitBlankStyle = true;
    }

    private int glyphStartAt(int column) {
        return wideDisplayCharacterStartingAt(column - 1) ? column - 1 : column;
    }

    private int glyphEndBefore(int endColumn) {
        return wideDisplayCharacterStartingAt(endColumn - 1) ? endColumn + 1 : endColumn;
    }

    /** First cell of the glyph covering this column (including a wide glyph's second cell). */
    public int snapToGlyphStart(int column) {
        return glyphStartAt(column);
    }

    /** Last cell of the glyph covering this column, for an inclusive selection endpoint. */
    public int snapToGlyphEnd(int column) {
        return glyphEndBefore(column + 1) - 1;
    }

    /** Convert a UTF-16 boundary in this row to a cell boundary. Combining marks add no cells. */
    int columnAtIndex(int index) {
        if (!mHasNonOneWidthOrSurrogateChars) return index;
        if (index == mSpaceUsed) return mColumns;
        int column = 0;
        for (int i = 0; i < index; ) {
            int codePoint = Character.codePointAt(mText, i, mSpaceUsed);
            column += Math.max(0, WcWidth.width(codePoint));
            i += Character.charCount(codePoint);
        }
        return column;
    }

    /** Retain the untouched prefix/suffix and any written cells supplied by the replacement. */
    private void replaceWrittenColumns(int startColumn, int endColumn, int replacementWrittenEnd) {
        if (mWrittenColumns <= endColumn) mWrittenColumns = Math.min(mWrittenColumns, startColumn);
        extendWrittenColumns(replacementWrittenEnd);
    }

    private void extendWrittenColumns(int endColumn) {
        mWrittenColumns = Math.max(mWrittenColumns, endColumn);
        if (mWrittenColumns == mColumns && mWrap == Wrap.WIDE_PADDING) mWrap = Wrap.SOFT;
    }

    /** Note that the column may end of second half of wide character. */
    public int findStartOfColumn(int column) {
        if (column <= 0) return 0;
        if (column >= mColumns) return getSpaceUsed();
        if (!mHasNonOneWidthOrSurrogateChars) return column;
        if (column == mCachedColumn) return mCachedCharIndex;

        int currentColumn = 0;
        int currentCharIndex = 0;
        if (column > mCachedColumn) {
            currentColumn = mCachedColumn;
            currentCharIndex = mCachedCharIndex;
        }

        final char[] text = mText;
        final int spaceUsed = mSpaceUsed;
        while (currentCharIndex < spaceUsed) {
            int codePoint = Character.codePointAt(text, currentCharIndex, spaceUsed);
            int newCharIndex = currentCharIndex + Character.charCount(codePoint);
            int wcwidth = WcWidth.width(codePoint);
            if (wcwidth > 0) {
                currentColumn += wcwidth;
                if (currentColumn == column) {
                    newCharIndex = skipTrailingCombiningChars(text, newCharIndex, spaceUsed);
                    mCachedColumn = column;
                    mCachedCharIndex = newCharIndex;
                    return newCharIndex;
                } else if (currentColumn > column) {
                    // Wide column straddling target column; cache the wide char's start column.
                    mCachedColumn = currentColumn - wcwidth;
                    mCachedCharIndex = currentCharIndex;
                    return currentCharIndex;
                }
            }
            currentCharIndex = newCharIndex;
        }
        return spaceUsed;
    }

    private static int skipTrailingCombiningChars(char[] text, int charIndex, int spaceUsed) {
        while (charIndex < spaceUsed) {
            int codePoint = Character.codePointAt(text, charIndex, spaceUsed);
            if (WcWidth.width(codePoint) > 0) break;
            charIndex += Character.charCount(codePoint);
        }
        return charIndex;
    }

    /** Probe using a local cursor: looking ahead must not advance the column lookup cache. */
    private boolean wideDisplayCharacterStartingAt(int column) {
        if (!mHasNonOneWidthOrSurrogateChars || column < 0 || column >= mColumns - 1) {
            return false;
        }
        if (column == mCachedColumn) {
            return mCachedCharIndex < mSpaceUsed && WcWidth.width(mText, mCachedCharIndex) == 2;
        }

        int currentColumn = 0;
        int currentCharIndex = 0;
        if (column > mCachedColumn) {
            currentColumn = mCachedColumn;
            currentCharIndex = mCachedCharIndex;
        }

        final char[] text = mText;
        final int spaceUsed = mSpaceUsed;
        while (currentCharIndex < spaceUsed) {
            char c = text[currentCharIndex++];
            int codePoint = Character.isHighSurrogate(c) ? Character.toCodePoint(c, text[currentCharIndex++]) : c;
            int wcwidth = WcWidth.width(codePoint);
            if (wcwidth > 0) {
                if (currentColumn == column) {
                    return wcwidth == 2;
                }
                currentColumn += wcwidth;
                if (currentColumn > column) {
                    return false;
                }
            }
        }
        return false;
    }

    public void clear(long style) {
        Arrays.fill(mText, ' ');
        Arrays.fill(mStyle, style);
        mSpaceUsed = mColumns;
        mWrittenColumns = 0;
        mBlankStyle = style;
        mHasExplicitBlankStyle = false;
        mHasNonOneWidthOrSurrogateChars = false;
        mHasTerminalBitmap = false;
        clearLineWrap();
        mHyperlinkIds = null;
        mSemanticFlags = 0;
        mSemanticMarkers = null;
        // Load-bearing: copyInterval() can re-enable the slow path via mHasNonOneWidthOrSurrogateChars |= ...
        // without re-anchoring the cache (only setChar() does), so a stale cursor must not survive a clear.
        mCachedColumn = 0;
        mCachedCharIndex = 0;
    }

    // https://github.com/steven676/Android-Terminal-Emulator/commit/9a47042620bec87617f0b4f5d50568535668fe26
    public void setChar(int columnToSet, int codePoint, long style) {
        setChar(columnToSet, codePoint, style, 0);
    }

    public void setChar(int columnToSet, int codePoint, long style, int hyperlinkId) {
        setChar(columnToSet, codePoint, style, hyperlinkId, true);
    }

    /** Change cell contents; reflow may replay unwritten cells, and bulk edits track their own extent. */
    void setChar(int columnToSet, int codePoint, long style, int hyperlinkId, boolean written) {
        if (columnToSet  < 0 || columnToSet >= mStyle.length)
            throw new IllegalArgumentException("TerminalRow.setChar(): columnToSet=" + columnToSet + ", codePoint=" + codePoint + ", style=" + style);

        final int newCodePointDisplayWidth = WcWidth.width(codePoint);
        if (newCodePointDisplayWidth == 2 && columnToSet == mColumns - 1)
            throw new IllegalArgumentException("Cannot put wide character in last column");
        if (newCodePointDisplayWidth <= 0 && TextStyle.isTerminalBitmap(mStyle[columnToSet])) {
            return;
        }

        if (written) {
            extendWrittenColumns(Math.min(mColumns, columnToSet + Math.max(1, newCodePointDisplayWidth)));
        }
        mStyle[columnToSet] = style;

        if (!mHasTerminalBitmap && TextStyle.isTerminalBitmap(style)) {
            mHasTerminalBitmap = true;
        }

        // Fast path when we don't have any chars with width != 1
        if (!mHasNonOneWidthOrSurrogateChars) {
            if (codePoint >= Character.MIN_SUPPLEMENTARY_CODE_POINT || newCodePointDisplayWidth != 1) {
                mHasNonOneWidthOrSurrogateChars = true;
                mCachedColumn = mCachedCharIndex = Math.max(0, columnToSet - 1);
            } else {
                mText[columnToSet] = (char) codePoint;
                setHyperlinkId(columnToSet, hyperlinkId);
                return;
            }
        }

        final boolean newIsCombining = newCodePointDisplayWidth <= 0;

        boolean wasExtraColForWideChar = (columnToSet > 0) && wideDisplayCharacterStartingAt(columnToSet - 1);

        if (newIsCombining) {
            // When standing at second half of wide character and inserting combining:
            if (wasExtraColForWideChar) columnToSet--;
        } else {
            // Check if we are overwriting the second half of a wide character starting at the previous column:
            if (wasExtraColForWideChar) {
                long leftStyle = TextStyle.isTerminalBitmap(style)
                    ? (TextStyle.isTerminalBitmap(mStyle[columnToSet - 1]) ? TextStyle.NORMAL : mStyle[columnToSet - 1])
                    : style;
                setChar(columnToSet - 1, ' ', leftStyle, 0, false);
            }
            // Check if we are overwriting the first half of a wide character starting at the next column:
            boolean overwritingWideCharInNextColumn = newCodePointDisplayWidth == 2 && wideDisplayCharacterStartingAt(columnToSet + 1);
            if (overwritingWideCharInNextColumn) {
                setChar(columnToSet + 1, ' ', style, 0, false);
                // The overwritten glyph's second cell is now unwritten, beyond this write.
                if (written) replaceWrittenColumns(columnToSet + 2, columnToSet + 3, 0);
            }
        }

        char[] text = mText;
        final int oldStartOfColumnIndex = findStartOfColumn(columnToSet);
        final int oldCodePointDisplayWidth = WcWidth.width(text, oldStartOfColumnIndex);

        // Get the number of elements in the mText array this column uses now
        int oldCharactersUsedForColumn;
        if (columnToSet + oldCodePointDisplayWidth < mColumns) {
            int oldEndOfColumnIndex = findStartOfColumn(columnToSet + oldCodePointDisplayWidth);
            oldCharactersUsedForColumn = oldEndOfColumnIndex - oldStartOfColumnIndex;
        } else {
            // Last character.
            oldCharactersUsedForColumn = mSpaceUsed - oldStartOfColumnIndex;
        }

        // Anchor the cursor cache at columnToSet before mutating mText[oldStartOfColumnIndex..].
        // Keeping it at columnToSet (rather than advancing past it) also ensures the next sequential
        // setChar's wideDisplayCharacterStartingAt(nextCol - 1) hits the cache immediately.
        mCachedColumn = columnToSet;
        mCachedCharIndex = oldStartOfColumnIndex;

        // If MAX_COMBINING_CHARACTERS_PER_COLUMN already exist in column, then ignore adding additional combining characters.
        if (newIsCombining) {
            int combiningCharsCount = WcWidth.zeroWidthCharsCount(mText, oldStartOfColumnIndex, oldStartOfColumnIndex + oldCharactersUsedForColumn);
            if (combiningCharsCount >= MAX_COMBINING_CHARACTERS_PER_COLUMN)
                return;
        }

        // Find how many chars this column will need
        int newCharactersUsedForColumn = Character.charCount(codePoint);
        if (newIsCombining) {
            // Combining characters are added to the contents of the column instead of overwriting them, so that they
            // modify the existing contents.
            // FIXME: Unassigned characters also get width=0.
            newCharactersUsedForColumn += oldCharactersUsedForColumn;
        }

        int oldNextColumnIndex = oldStartOfColumnIndex + oldCharactersUsedForColumn;
        int newNextColumnIndex = oldStartOfColumnIndex + newCharactersUsedForColumn;

        final int javaCharDifference = newCharactersUsedForColumn - oldCharactersUsedForColumn;
        if (javaCharDifference > 0) {
            // Shift the rest of the line right.
            int oldCharactersAfterColumn = mSpaceUsed - oldNextColumnIndex;
            if (mSpaceUsed + javaCharDifference > text.length) {
                // We need to grow the array
                char[] newText = new char[text.length + mColumns];
                System.arraycopy(text, 0, newText, 0, oldNextColumnIndex);
                System.arraycopy(text, oldNextColumnIndex, newText, newNextColumnIndex, oldCharactersAfterColumn);
                mText = text = newText;
            } else {
                System.arraycopy(text, oldNextColumnIndex, text, newNextColumnIndex, oldCharactersAfterColumn);
            }
        } else if (javaCharDifference < 0) {
            // Shift the rest of the line left.
            System.arraycopy(text, oldNextColumnIndex, text, newNextColumnIndex, mSpaceUsed - oldNextColumnIndex);
        }
        mSpaceUsed += javaCharDifference;

        // Store char. A combining character is stored at the end of the existing contents so that it modifies them:
        //noinspection ResultOfMethodCallIgnored - since we already now how many java chars is used.
        Character.toChars(codePoint, text, oldStartOfColumnIndex + (newIsCombining ? oldCharactersUsedForColumn : 0));

        if (oldCodePointDisplayWidth == 2 && newCodePointDisplayWidth == 1) {
            if (written) replaceWrittenColumns(columnToSet + 1, columnToSet + 2, 0);
            // Replace second half of wide char with a space. Which mean that we actually add a ' ' java character.
            if (mSpaceUsed + 1 > text.length) {
                char[] newText = new char[text.length + mColumns];
                System.arraycopy(text, 0, newText, 0, newNextColumnIndex);
                System.arraycopy(text, newNextColumnIndex, newText, newNextColumnIndex + 1, mSpaceUsed - newNextColumnIndex);
                mText = text = newText;
            } else {
                System.arraycopy(text, newNextColumnIndex, text, newNextColumnIndex + 1, mSpaceUsed - newNextColumnIndex);
            }
            text[newNextColumnIndex] = ' ';

            ++mSpaceUsed;
        } else if (oldCodePointDisplayWidth == 1 && newCodePointDisplayWidth == 2) {
            if (columnToSet == mColumns - 2) {
                // Truncate the line to the second part of this wide char:
                mSpaceUsed = newNextColumnIndex;
            } else {
                // Overwrite the contents of the next column, which mean we actually remove java characters. Due to the
                // check at the beginning of this method we know that we are not overwriting a wide char.
                int newNextNextColumnIndex = skipTrailingCombiningChars(text,
                    newNextColumnIndex + (Character.isHighSurrogate(text[newNextColumnIndex]) ? 2 : 1), mSpaceUsed);
                int nextLen = newNextNextColumnIndex - newNextColumnIndex;

                // Shift the array leftwards.
                System.arraycopy(text, newNextNextColumnIndex, text, newNextColumnIndex, mSpaceUsed - newNextNextColumnIndex);
                mSpaceUsed -= nextLen;
            }
        }

        if (!newIsCombining) {
            setHyperlinkId(columnToSet, hyperlinkId);
            if (newCodePointDisplayWidth == 2) {
                mStyle[columnToSet + 1] = style;
                setHyperlinkId(columnToSet + 1, hyperlinkId);
            } else if (oldCodePointDisplayWidth == 2 && columnToSet + 1 < mColumns) {
                setHyperlinkId(columnToSet + 1, 0);
            }
        }
    }

    public final int getHyperlinkId(int column) {
        return (mHyperlinkIds != null && column >= 0 && column < mHyperlinkIds.length) ? mHyperlinkIds[column] : 0;
    }

    public final void setHyperlinkId(int column, int hyperlinkId) {
        if (hyperlinkId == 0) {
            if (mHyperlinkIds != null) {
                mHyperlinkIds[column] = 0;
            }
        } else {
            if (mHyperlinkIds == null) {
                mHyperlinkIds = new int[mColumns];
            }
            mHyperlinkIds[column] = hyperlinkId;
        }
    }

    boolean isBlank() {
        for (int charIndex = 0, charLen = getSpaceUsed(); charIndex < charLen; charIndex++)
            if (mText[charIndex] != ' ') return false;
        return true;
    }

    public final long getStyle(int column) {
        return mStyle[column];
    }

}
