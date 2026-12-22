package com.termux.terminal;

import java.util.ArrayList;
import java.util.List;

public class SemanticOscTest extends TerminalTestCase {

    public void testOsc8ZeroAllocationOnPlainRowsAndBasicBinding() {
        withTerminalSized(12, 4);
        enterString("plain text\r\n");
        TerminalRow row0 = mTerminal.getScreen().mLines[mTerminal.getScreen().externalToInternalRow(0)];
        assertNull(row0.mHyperlinkIds);
        assertNull(mTerminal.getScreen().getHyperlinkAt(0, 0));

        // OSC 8 with id param + BEL, and closing OSC 8 with ST
        enterString("\033]8;id=link1;https://termux.dev/docs\007Docs\033]8;;\033\\ plain");
        assertEquals("https://termux.dev/docs", mTerminal.getScreen().getHyperlinkAt(0, 1));
        assertEquals("https://termux.dev/docs", mTerminal.getScreen().getHyperlinkAt(3, 1));
        assertNull(mTerminal.getScreen().getHyperlinkAt(4, 1));
        assertNull(mTerminal.getScreen().getHyperlinkAt(6, 1));
    }

    public void testOsc8WideCharactersOverwriteAndErase() {
        withTerminalSized(10, 3);
        // Wide CJK hyperlink occupies columns 0..1 and 2..3
        enterString("\033]8;;https://example.com/cjk\007点击\033]8;;\007AB");
        assertEquals("https://example.com/cjk", mTerminal.getScreen().getHyperlinkAt(0, 0));
        assertEquals("https://example.com/cjk", mTerminal.getScreen().getHyperlinkAt(1, 0));
        assertEquals("https://example.com/cjk", mTerminal.getScreen().getHyperlinkAt(2, 0));
        assertEquals("https://example.com/cjk", mTerminal.getScreen().getHyperlinkAt(3, 0));
        assertNull(mTerminal.getScreen().getHyperlinkAt(4, 0));

        // Overwrite first wide char at col 0 with unlinked ASCII 'X' -> clears both col 0 and col 1
        enterString("\rX");
        assertNull(mTerminal.getScreen().getHyperlinkAt(0, 0));
        assertNull(mTerminal.getScreen().getHyperlinkAt(1, 0));
        assertEquals("https://example.com/cjk", mTerminal.getScreen().getHyperlinkAt(2, 0));

        // Erase to end of line (CSI K) clears remaining hyperlinks
        enterString("\033[K");
        assertNull(mTerminal.getScreen().getHyperlinkAt(2, 0));
        assertNull(mTerminal.getScreen().getHyperlinkAt(3, 0));
    }

    public void testOsc8ReflowPreservesHyperlinks() {
        withTerminalSized(10, 4);
        enterString("go \033]8;;https://example.org/reflow\007ABCDEF\033]8;;\007!");
        assertEquals("https://example.org/reflow", mTerminal.getScreen().getHyperlinkAt(3, 0));
        assertEquals("https://example.org/reflow", mTerminal.getScreen().getHyperlinkAt(8, 0));
        assertNull(mTerminal.getScreen().getHyperlinkAt(9, 0));

        // Narrow terminal to 6 columns -> "go ABC" on row 0, "DEF!" on row 1
        resize(6, 4);
        assertNull(mTerminal.getScreen().getHyperlinkAt(2, 0));
        assertEquals("https://example.org/reflow", mTerminal.getScreen().getHyperlinkAt(3, 0));
        assertEquals("https://example.org/reflow", mTerminal.getScreen().getHyperlinkAt(5, 0));
        assertEquals("https://example.org/reflow", mTerminal.getScreen().getHyperlinkAt(0, 1));
        assertEquals("https://example.org/reflow", mTerminal.getScreen().getHyperlinkAt(2, 1));
        assertNull(mTerminal.getScreen().getHyperlinkAt(3, 1));
    }

    public void testReflowKeepsLinkAndShellMarkersToRightOfCursor() {
        withTerminalSized(12, 4).enterString("$ \033]133;C\007\033]8;;https://example.org/output\007ABCDEF\033]8;;\007\033]133;D\007\r");
        resize(5, 4).assertCursorAt(0, 0);
        TerminalBuffer screen = mTerminal.getScreen();
        assertEquals("ABCDEF", screen.getLastCommandOutput());
        assertEquals("https://example.org/output", screen.getHyperlinkAt(2, 1));
        assertNull(screen.getHyperlinkAt(3, 1));
    }

