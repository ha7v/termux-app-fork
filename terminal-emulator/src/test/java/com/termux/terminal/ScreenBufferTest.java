package com.termux.terminal;

import java.util.Arrays;
import java.util.Random;

public class ScreenBufferTest extends TerminalTestCase {

	public void testBasics() {
		TerminalBuffer screen = new TerminalBuffer(5, 3, 3);
		assertEquals("", screen.getTranscriptText());
		screen.setChar(0, 0, 'a', 0);
		assertEquals("a", screen.getTranscriptText());
		screen.setChar(0, 0, 'b', 0);
		assertEquals("b", screen.getTranscriptText());
		screen.setChar(2, 0, 'c', 0);
		assertEquals("b c", screen.getTranscriptText());
		screen.setChar(2, 2, 'f', 0);
		assertEquals("b c\n\n  f", screen.getTranscriptText());
		screen.blockSet(0, 0, 2, 2, 'X', 0);
	}

	public void testBlockSet() {
		TerminalBuffer screen = new TerminalBuffer(5, 3, 3);
		screen.blockSet(0, 0, 2, 2, 'X', 0);
		assertEquals("XX\nXX", screen.getTranscriptText());
		screen.blockSet(1, 1, 2, 2, 'Y', 0);
		assertEquals("XX\nXYY\n YY", screen.getTranscriptText());
	}

	public void testGetSelectedText() {
		withTerminalSized(5, 3).enterString("ABCDEFGHIJ").assertLinesAre("ABCDE", "FGHIJ", "     ");
		assertEquals("AB", mTerminal.getSelectedText(0, 0, 1, 0));
		assertEquals("BC", mTerminal.getSelectedText(1, 0, 2, 0));
		assertEquals("CDE", mTerminal.getSelectedText(2, 0, 4, 0));
		assertEquals("FG", mTerminal.getSelectedText(0, 1, 1, 1));
		assertEquals("GH", mTerminal.getSelectedText(1, 1, 2, 1));
		assertEquals("HIJ", mTerminal.getSelectedText(2, 1, 4, 1));

		assertEquals("ABCDEFG", mTerminal.getSelectedText(0, 0, 1, 1));
		withTerminalSized(5, 3).enterString("ABCDE\r\nFGHIJ").assertLinesAre("ABCDE", "FGHIJ", "     ");
		assertEquals("ABCDE\nFG", mTerminal.getSelectedText(0, 0, 1, 1));
	}

	public void testSelectedTextIncludesBothHalvesOfWideGlyphAndTrailingCombiningMarks() {
		withTerminalSized(8, 3).enterString("A中B\r\ne\u0301 abc");
		TerminalBuffer screen = mTerminal.getScreen();
		for (int col = 1; col <= 2; col++) {
			assertEquals("A中", screen.getSelectedText(0, 0, col, 0));
			assertEquals("中", screen.getSelectedText(col, 0, col, 0));
			assertEquals("中B", screen.getSelectedText(col, 0, 3, 0));
		}
		assertEquals("e\u0301", screen.getSelectedText(0, 1, 0, 1));
		assertEquals("e\u0301 abc", screen.getSelectedText(0, 1, 4, 1));
		assertEquals("abc", screen.getSelectedText(2, 1, 4, 1));
	}

	public void testWordBoundsUseCellsAcrossPaddedWrapsAndStopAtBlankRows() {
		withTerminalSized(7, 3).enterString("中 e\u0301bc界😀 x");
		TerminalBuffer screen = mTerminal.getScreen();
		assertNull(screen.getWordBoundsAtLocation(2, 0));
		assertNull(screen.getWordBoundsAtLocation(6, 0)); // Unwritten wrap padding
		assertNull(screen.getWordBoundsAtLocation(-1, 1));
		for (int[] hit : new int[][]{{3, 0}, {5, 0}, {1, 1}, {3, 1}}) {
			int[] bounds = screen.getWordBoundsAtLocation(hit[0], hit[1]);
			assertTrue(Arrays.toString(bounds), Arrays.equals(new int[]{3, 0, 3, 1}, bounds));
			assertEquals("e\u0301bc界😀", screen.getSelectedText(bounds[0], bounds[1], bounds[2], bounds[3]));
		}
		withTerminalSized(5, 3).enterString("ABCDE\r\nFGHIJ");
		int[] bounds = mTerminal.getScreen().getWordBoundsAtLocation(0, 1);
		assertTrue(Arrays.toString(bounds), Arrays.equals(new int[]{0, 0, 4, 1}, bounds));
	}

