package com.termux.shared.termux.settings.properties;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.termux.shared.termux.settings.properties.ShortcutKeySpec.ParseResult;
import com.termux.shared.termux.settings.properties.ShortcutKeySpec.SpecialKey;

import org.junit.Test;

import java.util.Locale;

/**
 * Pure-JVM unit tests for {@link ShortcutKeySpec}: parsing, modifier masks, self-lockout
 * guardrail, UTF-16 surrogate pair handling, locale-independent case folding, and matching.
 */
public class ShortcutKeySpecTest {

    @Test
    public void parsesStandardCharacterAndSpecialKeyShortcuts() {
        ShortcutKeySpec ctrlT = ShortcutKeySpec.parse("ctrl+t");
        assertNotNull(ctrlT);
        assertEquals(ShortcutKeySpec.MOD_CTRL, ctrlT.modifiers);
        assertEquals('t', ctrlT.codePoint);
        assertNull(ctrlT.specialKey);

        ShortcutKeySpec ctrlShiftT = ShortcutKeySpec.parse(" Ctrl + Shift + T ");
        assertNotNull(ctrlShiftT);
        assertEquals(ShortcutKeySpec.MOD_CTRL | ShortcutKeySpec.MOD_SHIFT, ctrlShiftT.modifiers);
        assertEquals('t', ctrlShiftT.codePoint);

        ShortcutKeySpec ctrlAltN = ShortcutKeySpec.parse("CONTROL+ALT+N");
        assertNotNull(ctrlAltN);
        assertEquals(ShortcutKeySpec.MOD_CTRL | ShortcutKeySpec.MOD_ALT, ctrlAltN.modifiers);
        assertEquals('n', ctrlAltN.codePoint);

        ShortcutKeySpec alt1 = ShortcutKeySpec.parse("alt+1");
        assertNotNull(alt1);
        assertEquals(ShortcutKeySpec.MOD_ALT, alt1.modifiers);
        assertEquals('1', alt1.codePoint);

        ShortcutKeySpec ctrlShiftUp = ShortcutKeySpec.parse("ctrl+shift+up");
        assertNotNull(ctrlShiftUp);
        assertEquals(ShortcutKeySpec.MOD_CTRL | ShortcutKeySpec.MOD_SHIFT, ctrlShiftUp.modifiers);
        assertEquals(0, ctrlShiftUp.codePoint);
        assertEquals(SpecialKey.UP, ctrlShiftUp.specialKey);

        ShortcutKeySpec ctrlAltPgdn = ShortcutKeySpec.parse("ctrl+alt+page-down");
        assertNotNull(ctrlAltPgdn);
        assertEquals(SpecialKey.PGDN, ctrlAltPgdn.specialKey);

        ShortcutKeySpec ctrlPlus = ShortcutKeySpec.parse("ctrl++");
        assertNotNull(ctrlPlus);
        assertEquals(ShortcutKeySpec.MOD_CTRL, ctrlPlus.modifiers);
        assertEquals('+', ctrlPlus.codePoint);

        ShortcutKeySpec ctrlAltPlus = ShortcutKeySpec.parse("ctrl + alt + +");
        assertNotNull(ctrlAltPlus);
        assertEquals(ShortcutKeySpec.MOD_CTRL | ShortcutKeySpec.MOD_ALT, ctrlAltPlus.modifiers);
        assertEquals('+', ctrlAltPlus.codePoint);

        ShortcutKeySpec ctrlPlusWord = ShortcutKeySpec.parse("ctrl+plus");
        assertEquals(ctrlPlus, ctrlPlusWord);

        // Canonical toString() round-trip fidelity for every valid form.
        ShortcutKeySpec[] specs = {ctrlT, ctrlShiftT, ctrlAltN, alt1, ctrlShiftUp, ctrlAltPgdn, ctrlPlus, ctrlAltPlus};
        for (ShortcutKeySpec spec : specs) {
            assertEquals(spec, ShortcutKeySpec.parse(spec.toString()));
        }
    }

    @Test
    public void allowsBareAndShiftOnlyFunctionKeysF1ThroughF12() {
        for (int i = 1; i <= 12; i++) {
            ParseResult bare = ShortcutKeySpec.parseWithError("f" + i);
            assertFalse("F" + i + " should be allowed bare", bare.isError());
            assertNotNull(bare.spec);
            assertEquals(0, bare.spec.modifiers);
            assertEquals(SpecialKey.valueOf("F" + i), bare.spec.specialKey);

            ParseResult shifted = ShortcutKeySpec.parseWithError("SHIFT+F" + i);
            assertFalse("Shift+F" + i + " should be allowed", shifted.isError());
            assertNotNull(shifted.spec);
            assertEquals(ShortcutKeySpec.MOD_SHIFT, shifted.spec.modifiers);
            assertEquals(SpecialKey.valueOf("F" + i), shifted.spec.specialKey);
        }
    }