    public void testInsertDeleteSingleWidthCellsPreserveLinksStylesAndShellMarkers() {
        withTerminalSized(8, 3).enterString("\033]133;C\007a\033[31m\033]8;;https://example.org/copy\007bc\033]8;;\007\033[0mdef");
        TerminalBuffer screen = mTerminal.getScreen();
        long linkedStyle = screen.getStyleAt(0, 1);
        enterString("\033[1;2H\033[@").assertLinesAre("a bcdef ", "        ", "        ");
        assertNull(screen.getHyperlinkAt(1, 0));
        assertEquals("https://example.org/copy", screen.getHyperlinkAt(2, 0));
        assertEquals("https://example.org/copy", screen.getHyperlinkAt(3, 0));
        assertEquals(linkedStyle, screen.getStyleAt(0, 2));
        assertEquals(linkedStyle, screen.getStyleAt(0, 3));
        assertEquals(0, screen.getRow(0).mSemanticMarkers.outputStartCol);
        enterString("\033[P").assertLinesAre("abcdef  ", "        ", "        ");
        assertEquals("https://example.org/copy", screen.getHyperlinkAt(1, 0));
        assertEquals("https://example.org/copy", screen.getHyperlinkAt(2, 0));
        assertNull(screen.getHyperlinkAt(3, 0));
        assertEquals(linkedStyle, screen.getStyleAt(0, 1));
        assertEquals(0, screen.getRow(0).mSemanticMarkers.outputStartCol);
    }

    public void testOsc8SchemeSecurityAndGarbageCollection() {
        withTerminalSized(20, 4);
        // Reject dangerous and malformed schemes
        enterString("\033]8;;javascript:alert(1)\007JS\033]8;;\007");
        enterString("\033]8;;intent://scan/#Intent;end\007I\033]8;;\007");
        enterString("\033]8;;content://media/external\007C\033]8;;\007");
        enterString("\033]8;;data:text/html,hi\007D\033]8;;\007");
        enterString("\033]8;;file://hostonly\007H\033]8;;\007");
        enterString("\033]8;;file://host#a/b\007Q\033]8;;\007");
        enterString("\033]8;;file:/etc/passwd\007S\033]8;;\007");
        for (int c = 0; c < 8; c++) {
            assertNull(mTerminal.getScreen().getHyperlinkAt(c, 0));
        }

        // Accept mailto:, OSC 8 file:// (empty or explicit host per RFC 8089), ssh://, and sftp://
        enterString("\r\n\033]8;;mailto:dev@termux.dev\007Mail\033]8;;\007");
        assertEquals("mailto:dev@termux.dev", mTerminal.getScreen().getHyperlinkAt(0, 1));
        enterString("\r\n\033]8;id=f1;file:///home/user/TerminalRow.java#L80-L111\007Row\033]8;;\007 ");
        enterString("\033]8;;file://devbox/etc/hosts\007H\033]8;;\007 ");
        enterString("\033]8;;ssh://user@devbox:2222\007S\033]8;;\007");
        assertEquals("file:///home/user/TerminalRow.java#L80-L111", mTerminal.getScreen().getHyperlinkAt(0, 2));
        assertEquals("file://devbox/etc/hosts", mTerminal.getScreen().getHyperlinkAt(4, 2));
        assertEquals("ssh://user@devbox:2222", mTerminal.getScreen().getHyperlinkAt(6, 2));

        // Verify GC reclaims scrolled-out links across > MAX_HYPERLINKS (1024) unique URLs
        withTerminalSized(12, 3);
        for (int i = 0; i < 1400; i++) {
            enterString("\033]8;;https://example.com/" + i + "\007L\033]8;;\007\r\n");
        }
        enterString("\033]8;;https://example.com/final\007END\033]8;;\007");
        assertEquals("https://example.com/final", mTerminal.getScreen().getHyperlinkAt(0, 2));
        List<CharSequence> live = new ArrayList<>(mTerminal.getScreen().collectHyperlinks());
        assertTrue(live.contains("https://example.com/final"));
        assertFalse(live.contains("https://example.com/0"));
    }

