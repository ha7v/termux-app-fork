package com.termux.terminal;

import com.termux.shared.termux.terminal.TermuxTerminalSessionClientBase;

import java.nio.charset.StandardCharsets;

/** A writable session with a real emulator and output queue, but no native PTY or reader thread. */
public final class TerminalViewTestSession {
    private TerminalViewTestSession() {}

    public static TerminalSession create(int columns, int rows) {
        TerminalSessionClient client = new TermuxTerminalSessionClientBase();
        TerminalSession session = new TerminalSession("/unused", "/", new String[0], new String[0], 100, client);
        session.mShellPid = 424242;
        session.mEmulator = new TerminalEmulator(session, columns, rows, 10, 20, 100, client);
        return session;
    }

    public static String drain(TerminalSession session) {
        byte[] bytes = new byte[4096];
        int count = session.mTerminalToProcessIOQueue.read(bytes, false);
        return new String(bytes, 0, count, StandardCharsets.UTF_8);
    }
}
