package com.termux.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import android.app.Application;

import com.termux.shared.settings.properties.SharedProperties;
import com.termux.shared.termux.settings.properties.TermuxPropertyConstants;
import com.termux.shared.termux.settings.properties.TermuxSharedProperties;
import com.termux.terminal.TerminalEmulator;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.Locale;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class, sdk = 28)
public class PropertyLocaleTest {
    private Locale previousLocale;

    @Before
    public void useTurkishLocale() {
        previousLocale = Locale.getDefault();
        Locale.setDefault(new Locale("tr", "TR"));
    }

    @After
    public void restoreLocale() {
        Locale.setDefault(previousLocale);
    }

    @Test
    public void propertyTokensUseTheSameCaseRulesInEverySystemLanguage() {
        assertEquals("show/hide", SharedProperties.toLowerCase("SHOW/HIDE"));
        assertNull(SharedProperties.toLowerCase(null));
        assertEquals(TerminalEmulator.TERMINAL_CURSOR_STYLE_UNDERLINE,
            TermuxSharedProperties.getTerminalCursorStyleInternalPropertyValueFromValue("UNDERLINE"));
        assertEquals(TermuxPropertyConstants.IVALUE_SOFT_KEYBOARD_TOGGLE_BEHAVIOUR_SHOW_HIDE,
            TermuxSharedProperties.getSoftKeyboardToggleBehaviourInternalPropertyValueFromValue("SHOW/HIDE"));
        assertEquals(TermuxPropertyConstants.DEFAULT_IVALUE_TERMINAL_CURSOR_STYLE,
            TermuxSharedProperties.getTerminalCursorStyleInternalPropertyValueFromValue("unknown"));
    }

    @Test
    public void uppercaseSessionShortcutStillMapsToAsciiI() {
        String key = TermuxPropertyConstants.KEY_SHORTCUT_CREATE_SESSION;
        assertEquals(Integer.valueOf('i'), TermuxSharedProperties.getCodePointForSessionShortcuts(key, " Ctrl + I "));
        assertEquals(Integer.valueOf('i'), TermuxSharedProperties.getCodePointForSessionShortcuts(key, "ctrl+i"));
        assertEquals(Integer.valueOf('+'), TermuxSharedProperties.getCodePointForSessionShortcuts(key, "ctrl++"));
        // Valid UTF-16 high+low surrogate pair (U+1F600) must decode to its supplementary code point.
        assertEquals(Integer.valueOf(0x1F600), TermuxSharedProperties.getCodePointForSessionShortcuts(key, "ctrl+\uD83D\uDE00"));
        // Reversed or unpaired surrogates and multi-character triggers must be rejected.
        assertNull(TermuxSharedProperties.getCodePointForSessionShortcuts(key, "ctrl+\uDE00\uD83D"));
        assertNull(TermuxSharedProperties.getCodePointForSessionShortcuts(key, "ctrl+\uD83D"));
        assertNull(TermuxSharedProperties.getCodePointForSessionShortcuts(key, "ctrl+\uDE00"));
        assertNull(TermuxSharedProperties.getCodePointForSessionShortcuts(key, "ctrl+ab"));
        assertNull(TermuxSharedProperties.getCodePointForSessionShortcuts(key, "Alt+I"));
        assertNull(TermuxSharedProperties.getCodePointForSessionShortcuts(key, null));
    }
}