    public void testGetWordAtLocationReturnsExactOffsetAcrossWrappedAndWideChars() {
        withTerminalSized(10, 3);
        // '详' (cols 0..1), '情' (cols 2..3), '：' (cols 4..5), then "https://a.co" wrapping to row 1.
        enterString("详情：https://a.co");
        int[] offset = new int[1];
        assertEquals("详情：https://a.co", mTerminal.getScreen().getWordAtLocation(0, 0, offset));
        assertEquals(0, offset[0]);

        assertEquals("详情：https://a.co", mTerminal.getScreen().getWordAtLocation(6, 0, offset));
        assertEquals(3, offset[0]); // 'h' is char index 3 after 3 BMP CJK chars

        assertEquals("详情：https://a.co", mTerminal.getScreen().getWordAtLocation(0, 1, offset));
        assertEquals(7, offset[0]); // 's' after "详情：http"
    }

    public void testWordOffsetsRemainUtf16AcrossSurrogatesCombiningMarksAndOsc8() {
        String target = "https://example.org/osc8";
        String token = "a\u0308\uD834\uDD1E\uD840\uDF0Ez\uD834\uDD67";
        withTerminalSized(4, 3).enterString("\033]8;;" + target + "\007" + token + "\033]8;;\007 ");
        TerminalBuffer screen = mTerminal.getScreen();
        int[] offset = new int[1];
        for (int col : new int[]{2, 3}) {
            assertEquals(target, screen.getHyperlinkAt(col, 0));
            assertEquals(token, screen.getWordAtLocation(col, 0, offset));
            assertEquals(4, offset[0]); // Both halves of the supplementary CJK glyph.
        }
        assertEquals(token, screen.getWordAtLocation(1, 0, offset));
        assertEquals(2, offset[0]); // Width-one surrogate follows a base plus combining mark.
        assertEquals(token, screen.getWordAtLocation(0, 1, offset));
        assertEquals(6, offset[0]); // 'z' starts after both surrogate pairs.
        assertEquals(target, screen.getHyperlinkAt(0, 1));
        assertEquals("", screen.getWordAtLocation(1, 1, offset));
        assertEquals(-1, offset[0]);
        assertNull(screen.getHyperlinkAt(1, 1));
    }

    public void testActiveHyperlinkSurvivesClearTranscript() {
        withTerminalSized(12, 3);
        enterString("\033]8;;https://example.org/active\007\033[3JA");
        assertEquals("https://example.org/active", mTerminal.getScreen().getHyperlinkAt(0, 0));
    }

    public void testReflowKeepsLinksWhoseOldRowsHaveNotYetBeenCopied() {
        mTerminal = new TerminalEmulator(mOutput, 80, 3, 10, 20, 100, null);
        StringBuilder data = new StringBuilder();
        for (int i = 0; i < HyperlinkTable.MAX_HYPERLINKS; i++) {
            data.append("\033]8;;https://example.org/").append(i).append('\007').append('X');
        }
        data.append("\033]8;;\007");
        enterString(data.toString());
        assertTrue(mTerminal.getScreen().collectHyperlinks().contains("https://example.org/1023"));
        mTerminal.resize(2, 3, 10, 20);
        assertTrue("Last hyperlink must remain live after reflow",
            mTerminal.getScreen().collectHyperlinks().contains("https://example.org/1023"));
    }

    public void testHyperlinkEvictionDoesNotReuseIdsOrScanFullHistory() throws Exception {
        final int totalRows = 20000;
        final int cols = 80;
        TerminalBuffer buffer = new TerminalBuffer(cols, totalRows, 24);
        int[] ids = new int[HyperlinkTable.MAX_HYPERLINKS];
        for (int i = 0; i < ids.length; i++) {
            ids[i] = buffer.registerHyperlink("https://example.org/" + i);
        }
        for (int i = 0; i < totalRows; i++) {
            TerminalRow row = buffer.allocateFullLineIfNecessary(i);
            row.mHyperlinkIds = new int[cols];
            java.util.Arrays.fill(row.mHyperlinkIds, ids[i % ids.length]);
        }
        java.lang.reflect.Field historyField = TerminalBuffer.class.getDeclaredField("mActiveTranscriptRows");
        historyField.setAccessible(true);
        historyField.setInt(buffer, totalRows - 24);

        // Registering 64 brand-new links when the table is full must stay O(1) without scanning all 20k rows.
        long startNs = System.nanoTime();
        for (int i = 0; i < 64; i++) {
            int newId = buffer.registerHyperlink("https://fresh.example/" + i);
            assertTrue(newId > ids[ids.length - 1]);
        }
        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
        assertTrue("Full-table eviction took too long (" + elapsedMs + "ms), expected O(1)", elapsedMs < 200L);

        // Evicted cells retain their old monotonic ID and safely resolve to null instead of aliasing new links.
        assertNull(buffer.getHyperlinkAt(0, 0));
        // internalRow 64 maps to externalRow (64 - totalRows) since mScreenFirstRow == 0.
        assertEquals("https://example.org/64", buffer.getHyperlinkAt(0, 64 - totalRows));
    }

