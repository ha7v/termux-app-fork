package com.termux.app.terminal.io;

import androidx.annotation.NonNull;

import com.termux.shared.termux.settings.properties.ShortcutKeySpec;

public class KeyboardShortcut {

    public final int codePoint;
    @NonNull
    public final ShortcutKeySpec keySpec;
    public final int shortcutAction;

    public KeyboardShortcut(int codePoint, int shortcutAction) {
        this(ShortcutKeySpec.ofCodePoint(ShortcutKeySpec.MOD_CTRL, codePoint), shortcutAction);
    }

    public KeyboardShortcut(@NonNull ShortcutKeySpec keySpec, int shortcutAction) {
        this.keySpec = keySpec;
        this.codePoint = keySpec.codePoint;
        this.shortcutAction = shortcutAction;
    }

}