	public void testGetSelectedTextJoinFullLines() {
		withTerminalSized(5, 3).enterString("ABCDE\r\nFG");
		assertEquals("ABCDEFG", mTerminal.getScreen().getSelectedText(0, 0, 1, 1, true, true));
		assertEquals("FG", mTerminal.getScreen().getSelectedText(7, 0, 1, 1, true, true));
		assertEquals("\nFG", mTerminal.getScreen().getSelectedText(7, 0, 1, 1, true, false));

		withTerminalSized(5, 3).enterString("ABC\r\nFG");
		assertEquals("ABC\nFG", mTerminal.getScreen().getSelectedText(0, 0, 1, 1, true, true));
		assertEquals("\nFG", mTerminal.getScreen().getSelectedText(7, 0, 1, 1, true, true));
	}

	public void testNarrowResizeClipsStaleSelectionWithoutCopyingLastCell() {
		withTerminalSized(80, 4).enterString("中😀\033[1;40HXab中😀");
		TerminalBuffer screen = mTerminal.getScreen();
		assertEquals("中😀", screen.getSelectedText(42, 0, 45, 0));
		resize(40, 4);
		assertEquals("X", screen.getSelectedText(39, 0, 39, 0));
		assertEquals("", screen.getSelectedText(42, 0, 45, 0));
		assertEquals("", screen.getSelectedText(40, 0, 79, 0));
		assertEquals("ab", screen.getSelectedText(42, 0, 1, 1));
		assertEquals("\nab", screen.getSelectedText(42, 0, 1, 1, false));
		assertEquals("ab中😀", screen.getSelectedText(-1, 1, Integer.MAX_VALUE, 1));
		assertEquals("", screen.getSelectedText(0, 1, 1, 0));
		assertEquals("", screen.getSelectedText(0, 0, -1, 0));
		assertEquals("", screen.getSelectedText(0, 4, 1, 8));
		assertEquals("", new TerminalBuffer(0, 2, 2).getSelectedText(0, 0, 1, 1));
		assertEquals("", new TerminalBuffer(2, 0, 0).getSelectedText(0, 0, 1, 1));
	}

	public void testGetSelectedTextKeepsTrailingSpaceOfWrappedLine() {
		withTerminalSized(5, 3).enterString("ABCD EF");
		assertEquals("ABCD EF", mTerminal.getSelectedText(0, 0, 4, 1));
	}

	public void testGetSelectedTextWithWideCharMovedToNextRow() {
		// A wide character that does not fit in the last column is moved to the next row, leaving the
		// last column blank although nothing was written to it, so it is not part of the text.
		withTerminalSized(5, 3).enterString("ABCD中");
		assertEquals("ABCD中", mTerminal.getSelectedText(0, 0, 4, 1));
	}

	public void testGetSelectedTextKeepsWrittenSpaceBeforeWideChar() {
		// The last column holds a space that was written to it, which is part of the text even though
		// the wide character after it did not fit and was moved to the next row.
		withTerminalSized(5, 3).enterString("ABCD 中");
		assertEquals("ABCD 中", mTerminal.getSelectedText(0, 0, 4, 1));
	}

	public void testGetSelectedTextWithWideCharAfterCursorMovedToLastColumn() {
		// The last column was written before the cursor was moved back to it, so its character is part
		// of the text even though the wide character wraps before writing anything.
		withTerminalSized(5, 3).enterString("ABCDE\033[1;5H中");
		assertEquals("ABCDE中", mTerminal.getSelectedText(0, 0, 4, 1));
	}

	public void testGetSelectedTextWithLastColumnWrittenAfterWideCharWrap() {
		// The last column is written after the wide character wrapped, so its character is part of the
		// text even though the wrap left the column blank at the time.
		withTerminalSized(5, 3).enterString("ABCD中\033[1;5HX");
		assertEquals("ABCDX中", mTerminal.getSelectedText(0, 0, 4, 1));
	}

