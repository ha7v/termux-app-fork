package com.termux.shared.termux.settings.properties;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Pure Java specification and parser for configurable keyboard shortcuts in {@code termux.properties}.
 *
 * <p>Supported syntax:
 * <ul>
 *   <li>Optional {@code +}-separated modifiers: {@code ctrl}/{@code control}, {@code alt}, {@code shift}/{@code shft}
 *       (case-insensitive, surrounding whitespace ignored).</li>
 *   <li>Trigger key: a single Unicode code point (normalized to lowercase with {@link Locale#ROOT})
 *       or a supported {@link SpecialKey} name ({@code up}, {@code down}, {@code left}, {@code right},
 *       {@code pgup}, {@code pgdn}, {@code home}, {@code end}, {@code tab}, {@code enter}, {@code esc},
 *       {@code space}, {@code ins}, {@code del}, {@code bksp}, {@code f1}..{@code f12}, plus common aliases).</li>
 *   <li>Explicit disable tokens: {@code none} or {@code disabled} (returns disabled / {@code null} without error).</li>
 * </ul>
 *
 * <p><b>Self-lockout guardrail:</b> Every shortcut MUST include {@code ctrl} or {@code alt},
 * except function keys {@code F1}..{@code F12} which may be bound bare or with {@code shift} only.
 * Plain typing characters and editing/navigation keys without {@code ctrl}/{@code alt} are rejected.
 */
public final class ShortcutKeySpec {

    public static final int MOD_CTRL = 1;
    public static final int MOD_ALT = 1 << 1;
    public static final int MOD_SHIFT = 1 << 2;

    /**
     * Supported non-character trigger keys. Kept independent of {@code android.view.KeyEvent}
     * so parsing and matching can be unit-tested on a plain JVM.
     */
    public enum SpecialKey {
        UP(false),
        DOWN(false),
        LEFT(false),
        RIGHT(false),
        PGUP(false),
        PGDN(false),
        HOME(false),
        END(false),
        TAB(false),
        ENTER(false),
        ESC(false),
        SPACE(false),
        INS(false),
        DEL(false),
        BKSP(false),
        F1(true),
        F2(true),
        F3(true),
        F4(true),
        F5(true),
        F6(true),
        F7(true),
        F8(true),
        F9(true),
        F10(true),
        F11(true),
        F12(true);

        private final boolean mFunctionKey;

        SpecialKey(boolean functionKey) {
            mFunctionKey = functionKey;
        }

        public boolean isFunctionKey() {
            return mFunctionKey;
        }
    }

    /** Result of parsing a raw property value, distinguishing disabled/empty from syntax or policy errors. */
    public static final class ParseResult {
        @Nullable
        public final ShortcutKeySpec spec;
        @Nullable
        public final String error;

        private ParseResult(@Nullable ShortcutKeySpec spec, @Nullable String error) {
            this.spec = spec;
            this.error = error;
        }

        public static ParseResult ok(@NonNull ShortcutKeySpec spec) {
            return new ParseResult(spec, null);
        }

        public static ParseResult disabled() {
            return new ParseResult(null, null);
        }

        public static ParseResult error(@NonNull String error) {
            return new ParseResult(null, error);
        }

        public boolean isError() {
            return error != null;
        }
    }

    private static final Map<String, SpecialKey> SPECIAL_KEY_NAMES;
    static {
        Map<String, SpecialKey> map = new HashMap<>();
        map.put("up", SpecialKey.UP);
        map.put("down", SpecialKey.DOWN);
        map.put("left", SpecialKey.LEFT);
        map.put("right", SpecialKey.RIGHT);
        map.put("pgup", SpecialKey.PGUP);
        map.put("pageup", SpecialKey.PGUP);
        map.put("page_up", SpecialKey.PGUP);
        map.put("page-up", SpecialKey.PGUP);
        map.put("pgdn", SpecialKey.PGDN);
        map.put("pagedown", SpecialKey.PGDN);
        map.put("page_down", SpecialKey.PGDN);
        map.put("page-down", SpecialKey.PGDN);
        map.put("home", SpecialKey.HOME);
        map.put("end", SpecialKey.END);
        map.put("tab", SpecialKey.TAB);
        map.put("enter", SpecialKey.ENTER);
        map.put("return", SpecialKey.ENTER);
        map.put("esc", SpecialKey.ESC);
        map.put("escape", SpecialKey.ESC);
        map.put("space", SpecialKey.SPACE);
        map.put("ins", SpecialKey.INS);
        map.put("insert", SpecialKey.INS);
        map.put("del", SpecialKey.DEL);
        map.put("delete", SpecialKey.DEL);
        map.put("bksp", SpecialKey.BKSP);
        map.put("backspace", SpecialKey.BKSP);
        map.put("f1", SpecialKey.F1);
        map.put("f2", SpecialKey.F2);
        map.put("f3", SpecialKey.F3);
        map.put("f4", SpecialKey.F4);
        map.put("f5", SpecialKey.F5);
        map.put("f6", SpecialKey.F6);
        map.put("f7", SpecialKey.F7);
        map.put("f8", SpecialKey.F8);
        map.put("f9", SpecialKey.F9);
        map.put("f10", SpecialKey.F10);
        map.put("f11", SpecialKey.F11);
        map.put("f12", SpecialKey.F12);
        SPECIAL_KEY_NAMES = Collections.unmodifiableMap(map);
    }

    public final int modifiers;
    /** Lowercase Unicode code point for character triggers, or {@code 0} when {@link #specialKey} is set. */
    public final int codePoint;
    /** Special key trigger, or {@code null} when {@link #codePoint} is set. */
    @Nullable
    public final SpecialKey specialKey;

    private ShortcutKeySpec(int modifiers, int codePoint, @Nullable SpecialKey specialKey) {
        this.modifiers = modifiers;
        this.codePoint = codePoint;
        this.specialKey = specialKey;
    }

    public static ShortcutKeySpec ofCodePoint(int modifiers, int codePoint) {
        int normalized = normalizeCodePoint(codePoint);
        if ((modifiers & (MOD_CTRL | MOD_ALT)) == 0) {
            throw new IllegalArgumentException("Character shortcut requires Ctrl or Alt modifier");
        }
        return new ShortcutKeySpec(modifiers & (MOD_CTRL | MOD_ALT | MOD_SHIFT), normalized, null);
    }

    public static ShortcutKeySpec ofSpecialKey(int modifiers, @NonNull SpecialKey specialKey) {
        if ((modifiers & (MOD_CTRL | MOD_ALT)) == 0 && !specialKey.isFunctionKey()) {
            throw new IllegalArgumentException("Non-function special key shortcut requires Ctrl or Alt modifier");
        }
        return new ShortcutKeySpec(modifiers & (MOD_CTRL | MOD_ALT | MOD_SHIFT), 0, specialKey);
    }

    public static int modifierMask(boolean ctrl, boolean alt, boolean shift) {
        int mask = 0;
        if (ctrl) mask |= MOD_CTRL;
        if (alt) mask |= MOD_ALT;
        if (shift) mask |= MOD_SHIFT;
        return mask;
    }

    public boolean hasCtrl() {
        return (modifiers & MOD_CTRL) != 0;
    }

    public boolean hasAlt() {
        return (modifiers & MOD_ALT) != 0;
    }

    public boolean hasShift() {
        return (modifiers & MOD_SHIFT) != 0;
    }

    /** Parse a shortcut string, returning {@code null} if blank, disabled, or invalid. */
    @Nullable
    public static ShortcutKeySpec parse(@Nullable String value) {
        return parseWithError(value).spec;
    }

    /**
     * Parse a shortcut string and return a {@link ParseResult} so callers can distinguish
     * blank/{@code none}/{@code disabled} from invalid syntax or rejected self-lockout bindings.
     */
    @NonNull
    public static ParseResult parseWithError(@Nullable String value) {
        if (value == null) return ParseResult.disabled();
        String trimmed = value.trim();
        if (trimmed.isEmpty()) return ParseResult.disabled();

        String lowerFull = trimmed.toLowerCase(Locale.ROOT);
        if ("none".equals(lowerFull) || "disabled".equals(lowerFull)) {
            return ParseResult.disabled();
        }

        int modifiers = 0;
        String rest = trimmed;
        while (true) {
            int plusIdx = rest.indexOf('+');
            if (plusIdx < 0) {
                break;
            }
            if (plusIdx == 0) {
                if ("+".equals(rest)) {
                    // Trailing '+' trigger key, e.g. "ctrl++" or "ctrl+alt++".
                    break;
                }
                return ParseResult.error("empty token before '+' in '" + value + "'");
            }

            String token = rest.substring(0, plusIdx).trim();
            String after = rest.substring(plusIdx + 1).trim();
            if (after.isEmpty()) {
                return ParseResult.error("missing trigger key after '+' in '" + value + "'");
            }

            int modBit = parseModifierToken(token.toLowerCase(Locale.ROOT));
            if (modBit == 0) {
                return ParseResult.error("unknown modifier '" + token + "' in '" + value + "'");
            }
            if ((modifiers & modBit) != 0) {
                return ParseResult.error("duplicate modifier '" + token + "' in '" + value + "'");
            }
            modifiers |= modBit;
            rest = after;
        }

        if (rest.isEmpty()) {
            return ParseResult.error("missing trigger key in '" + value + "'");
        }

        String lowerTrigger = rest.toLowerCase(Locale.ROOT);
        if (parseModifierToken(lowerTrigger) != 0) {
            return ParseResult.error("modifier-only shortcut '" + value + "' is not allowed");
        }

        SpecialKey specialKey = SPECIAL_KEY_NAMES.get(lowerTrigger);
        if (specialKey != null) {
            if ((modifiers & (MOD_CTRL | MOD_ALT)) == 0 && !specialKey.isFunctionKey()) {
                return ParseResult.error("shortcut '" + value + "' requires ctrl or alt modifier (only F1-F12 may omit ctrl/alt)");
            }
            return ParseResult.ok(new ShortcutKeySpec(modifiers, 0, specialKey));
        }

        int parsedCodePoint;
        if ("plus".equals(lowerTrigger)) {
            parsedCodePoint = '+';
        } else {
            Integer single = parseSingleCodePoint(rest);
            if (single == null) {
                return ParseResult.error("invalid trigger key '" + rest + "' in '" + value + "'");
            }
            parsedCodePoint = normalizeCodePoint(single);
        }

        if ((modifiers & (MOD_CTRL | MOD_ALT)) == 0) {
            return ParseResult.error("shortcut '" + value + "' requires ctrl or alt modifier (only F1-F12 may omit ctrl/alt)");
        }

        return ParseResult.ok(new ShortcutKeySpec(modifiers, parsedCodePoint, null));
    }

    private static int parseModifierToken(@NonNull String lowerToken) {
        switch (lowerToken) {
            case "ctrl":
            case "control":
                return MOD_CTRL;
            case "alt":
                return MOD_ALT;
            case "shift":
            case "shft":
                return MOD_SHIFT;
            default:
                return 0;
        }
    }

    /**
     * Validate and extract a single Unicode code point from {@code token}, rejecting multi-code-point
     * strings and unpaired UTF-16 surrogates.
     */
    @Nullable
    public static Integer parseSingleCodePoint(@Nullable String token) {
        if (token == null || token.isEmpty() || token.length() > 2) return null;
        char first = token.charAt(0);
        if (Character.isHighSurrogate(first)) {
            if (token.length() != 2 || !Character.isLowSurrogate(token.charAt(1))) {
                return null;
            }
            return Character.toCodePoint(first, token.charAt(1));
        }
        if (Character.isLowSurrogate(first) || token.length() != 1) {
            return null;
        }
        return (int) first;
    }

    /** Locale-independent lowercase normalization matching {@link Locale#ROOT} for ASCII and Unicode. */
    public static int normalizeCodePoint(int codePoint) {
        if (codePoint >= 'A' && codePoint <= 'Z') {
            return codePoint + ('a' - 'A');
        }
        return Character.toLowerCase(codePoint);
    }

    /**
     * Exact match against a hardware/virtual key event using its mapped {@link SpecialKey} (if any)
     * and unmodified base code point.
     */
    public boolean matchesKeyEventExact(@Nullable SpecialKey eventSpecialKey, int unmodifiedCodePoint,
                                        boolean ctrl, boolean alt, boolean shift) {
        if (modifiers != modifierMask(ctrl, alt, shift)) return false;
        if (specialKey != null) {
            return specialKey == eventSpecialKey;
        }
        return unmodifiedCodePoint > 0 && normalizeCodePoint(unmodifiedCodePoint) == codePoint;
    }

    /**
     * Fallback match for keyboard layouts where a non-letter symbol (such as {@code '+'}) requires
     * holding {@code Shift} on the base key (e.g. {@code Shift+=} producing {@code '+'}) when the
     * user bound the symbol without explicitly specifying {@code shift} (e.g. {@code ctrl++} or
     * {@code ctrl+alt++}). Letters and digits never match here so {@code ctrl+n} never matches
     * {@code Ctrl+Shift+N}.
     */
    public boolean matchesKeyEventShiftedSymbol(int unmodifiedCodePoint, int shiftedCodePoint,
                                                boolean ctrl, boolean alt, boolean shift) {
        if (specialKey != null || !shift || hasShift()) return false;
        if (hasCtrl() != ctrl || hasAlt() != alt) return false;
        if (shiftedCodePoint <= 0 || shiftedCodePoint == unmodifiedCodePoint) return false;
        if (Character.isLetterOrDigit(codePoint)) return false;
        return normalizeCodePoint(shiftedCodePoint) == codePoint;
    }

    /**
     * Exact match against a character/code point delivered through {@code onCodePoint} (soft keyboard
     * or extra keys bar).
     */
    public boolean matchesCodePoint(int inputCodePoint, boolean ctrl, boolean alt, boolean shift) {
        if (modifiers != modifierMask(ctrl, alt, shift)) return false;
        if (specialKey != null) {
            return (specialKey == SpecialKey.SPACE && inputCodePoint == ' ')
                || (specialKey == SpecialKey.TAB && inputCodePoint == '\t')
                || (specialKey == SpecialKey.ENTER && (inputCodePoint == '\n' || inputCodePoint == '\r'))
                || (specialKey == SpecialKey.ESC && inputCodePoint == 27);
        }
        return inputCodePoint > 0 && normalizeCodePoint(inputCodePoint) == codePoint;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof ShortcutKeySpec)) return false;
        ShortcutKeySpec that = (ShortcutKeySpec) o;
        return modifiers == that.modifiers
            && codePoint == that.codePoint
            && specialKey == that.specialKey;
    }

    @Override
    public int hashCode() {
        return Objects.hash(modifiers, codePoint, specialKey);
    }

    @NonNull
    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        if (hasCtrl()) sb.append("ctrl+");
        if (hasAlt()) sb.append("alt+");
        if (hasShift()) sb.append("shift+");
        if (specialKey != null) {
            sb.append(specialKey.name().toLowerCase(Locale.ROOT));
        } else {
            sb.appendCodePoint(codePoint);
        }
        return sb.toString();
    }
}