    @Test
    public void explicitDisableAndBlankReturnNullWithoutError() {
        String[] disabledInputs = {null, "", "   ", "none", "NONE", " disabled ", "Disabled"};
        for (String input : disabledInputs) {
            ParseResult result = ShortcutKeySpec.parseWithError(input);
            assertFalse("Input '" + input + "' should not be an error", result.isError());
            assertNull(result.spec);
        }
    }

    @Test
    public void selfLockoutGuardrailRejectsUnmodifiedAndShiftOnlyNonFunctionKeys() {
        String[] lockedOutInputs = {
            "c", "C", "shift+c", "1", "+", "shift++",
            "enter", "shift+enter", "up", "down", "left", "right", "shift+up",
            "pgup", "pgdn", "home", "end", "tab", "shift+tab",
            "esc", "space", "ins", "del", "bksp"
        };
        for (String input : lockedOutInputs) {
            ParseResult result = ShortcutKeySpec.parseWithError(input);
            assertTrue("Guardrail must reject '" + input + "'", result.isError());
            assertNull(result.spec);
        }
    }

    @Test
    public void rejectsMalformedSyntaxAndInvalidSurrogates() {
        String[] invalidInputs = {
            "ctrl", "alt", "shift", "ctrl+alt",
            "ctrl+", "ctrl+shift+", "+a", "++a", "ctrl+++",
            "ctrl+ctrl+t", "meta+t", "ctrl+ab", "ctrl+f13",
            "ctrl+\uD83D",           // unpaired high surrogate
            "ctrl+\uDE00",           // unpaired low surrogate
            "ctrl+\uDE00\uD83D"      // reversed surrogate pair
        };
        for (String input : invalidInputs) {
            ParseResult result = ShortcutKeySpec.parseWithError(input);
            assertTrue("Syntax error expected for '" + input + "'", result.isError());
            assertNull(result.spec);
        }
    }

    @Test
    public void acceptsValidUtf16SurrogatePairAndTurkishLocaleCaseFolding() {
        String emoji = "\uD83D\uDE00";
        ParseResult emojiRes = ShortcutKeySpec.parseWithError("ctrl+" + emoji);
        assertFalse(emojiRes.isError());
        assertNotNull(emojiRes.spec);
        assertEquals(0x1F600, emojiRes.spec.codePoint);

        Locale previous = Locale.getDefault();
        try {
            Locale.setDefault(new Locale("tr", "TR"));
            ShortcutKeySpec spec = ShortcutKeySpec.parse("CTRL+I");
            assertNotNull(spec);
            assertEquals('i', spec.codePoint);
            assertTrue(spec.matchesCodePoint('I', true, false, false));
            assertTrue(spec.matchesCodePoint('i', true, false, false));
        } finally {
            Locale.setDefault(previous);
        }
    }

    @Test
    public void exactModifierMaskIsolationAndShiftedSymbolCompatibility() {
        ShortcutKeySpec ctrlN = ShortcutKeySpec.parse("ctrl+n");
        assertNotNull(ctrlN);
        assertTrue(ctrlN.matchesKeyEventExact(null, 'n', true, false, false));
        assertFalse(ctrlN.matchesKeyEventExact(null, 'n', true, true, false));
        assertFalse(ctrlN.matchesKeyEventExact(null, 'n', true, false, true));
        assertFalse(ctrlN.matchesKeyEventExact(null, 'n', false, false, false));
        // Letters must never match via shifted-symbol fallback.
        assertFalse(ctrlN.matchesKeyEventShiftedSymbol('n', 'N', true, false, true));

        ShortcutKeySpec ctrl1 = ShortcutKeySpec.parse("ctrl+1");
        assertNotNull(ctrl1);
        assertFalse(ctrl1.matchesKeyEventShiftedSymbol('1', '!', true, false, true));

        // '+' on US keyboard requires Shift+=, so ctrl++ and ctrl+alt++ match via shifted symbol fallback.
        ShortcutKeySpec ctrlAltPlus = ShortcutKeySpec.parse("ctrl+alt++");
        assertNotNull(ctrlAltPlus);
        assertTrue(ctrlAltPlus.matchesKeyEventExact(null, '+', true, true, false));
        assertTrue(ctrlAltPlus.matchesKeyEventShiftedSymbol('=', '+', true, true, true));
        assertFalse(ctrlAltPlus.matchesKeyEventShiftedSymbol('=', '+', true, false, true));

        // Space/Tab/Enter/Esc special keys also match onCodePoint equivalents.
        ShortcutKeySpec ctrlSpace = ShortcutKeySpec.parse("ctrl+space");
        assertNotNull(ctrlSpace);
        assertTrue(ctrlSpace.matchesCodePoint(' ', true, false, false));
        assertFalse(ctrlSpace.matchesCodePoint(' ', true, false, true));
    }
}