    public void testHyperlinkIdCompactionHandles31BitExhaustion() throws Exception {
        withTerminalSized(12, 3);
        enterString("\033]8;;https://example.org/kept\007K\033]8;;\007");
        enterString("\033]8;;https://example.org/open\007");

        TerminalBuffer screen = mTerminal.getScreen();
        java.lang.reflect.Field tableField = TerminalBuffer.class.getDeclaredField("mHyperlinkTable");
        tableField.setAccessible(true);
        HyperlinkTable table = (HyperlinkTable) tableField.get(screen);
        java.lang.reflect.Field nextIdField = HyperlinkTable.class.getDeclaredField("mNextId");
        nextIdField.setAccessible(true);
        nextIdField.setInt(table, Integer.MAX_VALUE);

        // Trigger compaction via registering a new link while keeping existing cell & open link intact.
        int postCompactId = screen.registerHyperlink("https://example.org/after");
        assertTrue(postCompactId > 0 && postCompactId < 10);
        assertEquals("https://example.org/kept", screen.getHyperlinkAt(0, 0));

        // Write a character under the previously open active link to confirm its ID was remapped too.
        enterString("O");
        assertEquals("https://example.org/open", screen.getHyperlinkAt(1, 0));
    }

    public void testHyperlinkIdCompactionHandlesEmptyTableAt31BitExhaustion() throws Exception {
        withTerminalSized(12, 3);
        enterString("\033]8;;https://example.org/old\007X\033]8;;\007");

        TerminalBuffer screen = mTerminal.getScreen();
        java.lang.reflect.Field tableField = TerminalBuffer.class.getDeclaredField("mHyperlinkTable");
        tableField.setAccessible(true);
        HyperlinkTable table = (HyperlinkTable) tableField.get(screen);
        java.lang.reflect.Field nextIdField = HyperlinkTable.class.getDeclaredField("mNextId");
        nextIdField.setAccessible(true);

        // Emulate an empty table whose monotonic counter reached Integer.MAX_VALUE while row 0
        // still retains an evicted numeric ID (1) from before clearHyperlinks().
        screen.clearHyperlinks();
        nextIdField.setInt(table, Integer.MAX_VALUE);

        // Registering a new link must compact/reset mNextId to 1 and clear stale cell IDs so the
        // old cell at (0, 0) cannot alias the newly registered URI.
        int freshId = screen.registerHyperlink("https://example.org/fresh");
        assertEquals(1, freshId);
        assertNull(screen.getHyperlinkAt(0, 0));

        // Direct HyperlinkTable.register() at exhaustion must NOT evict a live entry before returning -1.
        HyperlinkTable direct = new HyperlinkTable();
        for (int i = 0; i < HyperlinkTable.MAX_HYPERLINKS; i++) {
            assertTrue(direct.register("https://direct.example/" + i, 0) > 0);
        }
        nextIdField.setInt(direct, Integer.MAX_VALUE);
        assertEquals(-1, direct.register("https://direct.example/overflow", 0));
        assertEquals(HyperlinkTable.MAX_HYPERLINKS, direct.size());
    }

    public void testOsc7WorkingDirectoryParsingAndSshSafety() {
        withTerminalSized(10, 4);
        assertNull(mTerminal.getWorkingDirectory());

        // Local empty host and localhost with UTF-8 percent encoding + literal '+'
        enterString("\033]7;file:///data/data/com.termux/files/home/%E4%B8%AD%E6%96%87%20dir/c++\007");
        assertEquals("/data/data/com.termux/files/home/中文 dir/c++", mTerminal.getWorkingDirectory());

        enterString("\033]7;kitty-shell-cwd://localhost/sdcard/Download\033\\");
        assertEquals("/sdcard/Download", mTerminal.getWorkingDirectory());

        // Matching explicit local hostname succeeds; remote SSH hostname is rejected and clears stale local OSC 7
        assertEquals("/tmp/work",
            TerminalEmulator.parseOsc7WorkingDirectory("file://pixel-9/tmp/work", "pixel-9"));
        assertNull(
            TerminalEmulator.parseOsc7WorkingDirectory("file://prod-server/var/log", "pixel-9"));

        enterString("\033]7;file://remote-ssh-host/etc\007");
        assertNull(mTerminal.getWorkingDirectory());
    }

