package com.termux.terminal;

import java.nio.charset.StandardCharsets;

/** A client which receives callbacks from events triggered by feeding input to a {@link TerminalEmulator}. */
public abstract class TerminalOutput {

    /** Write a string using the UTF-8 encoding to the terminal client. */
    public final void write(String data) {
        if (data == null) return;
        byte[] bytes = data.getBytes(StandardCharsets.UTF_8);
        write(bytes, 0, bytes.length);
    }

    /** Write bytes to the terminal client. */
    public abstract void write(byte[] data, int offset, int count);

    /** Protocol replies and mouse reports go to the same PTY, but are not keyboard input. */
    final boolean writeRaw(String data) {
        if (data == null || data.isEmpty()) return false;
        byte[] bytes = data.getBytes(StandardCharsets.UTF_8);
        return writeRaw(bytes, 0, bytes.length);
    }

    boolean writeRaw(byte[] data, int offset, int count) {
        write(data, offset, count);
        return true;
    }

    /** Notify the terminal client that the terminal title has changed. */
    public abstract void titleChanged(String oldTitle, String newTitle);

    /** Notify the terminal client that text should be copied to clipboard. */
    public abstract void onCopyTextToClipboard(String text);

    /** Notify the terminal client that text should be pasted from clipboard. */
    public abstract void onPasteTextFromClipboard();

    /** Notify the terminal client that a bell character (ASCII 7, bell, BEL, \a, ^G)) has been received. */
    public abstract void onBell();

    /** A complete OSC 99 notification, for hosts that support desktop notifications. */
    public void onNotification(TerminalNotification notification) {}

    /** A program requested withdrawal of a previously identified OSC 99 notification. */
    public void onNotificationClosed(String id) {}

    public abstract void onColorsChanged();

}
