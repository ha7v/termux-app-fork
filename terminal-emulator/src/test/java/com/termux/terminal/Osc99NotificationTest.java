package com.termux.terminal;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/** Protocol tests enter real escape sequences, including fragmented UTF-8 and Base64 input. */
public class Osc99NotificationTest extends TerminalTestCase {
    private final List<TerminalNotification> notifications = new ArrayList<>();
    private final List<String> closed = new ArrayList<>();

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        mOutput = new MockTerminalOutput() {
            @Override public void onNotification(TerminalNotification notification) { notifications.add(notification); }
            @Override public void onNotificationClosed(String id) { closed.add(id); }
        };
        withTerminalSized(20, 4);
    }

    private void osc(String data) { enterString("\033]99;" + data + "\033\\"); }
    private TerminalNotification last() { return notifications.get(notifications.size() - 1); }
    private static String base64(String text) {
        return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    public void testOfficialSimpleAndTitleBodyExamples() {
        osc(";Hello world");
        assertEquals("Hello world", last().getTitle());
        assertNull(last().getId());
        assertNull(last().getBody());
        osc("i=task:d=0;Agent 完成");
        assertEquals(1, notifications.size());
        osc("i=task:p=body;测试通过");
        assertEquals("task", last().getId());
        assertEquals("Agent 完成", last().getTitle());
        assertEquals("测试通过", last().getBody());
    }

    public void testBodyOnlyPromotionAndEmptyNotifications() {
        osc("p=body;Only body");
        assertEquals("Only body", last().getTitle());
        assertNull(last().getBody());
        osc(";   ");
        osc("i=empty:d=0;");
        osc("i=empty:p=body;");
        assertEquals(1, notifications.size());
    }

    public void testInterleavedIdentifiersAndRepeatedFields() {
        osc("i=a:d=0;Build ");
        osc("i=b;Other");
        osc("i=a:d=0;complete");
        osc("i=a:p=body:d=0;One ");
        osc("i=a:p=body;two");
        assertEquals(2, notifications.size());
        assertEquals("Build complete", last().getTitle());
        assertEquals("One two", last().getBody());
    }

    public void testMetadataSurvivesChunksAndActionsCanBeRemoved() {
        osc("i=task:d=0:a=-focus,report:o=invisible:s=" + base64("silent") + ";Done");
        osc("i=task:p=body;details");
        assertFalse(last().isFocusOnActivate());
        assertTrue(last().isReportOnActivate());
        assertTrue(last().isSilent());
        assertEquals(TerminalNotification.Occasion.INVISIBLE, last().getOccasion());
        assertEquals("\033]99;i=task;\033\\", last().getActivationReport());
        osc("a=report,-report,-focus,focus;oops");
        assertFalse(last().isReportOnActivate());
        assertTrue(last().isFocusOnActivate());
    }

    public void testEncodedStreamMayBeSplitAtEveryBoundary() {
        String raw = "A中文;正文 😀 with newline\nnext";
        String encoded = base64(raw);
        for (int split = 1; split < encoded.length(); split++) {
            osc("i=split:e=1:d=0;" + encoded.substring(0, split));
            osc("i=split:e=1;" + encoded.substring(split));
            assertEquals("split=" + split, raw, last().getTitle());
        }
    }

    public void testIndependentlyEncodedChunksAndMissingPadding() {
        osc("i=padded:e=1:d=0;" + base64("你"));
        osc("i=padded:e=1:d=0;" + base64("好a"));
        osc("i=padded:e=1;" + base64("b"));
        assertEquals("你好ab", last().getTitle());
        osc("e=1;" + base64("hello").replace("=", ""));
        assertEquals("hello", last().getTitle());
    }

    public void testTransportCanSplitEveryByteAndUseBellTerminator() {
        byte[] bytes = "\033]99;;Agent 完成\007".getBytes(StandardCharsets.UTF_8);
        for (byte value : bytes) mTerminal.append(new byte[]{value}, 1);
        assertEquals("Agent 完成", last().getTitle());
        assertEquals(0, mOutput.bellsRung);
    }

    public void testMalformedEncodedNotificationIsDiscardedUntilDone() {
        osc("i=bad:e=1:d=0;????");
        osc("i=bad;tail");
        osc("i=bad;e=1");
        assertEquals(1, notifications.size());
        assertEquals("e=1", last().getTitle());
        osc("e=1;Y");
        assertEquals(1, notifications.size());
    }

    public void testQueryHasExactCapabilitySyntaxAndDoesNotFinishPendingMessage() {
        osc("i=a:d=0;title");
        osc("i=a:p=?;");
        assertEquals("\033]99;i=a:p=?;p=title,body,close:a=focus,report:o=always,unfocused,invisible:s=system,silent\033\\",
            mOutput.getOutputAndClear());
        osc("i=a:p=body;body");
        assertEquals("title", last().getTitle());
        osc("p=?;");
        assertTrue(mOutput.getOutputAndClear().startsWith("\033]99;i=0:p=?;"));
    }

    public void testInvalidIdsAndMissingSeparatorNeverReplyOrNotify() {
        osc("i=bad id:p=?;");
        osc("i=bad,comma:p=?;");
        osc("i=bad\033x:p=?;");
        osc("i=abc:p=?");
        osc("i=;no id");
        osc("p=icon;unsupported");
        assertEquals("", mOutput.getOutputAndClear());
        assertTrue(notifications.isEmpty());
    }

    public void testCloseRequiresIdAndDropsPendingMessage() {
        osc("p=close;");
        assertTrue(closed.isEmpty());
        osc("i=task:d=0;old");
        osc("i=task:p=close;");
        assertEquals("task", closed.get(0));
        osc("i=task;new");
        assertEquals("new", last().getTitle());
    }

    public void testOversizedMessageDoesNotLeakItsFinalTailAndIdCanBeReused() {
        String chunk = new String(new char[2048]).replace('\0', 'x');
        for (int i = 0; i < 9; i++) osc("i=large:d=0;" + chunk);
        osc("i=large;tail");
        assertTrue(notifications.isEmpty());
        osc("i=large;new");
        assertEquals("new", last().getTitle());
    }

    public void testPendingBudgetIsBoundedAndResetDropsAssemblies() {
        String chunk = new String(new char[2048]).replace('\0', 'x');
        for (int i = 0; i < 40; i++) osc("i=n" + i + ":d=0;" + chunk);
        osc("i=n39:p=body;end");
        assertEquals(chunk, last().getTitle());
        osc("i=reset:d=0;old");
        mTerminal.reset();
        osc("i=reset;new");
        assertEquals("new", last().getTitle());
    }

    public void testTotalBudgetDiscardDoesNotDisplayAnEvictedMessagesTail() {
        String chunk = new String(new char[2048]).replace('\0', 'x');
        for (int id = 0; id < 5; id++)
            for (int part = 0; part < 8; part++) osc("i=budget" + id + ":d=0;" + chunk);
        osc("i=budget0;tail");
        assertTrue(notifications.isEmpty());
        osc("i=budget4;");
        assertEquals(1, notifications.size());
    }

    public void testAnonymousNotificationsStayAnonymousAndUseZeroOnlyForReports() {
        osc(";first");
        osc(";second");
        assertEquals(2, notifications.size());
        assertNull(last().getId());
        assertEquals("\033]99;i=0;\033\\", last().getActivationReport());
    }

    public void testSingleChunkBase64UpToDecodedLimitIsNotTruncatedByOscBuffer() {
        String large = new String(new char[15 * 1024]).replace('\0', 'a');
        osc("e=1;" + base64(large));
        assertEquals(1, notifications.size());
        assertEquals(large, last().getTitle());
    }
}