    public void testRisClearsVisibleCommandMarkersAndHyperlinkTableButDecstrDoesNot() {
        withTerminalSized(8, 3).enterString("\033]133;C\007\033]8;;https://example.org/result\007old\033]133;D\007");
        TerminalBuffer screen = mTerminal.getScreen();
        int oldLinkId = screen.getRow(0).getHyperlinkId(0);
        assertTrue(oldLinkId > 0);
        enterString("\033[!p");
        assertTrue(screen.hasSemanticCommandOutput());
        assertEquals("old", screen.getLastCommandOutput());
        assertEquals("https://example.org/result", screen.getHyperlinkAt(0, 0));

        enterString("\033cXYZ");
        assertFalse(screen.hasSemanticCommandOutput());
        assertNull(screen.getLastCommandOutput());
        assertNull(screen.getRow(0).mSemanticMarkers);
        assertNull(screen.getRow(0).mHyperlinkIds);
        assertEquals(0, screen.getActiveHyperlinkId());
        // A stale cell ID cannot resolve a URI after RIS, even on a formerly visible row.
        screen.getRow(0).setHyperlinkId(0, oldLinkId);
        assertNull(screen.getHyperlinkAt(0, 0));
    }

    public void testEraseDisplayDoesNotResetCommandMarkers() {
        withTerminalSized(8, 3).enterString("\033]133;C\007old\033]133;D\007\033[2J\033[HXYZ");
        assertTrue(mTerminal.getScreen().hasSemanticCommandOutput());
        assertEquals("XYZ", mTerminal.getScreen().getLastCommandOutput());
    }

    public void testOsc133PromptNavigationAndCommandOutputExtraction() {
        withTerminalSized(10, 4);
        // Command 1 (will scroll into transcript):
        enterString("\033]133;A\007$ \033]133;B\007echo 1\r\n");
        enterString("\033]133;C\007first\r\n");
        // Command 2 (multi-line + wrapped line):
        enterString("\033]133;D;0\007\033]133;A\007$ \033]133;B\007cmd2\r\n");
        enterString("\033]133;C\0070123456789ABCDEF\r\nline2\r\n");
        // Next prompt waiting for input:
        enterString("\033]133;D;0\007\033]133;A\007$ ");

        // Extract last command output: wrapped line joined + newline + second line, excluding prompts!
        assertTrue(mTerminal.getScreen().hasSemanticCommandOutput());
        assertEquals("0123456789ABCDEF\nline2", mTerminal.getScreen().getLastCommandOutput());

        // Prompt navigation across screen & scrollback:
        Integer prev1 = mTerminal.getScreen().findPromptRow(3, true);
        assertNotNull(prev1);
        Integer prev2 = mTerminal.getScreen().findPromptRow(prev1, true);
        assertNotNull(prev2);
        assertTrue(prev2 < prev1);
        assertEquals(prev1, mTerminal.getScreen().findPromptRow(prev2, false));

        // Zero-output command (e.g. `true`):
        enterString("\033]133;B\007true\r\n\033]133;C\007\033]133;D;0\007\033]133;A\007$ ");
        assertEquals("", mTerminal.getScreen().getLastCommandOutput());
    }

    public void testCommandOutputWithoutFinalNewlineIsNotEmpty() {
        withTerminalSized(30, 4);
        enterString("\033]133;A\007$ \033]133;B\007printf hello\r\n");
        enterString("\033]133;C\007hello\033]133;D;0\007\033]133;A\007$ ");
        assertEquals("hello", mTerminal.getScreen().getLastCommandOutput());
    }

    public void testMultilineOutputWithoutFinalNewlinePreservesLastLineAndExcludesPrompt() {
        withTerminalSized(30, 5);
        enterString("\033]133;A\007$ \033]133;B\007printf\r\n");
        enterString("\033]133;C\007line1\r\nhello\033]133;D;0\007\033]133;A\007$ ");
        assertEquals("line1\nhello", mTerminal.getScreen().getLastCommandOutput());
    }

