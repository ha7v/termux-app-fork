package com.termux.terminal;

import junit.framework.TestCase;

public class TerminalSessionStateTest extends TestCase {

    public void testExitedSessionStillReflowsWithoutNativePty() {
        TerminalSession session = new TerminalSession("unused", "/", new String[0], new String[0], null, null);
        TerminalEmulator emulator = new TerminalEmulator(new TerminalTestCase.MockTerminalOutput(), 8, 4, 10, 20, 100, null);
        session.mEmulator = emulator;
        byte[] output = "ABCDEFGH".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        emulator.append(output, output.length);

        // There is no native library on the host: any JNI resize or close of fd -1 fails this test.
        session.mShellPid = 42;
        session.updateSize(8, 4, 11, 21);
        session.cleanupResources(1);
        assertTrue(session.hasExited());
        session.updateSize(4, 5, 12, 22);
        assertEquals(4, emulator.mColumns);
        assertEquals(5, emulator.mRows);
        assertEquals(12, emulator.getCellWidthPixels());
        assertEquals("ABCD\nEFGH", emulator.getScreen().getTranscriptTextWithoutJoinedLines());
    }

    @SuppressWarnings("deprecation") // The public legacy predicate must keep its old semantics.
    public void testPendingRunningAndExitedAreDistinct() {
        TerminalSession session = new TerminalSession("unused", "/", new String[0], new String[0], null, null);
        assertFalse(session.hasChildProcess());
        assertFalse(session.hasExited());
        assertTrue(session.isRunning());
        session.requestGracefulExit();
        assertFalse(session.isAutoCloseOnExit());

        // No process is started or signalled by this test.
        session.mShellPid = 42;
        assertTrue(session.hasChildProcess());
        assertFalse(session.hasExited());
        assertTrue(session.isRunning());

        session.mShellPid = -1;
        assertFalse(session.hasChildProcess());
        assertTrue(session.hasExited());
        assertFalse(session.isRunning());
    }
}
