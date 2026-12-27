package com.termux.app.terminal.io;

import static com.termux.terminal.TerminalViewTestSession.drain;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.app.Application;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.EditText;
import android.widget.FrameLayout;

import com.termux.R;
import com.termux.app.TermuxActivity;
import com.termux.app.terminal.TermuxTerminalSessionActivityClient;
import com.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences;
import com.termux.shared.termux.settings.properties.TermuxAppSharedProperties;
import com.termux.shared.termux.terminal.TermuxTerminalViewClientBase;
import com.termux.shared.view.KeyboardUtils;
import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalViewTestSession;
import com.termux.view.TerminalView;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.util.ReflectionHelpers;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Toolbar draft lifecycle, focus handoff and submission. */
@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class, sdk = 33)
public class TerminalToolbarViewPagerTest {

    private static final class DraftFixture {
        final TermuxActivity activity = Robolectric.buildActivity(TermuxActivity.class).get();
        final TerminalSession session = TerminalViewTestSession.create(40, 10);
        final TerminalView terminal = new TerminalView(activity, null);
        final EditText input;

        DraftFixture(String draft) {
            activity.setTheme(R.style.Theme_TermuxActivity_DayNight_NoActionBar);
            ReflectionHelpers.setField(activity, "mTerminalView", terminal);
            terminal.setTerminalViewClient(new TermuxTerminalViewClientBase());
            terminal.setTextSize(20);
            terminal.attachSession(session);
            terminal.mEmulator = session.getEmulator();
            ToolbarPageAdapter adapter = new TerminalToolbarViewPager.PageAdapter(activity, draft);
            input = (EditText) adapter.instantiateItem(new FrameLayout(activity), 1);
        }

        void emit(String output) {
            byte[] bytes = output.getBytes(StandardCharsets.UTF_8);
            session.getEmulator().append(bytes, bytes.length);
            terminal.onScreenUpdated();
        }

        void send() {
            input.onEditorAction(EditorInfo.IME_ACTION_SEND);
        }
    }