    public void testOutputFillingExactTerminalWidthWithoutNewlineIsNotTruncated() {
        withTerminalSized(10, 4);
        enterString("\033]133;A\007$ \033]133;B\007cmd\r\n");
        // Writing 10 chars fills columns 0..9 and sets mAboutToAutoWrap=true before OSC 133;D arrives.
        enterString("\033]133;C\0070123456789\033]133;D;0\007\033]133;A\007$ ");
        assertEquals("0123456789", mTerminal.getScreen().getLastCommandOutput());
    }

    public void testInlineOsc133CAtEndOfCommandLineHandlesOutputAndEmptyOutput() {
        withTerminalSized(20, 5);
        // Shell emits 133;C at the end of the command line before CRLF:
        enterString("\033]133;A\007$ \033]133;B\007echo hi\033]133;C\007\r\nhi\r\n\033]133;D;0\007\033]133;A\007$ ");
        assertEquals("hi", mTerminal.getScreen().getLastCommandOutput());

        // Same placement with zero output:
        enterString("\033]133;B\007true\033]133;C\007\r\n\033]133;D;0\007\033]133;A\007$ ");
        assertEquals("", mTerminal.getScreen().getLastCommandOutput());
    }

    public void testOsc133ColumnBoundariesSurviveReflow() {
        withTerminalSized(30, 6);
        enterString("\033]133;A\007$ \033]133;B\007printf hello\r\n");
        enterString("\033]133;C\007hello\033]133;D;0\007\033]133;A\007$ ");
        assertEquals("hello", mTerminal.getScreen().getLastCommandOutput());

        // Reflow narrower than "hello$ " (4 columns -> "hell" + "o$ ") and verify boundaries stay exact.
        resize(4, 10);
        assertEquals("hello", mTerminal.getScreen().getLastCommandOutput());
    }

    public void testOsc133LeadingBlankLineIsPreservedWhenCStartsAtColumnZero() {
        withTerminalSized(20, 6);
        enterString("\033]133;A\007$ \033]133;B\007printf '\\nhello\\n'\r\n");
        enterString("\033]133;C\007\r\nhello\r\n\033]133;D;0\007\033]133;A\007$ ");
        assertEquals("\nhello", mTerminal.getScreen().getLastCommandOutput());
    }

    public void testOsc133PreservesInitialPromptAndCarriageReturnOrderAcrossReflow() {
        // 1. Multiple prompts on the same row preserve initial prompt anchor across narrowing reflow.
        withTerminalSized(30, 6);
        enterString("\033]133;A\007$ \033]133;B\007printf ok\033]133;C\007ok\033]133;D;0\007\033]133;A\007$ ");
        assertEquals("ok", mTerminal.getScreen().getLastCommandOutput());
        resize(10, 10);
        assertEquals("ok", mTerminal.getScreen().getLastCommandOutput());
        assertTrue((mTerminal.getScreen().getSemanticFlags(0) & TerminalRow.SEMANTIC_PROMPT_START) != 0);

        // 2. Carriage return moving D/A to the left of C on the same row survives reflow without
        // turning the finished command back into a running command.
        withTerminalSized(20, 4);
        enterString("\033]133;A\007$ \033]133;B\007cmd\033]133;C\007\rx\033]133;D;0\007\033]133;A\007$ ");
        assertEquals("", mTerminal.getScreen().getLastCommandOutput());
        resize(12, 6);
        assertEquals("", mTerminal.getScreen().getLastCommandOutput());
    }

    public void testOsc133DelayedWrapHonorsDecslrmRightMargin() {
        withTerminalSized(12, 4);
        // Enable DECLRMM (?69h), set margins to 1-based cols 1..5 (mRightMargin = 5), and put text right of margin.
        enterString("\033[1;7HRIGHT\033[?69h\033[1;5s\033[1;1H");
        enterString("\033]133;C\007abcde\033]133;D;0\007");
        assertEquals("abcde", mTerminal.getScreen().getLastCommandOutput());
    }

    public void testOsc1337ReportCellSizeFixedPrefix() {
        withTerminalSized(10, 4);
        mTerminal.resize(10, 4, 18, 36);
        enterString("\033]1337;ReportCellSize\007");
        assertEquals("\033]1337;ReportCellSize=36;18\007", mOutput.getOutputAndClear());
    }
}
