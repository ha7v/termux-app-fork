package com.termux.view;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.view.KeyEvent;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;

import com.termux.app.TermuxActivity;
import com.termux.app.terminal.TermuxTerminalViewClient;
import com.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences;
import com.termux.shared.termux.settings.preferences.TermuxPreferenceConstants.TERMUX_APP;
import com.termux.shared.termux.terminal.TermuxTerminalSessionClientBase;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalSession;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;

/**
 * End-to-end regression tests for IME session isolation and full-modifier propagation across
 * {@link TerminalView} and {@link TermuxTerminalViewClient}.
 */
@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class)
public class TerminalViewInputIsolationTest {

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static final class RecordingViewClient extends TermuxTerminalViewClient {
        int pasteRequests;
        boolean latchCtrl;
        boolean latchAlt;
        boolean latchShift;

        RecordingViewClient(TermuxActivity activity) {
            super(activity, null);
        }

        @Override
        public int getKeyboardMode() {
            return KEYBOARD_MODE_IME;
        }

        @Override
        public boolean onKeyDown(int keyCode, KeyEvent event, TerminalSession session) {
            return false;
        }

        @Override
        public void doPaste() {
            pasteRequests++;
        }

        @Override
        public boolean readControlKey() {
            boolean v = latchCtrl;
            latchCtrl = false;
            return v;
        }

        @Override
        public boolean readAltKey() {
            boolean v = latchAlt;
            latchAlt = false;
            return v;
        }

        @Override
        public boolean readShiftKey() {
            boolean v = latchShift;
            latchShift = false;
            return v;
        }
    }

    private static final class Fixture {
        final TermuxActivity activity;
        final TerminalView view;
        final RecordingViewClient client;
        final TermuxTerminalSessionClientBase sessionClient = new TermuxTerminalSessionClientBase();

        Fixture() throws Exception {
            activity = Robolectric.buildActivity(TermuxActivity.class).get();
            view = new TerminalView(activity, null);
            client = new RecordingViewClient(activity);
            view.setTerminalViewClient(client);
            view.setTextSize(20);
            TermuxAppSharedPreferences prefs = TermuxAppSharedPreferences.build(RuntimeEnvironment.getApplication());
            prefs.setCtrlVPasteMode(TERMUX_APP.VALUE_CTRL_V_PASTE_ALWAYS);
            setField(activity, "mPreferences", prefs);
            setField(activity, "mTerminalView", view);
        }

        TerminalSession session() throws Exception {
            TerminalSession session = new TerminalSession("/unused", "/unused", new String[0], new String[0], 100, sessionClient);
            setField(session, "mShellPid", 424242);
            setField(session, "mEmulator", new TerminalEmulator(session, 40, 10, 10, 20, 100, sessionClient));
            return session;
        }

        void attach(TerminalSession session) {
            view.attachSession(session);
            view.mEmulator = session.getEmulator();
        }
    }

    private static String drain(TerminalSession session) throws Exception {
        Field field = TerminalSession.class.getDeclaredField("mTerminalToProcessIOQueue");
        field.setAccessible(true);
        Object queue = field.get(session);
        Method read = queue.getClass().getDeclaredMethod("read", byte[].class, boolean.class);
        read.setAccessible(true);
        byte[] out = new byte[4096];
        int size = (Integer) read.invoke(queue, out, false);
        return new String(out, 0, size, StandardCharsets.UTF_8);
    }

    @Test
    public void composingTextMustNotBeCommittedIntoAnotherSession() throws Exception {
        Fixture f = new Fixture();
        TerminalSession first = f.session();
        TerminalSession second = f.session();
        f.attach(first);
        InputConnection connection = f.view.onCreateInputConnection(new EditorInfo());
        assertTrue(connection.setComposingText("from-first-session", 1));

        f.attach(second);

        assertFalse(connection.finishComposingText());
        assertEquals("", drain(first));
        assertEquals("", drain(second));
    }