	public void testWordAndSelectionDistinguishWrapPaddingFromAWrittenSpace() {
		withTerminalSized(5, 3).enterString("ABCD中");
		TerminalBuffer screen = mTerminal.getScreen();
		int[] offset = new int[1];
		assertEquals("ABCD中", screen.getWordAtLocation(1, 1, offset));
		assertEquals(4, offset[0]);
		assertEquals("", screen.getWordAtLocation(4, 0));
		// Overwrite the placeholder with an actual space: same pixels, different logical text.
		enterString("\033[1;5H ");
		assertEquals("ABCD 中", screen.getSelectedText(0, 0, 4, 1));
		assertEquals("中", screen.getWordAtLocation(1, 1, offset));
		assertEquals(0, offset[0]);
	}

	/** The pre-D whole-logical-line algorithm, kept only as a differential oracle. */
	private static String wholeLineWord(TerminalBuffer screen, int x, int y, int[] offset) {
		offset[0] = -1;
		if (x < 0 || x >= screen.mColumns || y < -screen.getActiveTranscriptRows() || y >= screen.mScreenRows) return "";
		int first = y;
		int last = y;
		while (first > -screen.getActiveTranscriptRows() && screen.isRowJoinedWithNext(first - 1)) first--;
		while (last < screen.mScreenRows - 1 && screen.isRowJoinedWithNext(last)) last++;
		StringBuilder builder = new StringBuilder();
		int hit = -1;
		for (int row = first; row <= last; row++) {
			TerminalRow line = screen.getRow(row);
			int end = line.textEndIndex(0, line.getSpaceUsed());
			if (row == y) {
				int index = line.findStartOfColumn(x);
				if (index >= end) return "";
				hit = builder.length() + index;
			}
			builder.append(line.mText, 0, end);
		}
		if (hit < 0 || hit >= builder.length()) return "";
		String text = builder.toString();
		int left = text.lastIndexOf(' ', hit);
		int right = text.indexOf(' ', hit);
		if (right < 0) right = text.length();
		if (left == right) return "";
		int start = left + 1;
		// Combining marks attached to the preceding space belong to that space cell, not the word.
		if (left >= 0) {
			while (start < hit) {
				int cp = text.codePointAt(start);
				if (WcWidth.width(cp) > 0) break;
				start += Character.charCount(cp);
			}
		}
		offset[0] = hit - start;
		return text.substring(start, right);
	}

	private void assertAllWordsMatchWholeLineOracle(String context) {
		TerminalBuffer screen = mTerminal.getScreen();
		int[] expectedOffset = new int[1];
		int[] actualOffset = new int[1];
		for (int y = -screen.getActiveTranscriptRows() - 1; y <= screen.mScreenRows; y++) {
			for (int x = -1; x <= screen.mColumns; x++) {
				String expected = wholeLineWord(screen, x, y, expectedOffset);
				String actual = screen.getWordAtLocation(x, y, actualOffset);
				String cell = context + " x=" + x + " y=" + y;
				assertEquals(cell, expected, actual);
				assertEquals(cell + " UTF-16 offset", expectedOffset[0], actualOffset[0]);
				int[] bounds = screen.getWordBoundsAtLocation(x, y);
				if (bounds == null) {
					assertEquals(cell, "", actual);
					assertEquals(cell, -1, actualOffset[0]);
				} else {
					assertEquals(cell + " bounds vs word", actual,
						screen.getSelectedText(bounds[0], bounds[1], bounds[2], bounds[3], true, true));
				}
			}
		}
	}

