package com.termux.view;

import static com.termux.terminal.TerminalViewTestSession.drain;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.view.KeyEvent;
import android.view.View;
import android.view.autofill.AutofillManager;
import android.view.autofill.AutofillValue;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.EditText;
import android.widget.FrameLayout;

import com.termux.app.TermuxActivity;
import com.termux.app.terminal.TermuxTerminalSessionActivityClient;
import com.termux.app.terminal.TermuxTerminalViewClient;
import com.termux.app.terminal.io.TerminalToolbarViewPager;
import com.termux.shared.termux.extrakeys.ExtraKeyButton;
import com.termux.shared.termux.extrakeys.ExtraKeysConstants;
import com.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences;
import com.termux.shared.termux.settings.preferences.TermuxPreferenceConstants.TERMUX_APP;
import com.termux.shared.termux.terminal.TermuxTerminalSessionClientBase;
import com.termux.shared.termux.terminal.TermuxTerminalViewClientBase;
import com.termux.shared.termux.terminal.io.TerminalExtraKeys;
import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalViewTestSession;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

import java.lang.reflect.Field;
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

        TerminalSession session() {
            return TerminalViewTestSession.create(40, 10);
        }

        void attach(TerminalSession session) {
            view.attachSession(session);
            view.mEmulator = session.getEmulator();
        }

        void clickExtraKey(String key, boolean macro) throws Exception {
            ExtraKeyButton button = new ExtraKeyButton(new JSONObject().put(macro ? "macro" : "key", key),
                ExtraKeysConstants.EXTRA_KEY_DISPLAY_MAPS.DEFAULT_CHAR_DISPLAY, ExtraKeysConstants.CONTROL_CHARS_ALIASES);
            new TerminalExtraKeys(view).onExtraKeyButtonClick(null, button, null);
        }

        void selectFirstWord() {
            view.getTextSelectionCursorController().setDragSelection(0, 0, 4, 0);
            view.getTextSelectionCursorController().finishDragSelection();
            assertTrue(view.isSelectingText());
        }
    }

    @Test
    public void extraKeysTextAndMacrosStopAtFirstSwitchEvenOnAba() throws Exception {
        Fixture f = new Fixture();
        TerminalSession first = f.session(), second = f.session();
        for (boolean aba : new boolean[]{false, true}) {
            for (boolean macro : new boolean[]{false, true}) {
                f.attach(first);
                long epoch = f.view.getInputSessionEpoch();
                f.view.setTerminalViewClient(new TermuxTerminalViewClientBase() {
                    @Override public boolean onCodePoint(int codePoint, boolean ctrl, TerminalSession session) {
                        assertSame(first, session);
                        if (codePoint != 'x') return false;
                        f.attach(second);
                        if (aba) f.attach(first);
                        return false;
                    }
                });
                f.clickExtraKey(macro ? "a x ENTER tail" : "ax😀tail", macro);
                assertSame(aba ? first : second, f.view.getCurrentSession());
                assertTrue(f.view.getInputSessionEpoch() > epoch);
                assertEquals("a", drain(first));
                assertEquals("", drain(second));
            }
        }
    }

    @Test
    public void extraKeysAndDirectCodePointsReplaceOnlyUnpairedSurrogates() throws Exception {
        Fixture f = new Fixture();
        TerminalSession session = f.session();
        f.attach(session);
        f.clickExtraKey("\ud800a\udc00b😀\ud800", false);
        f.view.inputCodePoint(TerminalView.KEY_EVENT_SOURCE_VIRTUAL_KEYBOARD, '\udc00', false, false);
        f.view.inputCodePoint(TerminalView.KEY_EVENT_SOURCE_VIRTUAL_KEYBOARD, '\ud800', false, false);
        assertEquals("\ufffda\ufffdb😀\ufffd\ufffd\ufffd", drain(session));
    }

    @Test
    public void rawImeEtxCopiesSelectionAndPlainExtraKeyClearsIt() throws Exception {
        Fixture f = new Fixture();
        TerminalSession session = f.session();
        f.attach(session);
        StringBuilder copies = new StringBuilder();
        session.updateTerminalSessionClient(new TermuxTerminalSessionClientBase() {
            @Override public void onCopyTextToClipboard(TerminalSession session, String text) {
                copies.append(text);
            }
        });
        byte[] content = "hello world".getBytes(StandardCharsets.UTF_8);
        session.getEmulator().append(content, content.length);
        InputConnection connection = f.view.onCreateInputConnection(new EditorInfo());
        f.selectFirstWord();
        assertTrue(connection.commitText("\u0003", 1));
        assertEquals("hello", copies.toString());
        assertFalse(f.view.isSelectingText());
        assertEquals("", drain(session));
        assertTrue(connection.commitText("\u0003", 1));
        assertEquals("\u0003", drain(session));

        f.selectFirstWord();
        f.clickExtraKey("/", false);
        assertEquals("/", drain(session));
        assertFalse(f.view.isSelectingText());
        assertEquals("hello", copies.toString());
    }

    @Test
    public void toolbarHardwareEnterPastesOnceAndIgnoresUnrelatedImeActions() throws Exception {
        Fixture f = new Fixture();
        TerminalSession session = f.session();
        f.attach(session);
        TerminalToolbarViewPager.PageAdapter adapter = new TerminalToolbarViewPager.PageAdapter(f.activity, "echo draft");
        EditText input = (EditText) adapter.instantiateItem(new FrameLayout(f.activity), 1);
        input.onEditorAction(EditorInfo.IME_ACTION_NEXT);
        assertEquals("echo draft", input.getText().toString());
        assertEquals("", drain(session));

        assertTrue(input.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)));
        assertEquals("", input.getText().toString());
        // Holding hardware Enter produces auto-repeat ACTION_DOWNs that must not execute an empty \r.
        assertTrue(input.dispatchKeyEvent(new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 1)));
        assertTrue(input.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER)));
        assertEquals("echo draft", drain(session));

        // A separate deliberate Enter on an empty field still runs the command, exactly once.
        input.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER));
        input.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER));
        assertEquals("\r", drain(session));
        for (int action : new int[]{EditorInfo.IME_ACTION_SEND, EditorInfo.IME_ACTION_DONE,
            EditorInfo.IME_ACTION_GO, EditorInfo.IME_ACTION_UNSPECIFIED}) {
            input.setText("draft");
            input.onEditorAction(action);
            assertEquals("draft", drain(session));
        }
    }

    @Test
    public void shortcutDuringCommitOrCompositionStopsTheSnapshotEvenAfterSwitchBack() throws Exception {
        Fixture f = new Fixture();
        TerminalSession first = f.session(), second = f.session();
        for (boolean composing : new boolean[]{false, true}) {
            f.attach(first);
            InputConnection connection = f.view.onCreateInputConnection(new EditorInfo());
            f.view.setTerminalViewClient(new TermuxTerminalViewClientBase() {
                @Override public boolean onCodePoint(int codePoint, boolean ctrl, TerminalSession session) {
                    assertSame(first, session);
                    assertEquals('x', codePoint);
                    assertEquals(0, ((BaseInputConnection) connection).getEditable().length());
                    f.attach(second);
                    if (composing) f.attach(first); // Same identity, new input epoch.
                    return !composing; // A switch is a boundary even if the callback didn't consume the key.
                }
            });
            if (composing) {
                assertTrue(connection.setComposingText("x中😀tail", 1));
                assertTrue(connection.finishComposingText());
            } else {
                assertTrue(connection.commitText("x中😀tail", 1));
            }
            assertSame(composing ? first : second, f.view.getCurrentSession());
            assertFalse(connection.commitText("late", 1));
            assertEquals("", drain(first));
            assertEquals("", drain(second));
        }
    }

    @Test
    public void imeDeleteAndArrowsDispatchSynchronouslyOnlyToTheirBoundSession() throws Exception {
        Fixture f = new Fixture();
        TerminalSession first = f.session(), second = f.session();
        f.attach(first);
        f.view.setTerminalViewClient(new TermuxTerminalViewClientBase());
        InputConnection connection = f.view.onCreateInputConnection(new EditorInfo());
        assertFalse(connection.sendKeyEvent(null));
        assertTrue(connection.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL)));
        assertTrue(connection.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL)));
        assertTrue(connection.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP)));
        assertEquals("\u007f\033[A", drain(first));
        f.attach(second);
        assertFalse(connection.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL)));
        ShadowLooper.idleMainLooper();
        assertEquals("", drain(first));
        assertEquals("", drain(second));
    }

    @Test
    public void imeMultipleAndMappedBackDispatchSynchronouslyBeforeSwitch() throws Exception {
        Fixture f = new Fixture();
        TerminalSession first = f.session(), second = f.session();
        f.attach(first);
        f.view.setTerminalViewClient(new TermuxTerminalViewClientBase() {
            @Override public boolean shouldBackButtonBeMappedToEscape() { return true; }
        });
        InputConnection connection = f.view.onCreateInputConnection(new EditorInfo());
        assertTrue(connection.setComposingText("ni", 1));
        KeyEvent text = new KeyEvent(0, "\ud800中😀", 0, 0);
        assertTrue(connection.sendKeyEvent(text));
        assertEquals("ni\ufffd中😀", drain(first));
        assertTrue(f.view.dispatchKeyEvent(text));
        assertEquals("\ufffd中😀", drain(first));
        KeyEvent repeated = new KeyEvent(0, 0, KeyEvent.ACTION_MULTIPLE, KeyEvent.KEYCODE_DPAD_UP, 2);
        assertTrue(connection.sendKeyEvent(repeated));
        assertEquals("\033[A\033[A", drain(first));

        KeyEvent back = new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK);
        f.selectFirstWord();
        assertTrue(connection.sendKeyEvent(back));
        assertFalse(f.view.isSelectingText());
        assertEquals("", drain(first));
        assertTrue(connection.sendKeyEvent(back));
        assertTrue(connection.sendKeyEvent(KeyEvent.changeAction(back, KeyEvent.ACTION_UP)));
        assertEquals("\033", drain(first));
        f.attach(second);
        assertFalse(connection.sendKeyEvent(back));
        assertFalse(connection.sendKeyEvent(repeated));
        assertFalse(connection.sendKeyEvent(text));
        ShadowLooper.idleMainLooper();
        assertEquals("", drain(first));
        assertEquals("", drain(second));
    }

    @Test
    public void imeMultipleStopsBeforeKeyUpAndRemainingRepeatsAfterAba() throws Exception {
        Fixture f = new Fixture();
        TerminalSession first = f.session(), second = f.session();
        f.attach(first);
        StringBuilder events = new StringBuilder();
        f.view.setTerminalViewClient(new TermuxTerminalViewClientBase() {
            @Override public boolean onKeyDown(int keyCode, KeyEvent event, TerminalSession session) {
                events.append('d');
                f.attach(second);
                f.attach(first);
                return false;
            }
            @Override public boolean onKeyUp(int keyCode, KeyEvent event) {
                events.append('u');
                return false;
            }
        });
        InputConnection connection = f.view.onCreateInputConnection(new EditorInfo());
        assertTrue(connection.sendKeyEvent(new KeyEvent(0, 0, KeyEvent.ACTION_MULTIPLE, KeyEvent.KEYCODE_ENTER, 3)));
        assertEquals("d", events.toString());
        assertEquals("", drain(first));
        assertEquals("", drain(second));
    }

    @Test
    public void imeDeleteAndKeyRepeatBudgetsBoundBothDirectionsAndSkipExitedSession() throws Exception {
        Fixture f = new Fixture();
        TerminalSession session = f.session();
        f.attach(session);
        int[] calls = new int[1];
        f.view.setTerminalViewClient(new TermuxTerminalViewClientBase() {
            @Override public boolean onKeyDown(int keyCode, KeyEvent event, TerminalSession session) {
                // Fail fast if the limit ever regresses instead of hanging this test for 2^31 keys.
                calls[0]++;
                assertTrue(calls[0] <= TerminalImeBridge.MAX_SURROUNDING_DELETE_LENGTH);
                return false;
            }
        });
        InputConnection connection = f.view.onCreateInputConnection(new EditorInfo());
        assertTrue(connection.deleteSurroundingText(Integer.MAX_VALUE, 0));
        assertEquals(TerminalImeBridge.MAX_SURROUNDING_DELETE_LENGTH, drain(session).length());
        calls[0] = 0;
        assertTrue(connection.deleteSurroundingTextInCodePoints(-1, Integer.MAX_VALUE));
        assertEquals(TerminalImeBridge.MAX_SURROUNDING_DELETE_LENGTH * "\033[3~".length(), drain(session).length());
        calls[0] = 0;
        assertTrue(connection.sendKeyEvent(new KeyEvent(0, 0, KeyEvent.ACTION_MULTIPLE,
            KeyEvent.KEYCODE_ENTER, Integer.MAX_VALUE)));
        assertEquals(TerminalImeBridge.MAX_KEY_REPEATS, drain(session).length());
        assertTrue(connection.sendKeyEvent(new KeyEvent(0, 0, KeyEvent.ACTION_MULTIPLE, KeyEvent.KEYCODE_ENTER, 0)));
        assertEquals("\r", drain(session));
        calls[0] = 0;
        setField(session, "mShellPid", -1);
        assertTrue(connection.deleteSurroundingText(1, 1));
        assertEquals(0, calls[0]);
    }

    @Test
    public void imeDeleteCannotFollowASessionSwitchDuringCompositionFlush() throws Exception {
        Fixture f = new Fixture();
        TerminalSession first = f.session(), second = f.session();
        f.attach(first);
        f.view.setTerminalViewClient(new TermuxTerminalViewClientBase() {
            @Override public boolean onCodePoint(int codePoint, boolean ctrl, TerminalSession session) {
                f.attach(second);
                return true;
            }
        });
        InputConnection connection = f.view.onCreateInputConnection(new EditorInfo());
        assertTrue(connection.setComposingText("x", 1));
        assertTrue(connection.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL)));
        assertSame(second, f.view.getCurrentSession());
        assertEquals("", drain(first));
        assertEquals("", drain(second));
    }

    @Test
    public void delayedPasteFromPreviousSessionDoesNotWriteIntoCurrentSession() throws Exception {
        Fixture f = new Fixture();
        setField(f.activity, "mIsVisible", true);
        TermuxTerminalSessionActivityClient client = new TermuxTerminalSessionActivityClient(f.activity);
        TerminalSession first = f.session();
        TerminalSession second = f.session();
        f.attach(first);
        f.attach(second);
        ClipboardManager clipboard = (ClipboardManager) f.activity.getSystemService(Context.CLIPBOARD_SERVICE);
        clipboard.setPrimaryClip(ClipData.newPlainText("test", "sample"));
        client.onPasteTextFromClipboard(first);
        assertEquals("", drain(first));
        assertEquals("", drain(second));

        client.onPasteTextFromClipboard(second);
        assertEquals("sample", drain(second));
        second.getEmulator().doDecSetOrReset(true, 2004);
        client.onPasteTextFromClipboard(null);
        assertEquals("\033[200~sample\033[201~", drain(second));
        setField(f.activity, "mIsVisible", false);
        new TermuxTerminalViewClient(f.activity, client).doPaste();
        assertEquals("", drain(second));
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
    @Config(sdk = 28)
    public void autofillRequiresAnActiveOneShotRequestInTheSameEpoch() throws Exception {
        Fixture f = new Fixture();
        TerminalSession first = f.session(), second = f.session();
        f.attach(first);
        AutofillManager manager = f.view.getAutoFillManagerService();
        Shadows.shadowOf(manager).setEnabled(true);
        AutofillValue value = AutofillValue.forText("sample");
        f.view.autofill(value);
        assertEquals("", drain(first));
        f.view.requestAutoFillUsername();
        assertEquals(View.AUTOFILL_TYPE_TEXT, f.view.getAutofillType());
        f.view.autofill(value);
        f.view.autofill(value);
        assertEquals("sample", drain(first));

        f.view.requestAutoFillPassword();
        assertEquals(View.AUTOFILL_TYPE_TEXT, f.view.getAutofillType());
        f.attach(second);
        assertEquals(View.AUTOFILL_TYPE_NONE, f.view.getAutofillType());
        f.view.autofill(value);
        assertEquals("", drain(second));
        f.attach(first);
        f.view.autofill(value);
        assertEquals("", drain(first));

        f.view.requestAutoFillUsername();
        Shadows.shadowOf(manager).setEnabled(false);
        f.view.cancelRequestAutoFill();
        assertEquals(View.AUTOFILL_TYPE_NONE, f.view.getAutofillType());
        f.view.autofill(value);
        Shadows.shadowOf(manager).setEnabled(true);
        f.view.requestAutoFillPassword();
        f.view.onDetachedFromWindow();
        assertEquals(View.AUTOFILL_TYPE_NONE, f.view.getAutofillType());
        f.view.autofill(value);
        assertEquals("", drain(first));
    }

    @Test
    public void newerConnectionCannotOrphanCompositionWhenExtraKeysEnterBypassesIme() throws Exception {
        Fixture f = new Fixture();
        TerminalSession session = f.session();
        f.attach(session);
        InputConnection first = f.view.onCreateInputConnection(new EditorInfo());
        assertTrue(first.setComposingText("ni", 1));
        InputConnection second = f.view.onCreateInputConnection(new EditorInfo());
        f.clickExtraKey("ENTER", false);
        first.closeConnection();
        assertEquals("ni\r", drain(session));
        assertTrue(second.commitText("ok", 1));
        assertEquals("ok", drain(session));
    }

    @Test
    public void sameSessionDuplicateInputConnectionRemainsValidUntilSessionSwitch() throws Exception {
        Fixture f = new Fixture();
        TerminalSession first = f.session();
        TerminalSession second = f.session();
        f.attach(first);

        // Simulate Android's cold-start IME handshake invoking onCreateInputConnection() twice for
        // the same session while the IME stays bound to the earlier InputConnection.
        InputConnection firstConn = f.view.onCreateInputConnection(new EditorInfo());
        InputConnection secondConn = f.view.onCreateInputConnection(new EditorInfo());

        assertTrue(firstConn.setComposingText("ni", 1));
        assertTrue(firstConn.commitText("你", 1));
        assertTrue(firstConn.commitText("ls", 1));
        assertEquals("你ls", drain(first));

        // Active composing on firstConn must also be flushed when a key bypasses the IME.
        assertTrue(firstConn.setComposingText("hi", 1));
        f.view.inputCodePoint(TerminalView.KEY_EVENT_SOURCE_VIRTUAL_KEYBOARD, '\r', false, false);
        assertEquals("hi\r", drain(first));

        // Switching sessions must invalidate EVERY connection from the previous epoch, even on ABA.
        f.attach(second);
        assertFalse(firstConn.commitText("stale-1", 1));
        assertFalse(secondConn.commitText("stale-2", 1));
        assertFalse(firstConn.requestCursorUpdates(InputConnection.CURSOR_UPDATE_MONITOR));
        assertFalse(secondConn.requestCursorUpdates(InputConnection.CURSOR_UPDATE_MONITOR));
        assertEquals("", drain(second));

        f.attach(first);
        assertFalse(firstConn.commitText("aba-1", 1));
        assertFalse(secondConn.commitText("aba-2", 1));
        assertEquals("", drain(first));
    }

    @Test
    public void coldStartInputConnectionBeforeFirstAttachLazilyBindsAndIsolatesOnSwitch() throws Exception {
        Fixture f = new Fixture();
        TerminalSession first = f.session();
        TerminalSession second = f.session();

        // Cold start: IMM requests an InputConnection before onServiceConnected() attaches session 1.
        InputConnection coldConn = f.view.onCreateInputConnection(new EditorInfo());
        assertFalse(coldConn.setComposingText("too-early", 1));
        assertFalse(coldConn.commitText("too-early", 1));
        assertFalse(coldConn.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A)));
        assertTrue(coldConn.requestCursorUpdates(InputConnection.CURSOR_UPDATE_MONITOR));

        // Initial null -> first attach keeps coldConn alive without forcing an IME restart.
        f.attach(first);
        assertTrue(coldConn.setComposingText("ni", 1));
        assertTrue(coldConn.commitText("你好", 1));
        assertTrue(coldConn.commitText("pwd", 1));
        assertEquals("你好pwd", drain(first));

        // Switching to a second session invalidates coldConn permanently.
        f.attach(second);
        assertFalse(coldConn.commitText("leak", 1));
        assertFalse(coldConn.requestCursorUpdates(InputConnection.CURSOR_UPDATE_MONITOR));
        assertEquals("", drain(second));
    }

    @Test
    public void coldStartUnusedInputConnectionIsInvalidatedAfterSessionSwitch() throws Exception {
        Fixture f = new Fixture();
        TerminalSession first = f.session();
        TerminalSession second = f.session();

        InputConnection coldConn = f.view.onCreateInputConnection(new EditorInfo());
        f.attach(first);
        f.attach(second);

        assertFalse(coldConn.commitText("late-cold", 1));
        assertFalse(coldConn.requestCursorUpdates(InputConnection.CURSOR_UPDATE_MONITOR));
        assertEquals("", drain(first));
        assertEquals("", drain(second));
    }

    @Test
    public void detachedViewInvalidatesInputConnection() throws Exception {
        Fixture f = new Fixture();
        TerminalSession first = f.session();
        f.attach(first);
        InputConnection connection = f.view.onCreateInputConnection(new EditorInfo());
        assertTrue(connection.setComposingText("draft", 1));

        f.view.onDetachedFromWindow();

        assertFalse(connection.finishComposingText());
        assertFalse(connection.commitText("after-detach", 1));
        assertFalse(connection.requestCursorUpdates(InputConnection.CURSOR_UPDATE_MONITOR));
        assertEquals("", drain(first));
    }

    @Test
    public void closingSupersededSameSessionConnectionDoesNotHijackActiveComposingOrCursorMode() throws Exception {
        Fixture f = new Fixture();
        TerminalSession first = f.session();
        f.attach(first);

        InputConnection conn1 = f.view.onCreateInputConnection(new EditorInfo());
        InputConnection conn2 = f.view.onCreateInputConnection(new EditorInfo());

        // New connection starts composing and enables cursor anchor monitoring.
        assertTrue(conn2.requestCursorUpdates(InputConnection.CURSOR_UPDATE_MONITOR));
        assertTrue(conn2.setComposingText("ni", 1));

        // System asynchronously closes the superseded conn1; its closeConnection() ->
        // finishComposingText() must NOT overwrite mInputConnection back to closed conn1.
        conn1.closeConnection();

        // Any subsequent callbacks on closed conn1 must be rejected without clobbering conn2.
        assertFalse(conn1.requestCursorUpdates(0));
        assertFalse(conn1.commitText("stale", 1));
        assertFalse(conn1.setComposingText("stale", 1));

        assertEquals(InputConnection.CURSOR_UPDATE_MONITOR, f.view.mImeBridge.mCursorUpdateMode);

        // A key bypassing the IME must still flush conn2's active composing text before the key.
        f.view.inputCodePoint(TerminalView.KEY_EVENT_SOURCE_VIRTUAL_KEYBOARD, '\r', false, false);
        assertEquals("ni\r", drain(first));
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

    @Test
    public void ctrlCWhileSelectingWithActiveComposingCopiesWithoutLeakingInput() throws Exception {
        Fixture f = new Fixture();
        TerminalSession session = f.session();
        f.attach(session);
        byte[] content = "hello world".getBytes(StandardCharsets.UTF_8);
        session.getEmulator().append(content, content.length);
        f.view.onScreenUpdated();

        InputConnection connection = f.view.onCreateInputConnection(new EditorInfo());
        assertTrue(connection.setComposingText("x", 1));
        f.selectFirstWord();

        KeyEvent ctrlC = new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_C, 0, KeyEvent.META_CTRL_ON);
        assertTrue(f.view.onKeyDown(KeyEvent.KEYCODE_C, ctrlC));
        assertFalse(f.view.isSelectingText());
        assertEquals("Ctrl+C while selecting must copy without committing composing text or sending ^C",
            "", drain(session));

        // Direct code-point path (ExtraKeys Ctrl+C) must also copy before flushing IME composition.
        assertTrue(connection.setComposingText("y", 1));
        f.selectFirstWord();
        f.view.inputCodePoint(TerminalView.KEY_EVENT_SOURCE_VIRTUAL_KEYBOARD, 'c', 'c', true, false, false);
        assertFalse(f.view.isSelectingText());
        assertEquals("ExtraKeys Ctrl+C while selecting must copy without committing composing text or sending ^C",
            "", drain(session));
    }

    @Test
    public void unpairedSurrogatesInImeCommitEmitReplacementCharWithoutCrashing() throws Exception {
        Fixture f = new Fixture();
        TerminalSession session = f.session();
        f.attach(session);
        InputConnection connection = f.view.onCreateInputConnection(new EditorInfo());

        assertTrue(connection.commitText("\udc00", 1));
        assertTrue(connection.commitText("\ud800a", 1));
        assertEquals("\ufffd\ufffda", drain(session));
    }

    @Test
    public void secondComposingConnectionFlushesPreviousCompositionBeforeBypassEnterAndClose() throws Exception {
        Fixture f = new Fixture();
        TerminalSession session = f.session();
        f.attach(session);

        InputConnection c1 = f.view.onCreateInputConnection(new EditorInfo());
        assertTrue(c1.setComposingText("a", 1));

        InputConnection c2 = f.view.onCreateInputConnection(new EditorInfo());
        assertTrue(c2.setComposingText("b", 1));

        // Bypass Enter must emit both compositions before '\r', and closing c1 later must emit nothing.
        f.view.onKeyDown(KeyEvent.KEYCODE_ENTER, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER));
        c1.closeConnection();
        assertEquals("ab\r", drain(session));
    }

    @Test
    public void emptyComposingUpdateOnSecondConnectionDoesNotPrematurelyFlushFirstConnection() throws Exception {
        Fixture f = new Fixture();
        TerminalSession session = f.session();
        f.attach(session);

        InputConnection c1 = f.view.onCreateInputConnection(new EditorInfo());
        assertTrue(c1.setComposingText("ni", 1));

        InputConnection c2 = f.view.onCreateInputConnection(new EditorInfo());
        assertTrue(c2.setComposingText("", 1));
        assertTrue(c2.setComposingRegion(0, 0));
        assertEquals("Empty updates on an idle connection must not flush c1's active pinyin", "", drain(session));

        assertTrue(c1.commitText("你", 1));
        assertEquals("你", drain(session));
    }

    @Test
    public void zeroLengthComposingRegionFlushesPendingTextBeforeBypassEnter() throws Exception {
        Fixture f = new Fixture();
        TerminalSession session = f.session();
        f.attach(session);

        InputConnection c1 = f.view.onCreateInputConnection(new EditorInfo());
        assertTrue(c1.setComposingText("a", 1));
        assertTrue(c1.setComposingRegion(1, 1));

        f.view.onCreateInputConnection(new EditorInfo());
        f.view.onKeyDown(KeyEvent.KEYCODE_ENTER, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER));
        c1.closeConnection();
        assertEquals("a\r", drain(session));
    }
}