    @Test
    public void staleInputConnectionRejectsCommitDeleteKeyAndSwitchBackAba() throws Exception {
        Fixture f = new Fixture();
        TerminalSession first = f.session();
        TerminalSession second = f.session();
        f.attach(first);
        InputConnection stale = f.view.onCreateInputConnection(new EditorInfo());
        assertTrue(stale.setComposingText("draft", 1));

        f.attach(second);

        assertFalse(stale.commitText("late-commit", 1));
        assertFalse(stale.deleteSurroundingText(2, 0));
        assertFalse(stale.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A)));
        assertFalse(stale.setComposingText("more", 1));
        assertFalse(stale.requestCursorUpdates(InputConnection.CURSOR_UPDATE_MONITOR));
        assertEquals("", drain(second));

        // Even after switching back to the original session, the old generation stays invalid.
        f.attach(first);
        assertFalse(stale.commitText("aba-commit", 1));
        assertEquals("", drain(first));

        // A freshly created InputConnection for the active session works normally.
        InputConnection fresh = f.view.onCreateInputConnection(new EditorInfo());
        assertTrue(fresh.commitText("ok", 1));
        assertEquals("ok", drain(first));
    }

    @Test
    public void ctrlAltVFromExtraKeysMustReachProgram() throws Exception {
        Fixture f = new Fixture();
        TerminalSession session = f.session();
        f.attach(session);
        f.view.inputCodePoint(TerminalView.KEY_EVENT_SOURCE_VIRTUAL_KEYBOARD, 'v', true, true);
        assertEquals("Ctrl+Alt+V is not a virtual clipboard shortcut", 0, f.client.pasteRequests);
        assertEquals("\033\026", drain(session));
    }

    @Test
    public void uppercaseTextMustNotOverrideDisabledCtrlVPastePreference() throws Exception {
        Fixture f = new Fixture();
        f.activity.getPreferences().setCtrlVPasteMode(TERMUX_APP.VALUE_CTRL_V_PASTE_OFF);
        TerminalSession session = f.session();
        f.attach(session);
        // Caps Lock can produce 'V' without the Shift modifier being active.
        f.view.inputCodePoint(1, 'V', 'v', true, false, false);
        assertEquals("Uppercase is not equivalent to Shift", 0, f.client.pasteRequests);
        assertEquals("\026", drain(session));
    }

    @Test
    public void explicitShiftWithCtrlVPastesEvenWhenBareCtrlVIsOff() throws Exception {
        Fixture f = new Fixture();
        f.activity.getPreferences().setCtrlVPasteMode(TERMUX_APP.VALUE_CTRL_V_PASTE_OFF);
        TerminalSession session = f.session();
        f.attach(session);
        f.view.inputCodePoint(TerminalView.KEY_EVENT_SOURCE_VIRTUAL_KEYBOARD, 'V', 'v', true, false, true);
        assertEquals(1, f.client.pasteRequests);
        assertEquals("", drain(session));
    }

    @Test
    public void imeCommitReadsStickyModifiersOnceWithoutLosingAltOrInferringShift() throws Exception {
        Fixture f = new Fixture();
        TerminalSession session = f.session();
        f.attach(session);
        InputConnection connection = f.view.onCreateInputConnection(new EditorInfo());

        // Latched Ctrl+Alt + 'v' from IME must preserve Alt and reach the program as ESC ^V.
        f.client.latchCtrl = true;
        f.client.latchAlt = true;
        assertTrue(connection.commitText("v", 1));
        assertEquals(0, f.client.pasteRequests);
        assertEquals("\033\026", drain(session));

        // With bare Ctrl+V off, latched Ctrl + uppercase 'V' without Shift must not paste.
        f.activity.getPreferences().setCtrlVPasteMode(TERMUX_APP.VALUE_CTRL_V_PASTE_OFF);
        f.client.latchCtrl = true;
        assertTrue(connection.commitText("V", 1));
        assertEquals(0, f.client.pasteRequests);
        assertEquals("\026", drain(session));

        // Latched Ctrl+Shift + 'v' pastes.
        f.client.latchCtrl = true;
        f.client.latchShift = true;
        assertTrue(connection.commitText("v", 1));
        assertEquals(1, f.client.pasteRequests);
        assertEquals("", drain(session));
    }

    @Test
    public void kittyUnsupportedFlags8And16AreMaskedAndImeTextStaysUtf8() throws Exception {
        Fixture f = new Fixture();
        TerminalSession session = f.session();
        f.attach(session);

        // Request flags 8 | 16 (24) and query active flags; terminal must honestly advertise 0.
        byte[] request = "\033[>24u\033[?u".getBytes(StandardCharsets.UTF_8);
        session.getEmulator().append(request, request.length);
        assertEquals(0, session.getEmulator().getKittyKeyboardFlags());
        assertEquals("\033[?0u", drain(session));

        // IME text must pass through as plain UTF-8 rather than inventing physical CSI u key events.
        InputConnection connection = f.view.onCreateInputConnection(new EditorInfo());
        assertTrue(connection.commitText("A你", 1));
        assertEquals("A你", drain(session));
    }
}