	public void testDemandWordExtractionMatchesWholeLineAtEveryCell() {
		String[] inputs = {
			"ABCD中", "ABCD 中", "ABCD中\033[1;5H ", "ABCDE\r\nFGHIJ\r\nKLMNO",
			"AB  CD\r\nEF  GH", "a\u0308\uD834\uDD1E\uD840\uDF0E z\uD834\uDD67界  tail",
			"xx\r\n \r\n\r\nABCDE中  a\u0303 bcdefghijklmno\r\nlast"
		};
		for (String input : inputs) {
			withTerminalSized(5, 4).enterString(input);
			assertAllWordsMatchWholeLineOracle("fixture=" + input);
		}
		int[] alphabet = {'a', 'b', ' ', ' ', '界', 0x2070E, 0x1D11E, 0x0308, 0x1D167};
		for (int seed = 0; seed < 20; seed++) {
			Random random = new Random(0xD00D0000L + seed);
			StringBuilder input = new StringBuilder();
			for (int i = 0; i < 120; i++) {
				if (random.nextInt(12) == 0) input.append("\r\n");
				else input.appendCodePoint(alphabet[random.nextInt(alphabet.length)]);
			}
			withTerminalSized(5 + seed % 9, 6).enterString(input.toString());
			assertAllWordsMatchWholeLineOracle("seed=" + seed);
		}
	}

	public void testShortWordBetweenLargeUnrelatedJoinedText() {
		mTerminal = new TerminalEmulator(mOutput, 80, 24, 13, 15, 2000, null);
		char[] text = new char[80 * 2000];
		Arrays.fill(text, 'x');
		int hit = 1976 * 80 + 39;
		String token = " tag ";
		token.getChars(0, token.length(), text, hit);
		enterString(new String(text));
		assertEquals(1976, mTerminal.getScreen().getActiveTranscriptRows());
		int[] offset = new int[1];
		assertEquals("tag", mTerminal.getScreen().getWordAtLocation(41, 0, offset));
		assertEquals(1, offset[0]);
		assertEquals("tag", wholeLineWord(mTerminal.getScreen(), 41, 0, offset));
		assertEquals(1, offset[0]);
	}

	public void testWordSpanningTwoThousandRowsHasNoLengthLimit() {
		mTerminal = new TerminalEmulator(mOutput, 80, 24, 13, 15, 2000, null);
		StringBuilder url = new StringBuilder("https://example.org/");
		while (url.length() < 80 * 2000) url.append('a');
		enterString(url.toString());
		int[] offset = new int[1];
		assertEquals(url.toString(), mTerminal.getScreen().getWordAtLocation(1, 0, offset));
		assertEquals(1976 * 80 + 1, offset[0]);
		assertEquals(url.toString(), mTerminal.getScreen().getWordAtLocation(0, -1976, offset));
		assertEquals(0, offset[0]);
		assertEquals(url.toString(), mTerminal.getScreen().getWordAtLocation(79, 23, offset));
		assertEquals(80 * 2000 - 1, offset[0]);
	}

	public void testWordOffsetOutputsHandleSpacesPaddingAndInvalidLocations() {
		withTerminalSized(5, 3).enterString("ABCD中");
		TerminalBuffer screen = mTerminal.getScreen();
		int[] offset = {123};
		assertEquals("", screen.getWordAtLocation(4, 0, offset));
		assertEquals(-1, offset[0]);
		assertEquals("", screen.getWordAtLocation(-1, 0, offset));
		assertEquals(-1, offset[0]);
		assertEquals("", screen.getWordAtLocation(3, 1, offset));
		assertEquals(-1, offset[0]);
		assertEquals("ABCD中", screen.getWordAtLocation(1, 1, new int[0]));
		assertEquals("ABCD中", screen.getWordAtLocation(1, 1, null));
		enterString("\033[1;5H ");
		assertEquals("", screen.getWordAtLocation(4, 0, offset));
		assertEquals(-1, offset[0]);
	}

	public void testGetWordAtLocation() {
		withTerminalSized(5, 3).enterString("ABCDEFGHIJ\r\nKLMNO");
		assertEquals("ABCDEFGHIJKLMNO", mTerminal.getScreen().getWordAtLocation(0, 0));
		assertEquals("ABCDEFGHIJKLMNO", mTerminal.getScreen().getWordAtLocation(4, 1));
		assertEquals("ABCDEFGHIJKLMNO", mTerminal.getScreen().getWordAtLocation(4, 2));

		withTerminalSized(5, 3).enterString("ABC DEF GHI ");
		assertEquals("ABC", mTerminal.getScreen().getWordAtLocation(0, 0));
		assertEquals("", mTerminal.getScreen().getWordAtLocation(3, 0));
		assertEquals("DEF", mTerminal.getScreen().getWordAtLocation(4, 0));
		assertEquals("DEF", mTerminal.getScreen().getWordAtLocation(0, 1));
		assertEquals("DEF", mTerminal.getScreen().getWordAtLocation(1, 1));
		assertEquals("GHI", mTerminal.getScreen().getWordAtLocation(0, 2));
		assertEquals("", mTerminal.getScreen().getWordAtLocation(1, 2));
		assertEquals("", mTerminal.getScreen().getWordAtLocation(2, 2));
	}