    @Test
    public void sendingDraftStopsAlternateScreenFlingBeforeItCanInjectMoreArrows() {
        DraftFixture f = new DraftFixture("draft");
        // Give the real terminal a window for postOnAnimation, with deterministic 10x20 cells.
        ReflectionHelpers.setField(f.terminal.mRenderer, "mFontWidth", 10f);
        ReflectionHelpers.setField(f.terminal.mRenderer, "mFontLineSpacing", 20);
        ReflectionHelpers.setField(f.terminal.mRenderer, "mFontLineSpacingAndAscent", 4);
        Activity host = Robolectric.buildActivity(Activity.class).setup().get();
        host.setContentView(f.terminal, new ViewGroup.LayoutParams(400, 204));
        f.terminal.layout(0, 0, 400, 204);
        ShadowLooper.idleMainLooper();
        f.emit("\033[?1049h");
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        try {
            long down = SystemClock.uptimeMillis();
            int[] actions = {MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP};
            for (int i = 0; i < actions.length; i++) {
                MotionEvent event = MotionEvent.obtain(down, down + i * 16L, actions[i], 40, 10 + 60 * i, 0);
                try {
                    f.terminal.onTouchEvent(event);
                } finally {
                    event.recycle();
                }
            }
            drain(f.session); // Discard drag events. Only the fling can emit arrows after UP.
            ShadowLooper.idleMainLooper(32, TimeUnit.MILLISECONDS);
            assertTrue(drain(f.session).contains("\033[A"));
            f.send();
            assertEquals("", f.input.getText().toString());
            ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS);
            assertEquals("draft", drain(f.session));
        } finally {
            ShadowChoreographer.reset();
        }
    }

    @Test
    public void rejectedBracketedPasteKeepsOriginalDraftAndViewportUntilSuccessfulRetry() {
        String draft = "中\033\u009b文";
        DraftFixture f = new DraftFixture(draft);
        f.emit("\033[?2004h\033[2S"); // Enable bracketed paste and create two scrollback rows.
        Object queue = ReflectionHelpers.getField(f.session, "mTerminalToProcessIOQueue");
        ReflectionHelpers.setField(queue, "mMaxBytes", 24);
        assertTrue(f.session.tryWrite("0123456789abcdef")); // Space for the text, not the entire frame.
        f.session.getEmulator().setTopRow(-2);
        f.send();
        assertEquals(draft, f.input.getText().toString());
        assertEquals(-2, f.session.getEmulator().getTopRow());
        assertEquals("0123456789abcdef", drain(f.session));

        f.send();
        assertEquals("\033[200~中文\033[201~", drain(f.session));
        assertEquals(0, f.session.getEmulator().getTopRow());
        assertEquals("", f.input.getText().toString());
    }

    @Test
    public void missingEmulatorFallsBackToAtomicWriteAndEmptyDraftSendsEnter() {
        DraftFixture f = new DraftFixture("字");
        ReflectionHelpers.setField(f.session, "mEmulator", null);
        Object queue = ReflectionHelpers.getField(f.session, "mTerminalToProcessIOQueue");
        ReflectionHelpers.setField(queue, "mMaxBytes", 3);
        assertTrue(f.session.tryWrite("abc"));
        f.send();
        assertEquals("字", f.input.getText().toString());
        assertEquals("abc", drain(f.session));
        f.send();
        assertEquals("字", drain(f.session));
        assertEquals("", f.input.getText().toString());
        f.send();
        assertEquals("\r", drain(f.session));
    }

    @Test
    public void removingExitedSessionRetainsDraftForNextSession() {
        DraftFixture f = new DraftFixture("keep me");
        TerminalSession next = TerminalViewTestSession.create(40, 10);
        List<TerminalSession> removed = new ArrayList<>();
        ReflectionHelpers.setField(f.activity, "mTermuxTerminalSessionActivityClient",
            new TermuxTerminalSessionActivityClient(f.activity) {
                @Override public void removeFinishedSession(TerminalSession session) {
                    removed.add(session);
                    f.terminal.attachSession(next);
                }
            });
        ReflectionHelpers.setField(f.session, "mShellPid", -1);
        f.send();
        assertEquals(Collections.singletonList(f.session), removed);
        assertEquals("keep me", f.input.getText().toString());
        assertEquals("", drain(next));
        f.send();
        assertEquals("keep me", drain(next));
        assertEquals("", f.input.getText().toString());
    }

    @Test
    public void sessionSwitchDuringComposingFlushDoesNotRedirectOrClearDraft() {
        DraftFixture f = new DraftFixture("keep me");
        TerminalSession next = TerminalViewTestSession.create(40, 10);
        f.terminal.setTerminalViewClient(new TermuxTerminalViewClientBase() {
            @Override public int getKeyboardMode() { return KEYBOARD_MODE_IME; }
            @Override public boolean onCodePoint(int codePoint, boolean ctrlDown, TerminalSession session) {
                f.terminal.attachSession(next);
                return true;
            }
        });
        InputConnection ime = f.terminal.onCreateInputConnection(new EditorInfo());
        assertTrue(ime.setComposingText("x", 1));
        f.send();
        assertSame(next, f.activity.getCurrentSession());
        assertEquals("", drain(f.session));
        assertEquals("", drain(next));
        assertEquals("keep me", f.input.getText().toString());
    }

    @Test
    public void abaSessionSwitchDuringComposingFlushDoesNotSendOrClearDraft() {
        DraftFixture f = new DraftFixture("keep me");
        TerminalSession other = TerminalViewTestSession.create(40, 10);
        f.terminal.setTerminalViewClient(new TermuxTerminalViewClientBase() {
            @Override public int getKeyboardMode() { return KEYBOARD_MODE_IME; }
            @Override public boolean onCodePoint(int codePoint, boolean ctrlDown, TerminalSession session) {
                f.terminal.attachSession(other);
                f.terminal.attachSession(f.session);
                return true;
            }
        });
        InputConnection ime = f.terminal.onCreateInputConnection(new EditorInfo());
        assertTrue(ime.setComposingText("x", 1));
        f.send();
        assertSame(f.session, f.activity.getCurrentSession());
        assertEquals("", drain(f.session));
        assertEquals("", drain(other));
        assertEquals("keep me", f.input.getText().toString());
    }

    @Test
    public void hiddenToolbarResavesDraftAcrossTwoRecreationsWithoutInstantiatingPage() {
        Application app = RuntimeEnvironment.getApplication();
        TermuxAppSharedProperties.init(app);
        TermuxAppSharedPreferences.build(app).setShowTerminalToolbar(false);
        Bundle state = new Bundle();
        state.putString("terminal_toolbar_text_input", "待发送 draft");
        for (int i = 0; i < 2; i++) {
            ActivityController<TermuxActivity> controller = Robolectric.buildActivity(TermuxActivity.class).create(state);
            TerminalToolbarViewPager pager = controller.get().getTerminalToolbarViewPager();
            assertEquals(View.GONE, pager.getVisibility());
            assertNull(pager.findViewById(R.id.terminal_toolbar_text_input));
            ToolbarPageAdapter adapter = (ToolbarPageAdapter) pager.getAdapter();
            assertEquals("待发送 draft", adapter.snapshotDraft(pager));
            state = new Bundle();
            controller.saveInstanceState(state).destroy();
            assertEquals("待发送 draft", state.getString("terminal_toolbar_text_input"));
        }
    }

    @Test
    public void restoringTextPageBeforeInstantiationRestoresFocusWhenVisible() {
        TermuxActivity activity = Robolectric.buildActivity(TermuxActivity.class).get();
        activity.setTheme(R.style.Theme_TermuxActivity_DayNight_NoActionBar);
        TerminalToolbarViewPager pager = new TerminalToolbarViewPager(activity);
        ToolbarPageAdapter adapter = new TerminalToolbarViewPager.PageAdapter(activity, "restored");
        pager.setAdapter(adapter);
        pager.addOnPageChangeListener(new TerminalToolbarViewPager.OnPageChangeListener(activity, pager));
        pager.setCurrentItem(1, false);
        assertEquals(1, pager.getCurrentItem());
        assertNull(pager.findViewById(R.id.terminal_toolbar_text_input));
        KeyboardUtils.setDisableSoftKeyboardFlags(activity);
        EditText input = (EditText) adapter.instantiateItem(pager, 1);
        assertTrue(input.hasFocus());
        assertFalse(KeyboardUtils.areDisableSoftKeyboardFlagsSet(activity));
        assertEquals("restored", input.getText().toString());
        input.setText("edited");
        assertEquals("edited", adapter.snapshotDraft(pager));
    }

    @Test
    public void togglingHiddenToolbarBeforeFirstLayoutRevealsAndFocusesRestoredDraft() {
        Application app = RuntimeEnvironment.getApplication();
        TermuxAppSharedProperties.init(app);
        TermuxAppSharedPreferences prefs = TermuxAppSharedPreferences.build(app);
        prefs.setShowTerminalToolbar(false);
        Bundle state = new Bundle();
        state.putString("terminal_toolbar_text_input", "保留 draft");
        ActivityController<TermuxActivity> controller = Robolectric.buildActivity(TermuxActivity.class).create(state);
        TermuxActivity activity = controller.get();
        TerminalToolbarViewPager pager = activity.getTerminalToolbarViewPager();
        assertEquals(View.GONE, pager.getVisibility());
        assertNull(pager.findViewById(R.id.terminal_toolbar_text_input));
        KeyboardUtils.setDisableSoftKeyboardFlags(activity);

        assertTrue(activity.toggleTerminalToolbarTextInput());
        assertTrue(prefs.shouldShowTerminalToolbar());
        assertTrue(activity.isTerminalToolbarTextInputViewSelected());
        assertEquals(1, pager.getCurrentItem());
        // A GONE pager may not populate until the next layout; focus must not be lost.
        ToolbarPageAdapter adapter = (ToolbarPageAdapter) pager.getAdapter();
        EditText input = (EditText) adapter.instantiateItem(pager, 1);
        assertTrue(input.hasFocus());
        assertFalse(KeyboardUtils.areDisableSoftKeyboardFlagsSet(activity));
        assertEquals("保留 draft", input.getText().toString());
        controller.destroy();
    }
}
