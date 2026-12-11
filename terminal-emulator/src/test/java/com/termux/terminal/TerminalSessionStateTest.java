package com.termux.terminal;

import junit.framework.TestCase;

public class TerminalSessionStateTest extends TestCase {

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