	public void testGetWordAtLocationAcrossTranscriptBoundary() {
		// A wrapped word whose head has scrolled into the transcript must
		// still be returned whole when tapping its visible tail (#5368).
		String url = "https://www.google.com/search?q=termux+terminal+onclick+url+open+wrapped+long+url+tap+opens+only+first+line";
		withTerminalSized(80, 3).enterString("pad1\r\npad2\r\npad3\r\npad4\r\n" + url + "\r\n$ \r\nlast");
		assertEquals(url, mTerminal.getScreen().getWordAtLocation(5, 0));
		assertEquals(url, mTerminal.getScreen().getWordAtLocation(10, -1));
	}

	public void testGetWordAtLocationWithWideCharsAndWrappedUrl() {
		// Wide CJK chars consume 2 columns per Java char; tapping the URL on either
		// row 0 or its wrapped continuation on row 1 must extract the full URL cleanly.
		withTerminalSized(12, 3).enterString("中文 https://example.com/ok");
		assertEquals("中文", mTerminal.getScreen().getWordAtLocation(0, 0));
		assertEquals("中文", mTerminal.getScreen().getWordAtLocation(1, 0));
		assertEquals("中文", mTerminal.getScreen().getWordAtLocation(3, 0));
		assertEquals("", mTerminal.getScreen().getWordAtLocation(4, 0));
		assertEquals("https://example.com/ok", mTerminal.getScreen().getWordAtLocation(5, 0));
		assertEquals("https://example.com/ok", mTerminal.getScreen().getWordAtLocation(11, 0));
		assertEquals("https://example.com/ok", mTerminal.getScreen().getWordAtLocation(0, 1));
		assertEquals("https://example.com/ok", mTerminal.getScreen().getWordAtLocation(10, 1));
		assertEquals("https://example.com/ok", mTerminal.getScreen().getWordAtLocation(2, 2));
		assertEquals("", mTerminal.getScreen().getWordAtLocation(5, 2));
		assertEquals("", mTerminal.getScreen().getWordAtLocation(-1, 0));
		assertEquals("", mTerminal.getScreen().getWordAtLocation(12, 0));
	}

	public void testWordBoundsExcludeCombiningMarksOnPrecedingSpace() {
		withTerminalSized(10, 4).enterString("a \u0301x\u0301z");
		TerminalBuffer screen = mTerminal.getScreen();
		int[] offset = new int[1];
		int[] bounds = screen.getWordBoundsAtLocation(2, 0);
		assertNotNull(bounds);
		assertEquals(2, bounds[0]);
		assertEquals(0, bounds[1]);
		assertEquals(3, bounds[2]);
		assertEquals(0, bounds[3]);
		String word = screen.getWordAtLocation(2, 0, offset);
		assertEquals("x\u0301z", word);
		assertEquals(0, offset[0]);
		assertEquals(word, screen.getSelectedText(bounds[0], bounds[1], bounds[2], bounds[3], true, true));
		assertNull(screen.getWordBoundsAtLocation(1, 0));

		// A wrapped previous row ending in space+combining must not join into the next row's word.
		withTerminalSized(4, 3).enterString("abc \u0301def");
		TerminalBuffer wrapped = mTerminal.getScreen();
		int[] nextBounds = wrapped.getWordBoundsAtLocation(0, 1);
		assertNotNull(nextBounds);
		assertEquals(0, nextBounds[0]);
		assertEquals(1, nextBounds[1]);
		assertEquals(2, nextBounds[2]);
		assertEquals(1, nextBounds[3]);
		assertEquals("def", wrapped.getWordAtLocation(0, 1));
	}
}
