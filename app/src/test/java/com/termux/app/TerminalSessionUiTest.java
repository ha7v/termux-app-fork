package com.termux.app;

import static com.termux.app.TerminalSessionTestFixture.emit;
import static com.termux.app.TerminalSessionTestFixture.exit;
import static com.termux.terminal.TerminalViewTestSession.drain;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.DataSetObserver;
import android.os.SystemClock;
import android.os.Vibrator;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import com.termux.R;
import com.termux.app.terminal.TermuxTerminalSessionActivityClient;
import com.termux.shared.settings.properties.SharedProperties;
import com.termux.shared.termux.extrakeys.ExtraKeysConstants;
import com.termux.shared.termux.extrakeys.ExtraKeysInfo;
import com.termux.shared.termux.extrakeys.ExtraKeysView;
import com.termux.shared.termux.extrakeys.SpecialButton;
import com.termux.shared.termux.settings.properties.TermuxAppSharedProperties;
import com.termux.shared.termux.settings.properties.TermuxPropertyConstants;
import com.termux.shared.termux.terminal.io.BellHandler;
import com.termux.terminal.TerminalSession;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowToast;
import org.robolectric.util.ReflectionHelpers;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.TimeUnit;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class, sdk = {23, 28, 33}, shadows = TerminalSessionUiTest.TestProperties.class,
    instrumentedPackages = "com.termux.shared.settings.properties")
public class TerminalSessionUiTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Implements(SharedProperties.class)
    public static class TestProperties {
        static File file;

        @Implementation protected static File getPropertiesFileFromList(List<String> paths, String tag) {
            return file;
        }
    }

    private TerminalSessionTestFixture fixture;
    private ActivityController<TermuxActivity> controller;
    private TermuxActivity activity;
    private TermuxTerminalSessionActivityClient client;
    private ListView drawer;
    private TerminalSession first, second, third;

    @Before public void setup() throws Exception {
        fixture = new TerminalSessionTestFixture();
        first = fixture.session();
        second = fixture.session();
        third = fixture.session();
        TestProperties.file = folder.newFile("termux.properties");
        TermuxAppSharedProperties.init(fixture.app);
        Shadows.shadowOf(fixture.app).setComponentNameAndServiceForBindService(
            new ComponentName(fixture.app, TermuxService.class), fixture.service.new LocalBinder());
        controller = Robolectric.buildActivity(TermuxActivity.class).create().start();
        activity = controller.get();
        client = activity.getTermuxTerminalSessionClient();
        ShadowLooper.idleMainLooper();
        assertSame(fixture.service, activity.getTermuxService());
        drawer = activity.findViewById(R.id.terminal_sessions_list);
    }

    @After public void tearDown() {
        if (activity != null) {
            if (activity.isVisible()) controller.stop();
            controller.destroy();
        }
        TestProperties.file = null;
    }

    @Test public void progressTitlesUpdateDrawerWithoutReplacingTheSwitchToast() {
        // Attach the actual drawer to the window without asking JNI to resize a native PTY.
        activity.getTerminalView().setVisibility(View.GONE);
        controller.visible();
        int[] updates = {0};
        drawer.getAdapter().registerDataSetObserver(new DataSetObserver() {
            @Override public void onChanged() { updates[0]++; }
        });
        client.setCurrentSession(first);
        client.switchToSession(true);
        assertSame(second, activity.getCurrentSession());
        assertEquals("[2]", ShadowToast.getTextOfLatestToast());
        Toast switched = activity.mLastToast;
        assertEquals(Toast.LENGTH_SHORT, switched.getDuration());
        int shown = ShadowToast.shownToastCount();
        for (int i = 0; i < 100; i++) {
            emit(first, "\033]0;building " + i + "%\007");
            emit(second, "\033]2;running " + i + "\033\\");
        }
        assertEquals(shown, ShadowToast.shownToastCount());
        assertSame(switched, activity.mLastToast);
        assertFalse(Shadows.shadowOf(switched).isCancelled());
        assertEquals(0, updates[0]);
        ShadowLooper.idleMainLooper(40, TimeUnit.MILLISECONDS);
        assertEquals(1, updates[0]);
        assertEquals("[1] building 99%", row(0).getText().toString());
        assertEquals("[2] running 99", row(1).getText().toString());
        emit(first, "\033]2;finished\007");
        ShadowLooper.idleMainLooper(40, TimeUnit.MILLISECONDS);
        assertEquals(2, updates[0]);
        assertEquals("[1] finished", row(0).getText().toString());
    }

    @Test public void nextTouchDismissesSwitchToastAndBackgroundOutputDoesNotBringItBack() {
        client.setCurrentSession(first);
        Toast switched = activity.mLastToast;
        MotionEvent down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 1, 1, 0);
        try {
            activity.dispatchTouchEvent(down);
        } finally {
            down.recycle();
        }
        assertTrue(Shadows.shadowOf(switched).isCancelled());
        assertNull(activity.mLastToast);
        emit(third, "\033]2;working\007");
        assertNull(activity.mLastToast);
    }

    @Test public void keyUpDoesNotDismissTheNewToastAndOrdinaryMessagesAreUnaffected() {
        client.setCurrentSession(first);
        Toast switched = activity.mLastToast;
        activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_N));
        assertFalse(Shadows.shadowOf(switched).isCancelled());
        activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_N));
        assertTrue(Shadows.shadowOf(switched).isCancelled());

        activity.showToast("terminal reset", true);
        Toast message = activity.mLastToast;
        activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_N));
        assertFalse(Shadows.shadowOf(message).isCancelled());
    }

    @Test public void disablingSessionToastsSilencesSwitchesTitlesAndExitHints() {
        setProperty(TermuxPropertyConstants.KEY_DISABLE_TERMINAL_SESSION_CHANGE_TOAST, true);
        int shown = ShadowToast.shownToastCount();
        client.setCurrentSession(first);
        emit(second, "\033]2;working\007");
        exit(second, 0);
        assertEquals(shown, ShadowToast.shownToastCount());
        assertSame(first, activity.getCurrentSession());
    }

    @Test public void stoppingActivityCancelsSessionHints() {
        Toast switched = activity.mLastToast;
        controller.stop();
        assertTrue(Shadows.shadowOf(switched).isCancelled());
        emit(first, "\033]2;working\007");
        assertNull(activity.mLastToast);
    }

    @Test public void resumeKeepsReplacementIfSelectedSessionExitedWhileStopped() {
        client.setCurrentSession(first);
        controller.stop();
        exit(first, 0);
        assertSame(second, activity.getCurrentSession());
        controller.restart().start();
        assertSame(second, activity.getCurrentSession());
        assertEquals(0, drawer.getCheckedItemPosition());
    }

    @Test public void explicitStoredSelectionWhileStoppedBeatsTheAttachedReplacement() {
        client.setCurrentSession(first);
        controller.stop();
        exit(first, 0);
        activity.getPreferences().setCurrentSession(third.mHandle);
        controller.restart().start();
        assertSame(third, activity.getCurrentSession());
    }

    @Test public void staleSessionExitIsIgnoredAndDoesNotReplaceToast() {
        client.setCurrentSession(first);
        exit(second, 0);
        Toast exited = activity.mLastToast;
        client.onSessionFinished(second);
        client.removeFinishedSession(second);
        assertSame(first, activity.getCurrentSession());
        assertSame(exited, activity.mLastToast);
        assertEquals(2, fixture.service.getTermuxSessionsSize());
    }

    @Test public void tvKeepsLastSessionAndRemovesEarlierFailedSessions() {
        Shadows.shadowOf(fixture.app.getPackageManager()).setSystemFeature(PackageManager.FEATURE_LEANBACK, true);
        exit(first, 1);
        exit(second, 1);
        exit(third, 0);
        assertEquals(1, fixture.service.getTermuxSessionsSize());
        assertSame(third, activity.getCurrentSession());
        assertFalse(activity.isFinishing());
    }

    @Test public void backgroundExitKeepsSelectedSessionAndMovesItsCheckmark() {
        client.setCurrentSession(third);
        exit(first, 0);
        assertEquals(2, fixture.service.getTermuxSessionsSize());
        assertSame(third, activity.getCurrentSession());
        assertEquals(1, drawer.getCheckedItemPosition());
        assertEquals("[1] - exited", ShadowToast.getTextOfLatestToast());
    }

    @Test public void closingCurrentSelectsNextThenPreviousAndFinishesWhenEmpty() {
        client.setCurrentSession(second);
        exit(second, 0);
        assertSame(third, activity.getCurrentSession());
        exit(third, 130);
        assertSame(first, activity.getCurrentSession());
        exit(first, 0);
        assertTrue(activity.isFinishing());
    }

    @Test public void nonzeroExitRefreshesDrawerEvenWhenSessionIsKeptForInspection() {
        int[] updates = {0};
        drawer.getAdapter().registerDataSetObserver(new DataSetObserver() {
            @Override public void onChanged() { updates[0]++; }
        });
        exit(first, 1);
        assertEquals(3, fixture.service.getTermuxSessionsSize());
        assertEquals(1, updates[0]);
        assertEquals(android.graphics.Color.RED, row(0).getCurrentTextColor());
    }

    @Test public void closingWhileUnboundStillRemovesExplicitlyClosedSessionsAndKeepsFailedShells() {
        fixture.service.unsetTermuxTerminalSessionClient(client);
        ReflectionHelpers.setField(first, "mAutoCloseOnExit", true);
        exit(first, -1);
        assertEquals(-1, fixture.service.getIndexOfSession(first));
        exit(second, 1);
        assertEquals(0, fixture.service.getIndexOfSession(second));
    }

    private void displayWithBlinking(TerminalSession session) {
        setProperty(TermuxPropertyConstants.KEY_TERMINAL_CURSOR_BLINK_RATE, 500);
        client.setCurrentSession(session);
        // The test view has no size, so supply the emulator normally attached by updateSize().
        activity.mTerminalView.mEmulator = session.getEmulator();
        activity.mTermuxTerminalViewClient.onEmulatorSet();
    }

    @Test public void backgroundCursorChangesDoNotStopOrRestartTheVisibleCursor() {
        displayWithBlinking(first);
        assertTrue(first.getEmulator().shouldCursorBeVisible());
        emit(second, "\033[?25l");
        assertFalse(second.getEmulator().isCursorEnabled());
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS);
        assertFalse(first.getEmulator().shouldCursorBeVisible());
        emit(second, "\033[?25h");
        assertFalse(first.getEmulator().shouldCursorBeVisible());
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS);
        assertTrue(first.getEmulator().shouldCursorBeVisible());
    }

    @Test public void wrapModeAndIgnoredDecModesDoNotStopBlinking() {
        displayWithBlinking(first);
        emit(first, "\033[?7;8;9;12l");
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS);
        assertFalse(first.getEmulator().shouldCursorBeVisible());
    }

    @Test public void switchingFromHiddenCursorAndResettingBothRestartBlinking() {
        displayWithBlinking(first);
        emit(first, "\033[?25l");
        assertFalse(first.getEmulator().shouldCursorBeVisible());
        displayWithBlinking(second);
        assertTrue(second.getEmulator().shouldCursorBeVisible());
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS);
        assertFalse(second.getEmulator().shouldCursorBeVisible());
        emit(second, "\033[?25l\033c");
        assertTrue(second.getEmulator().shouldCursorBeVisible());
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS);
        assertFalse(second.getEmulator().shouldCursorBeVisible());
    }

    @Test public void switchingWhileViewHasNoSizeStopsCallbacksForDetachedEmulator() {
        displayWithBlinking(first);
        client.setCurrentSession(second);
        assertNull(activity.mTerminalView.mEmulator);
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS);
        assertTrue(first.getEmulator().shouldCursorBeVisible());
    }

    @Test public void backgroundSessionOsc52ClipboardIsIgnored() {
        client.setCurrentSession(first);
        ClipboardManager clipboard = (ClipboardManager) fixture.app.getSystemService(Context.CLIPBOARD_SERVICE);
        clipboard.setPrimaryClip(ClipData.newPlainText("initial", "keep-me"));

        emit(second, "\033]52;c;c3RvbGVu\033\\");
        assertEquals("keep-me", clipboard.getPrimaryClip().getItemAt(0).getText().toString());

        emit(first, "\033]52;c;Zm9yZWdyb3VuZA==\033\\");
        assertEquals("foreground", clipboard.getPrimaryClip().getItemAt(0).getText().toString());
    }

    @Test
    @Config(sdk = 33)
    public void switchingPagesSessionsOrStoppingCancelsExtraKeyRepeatsButNotCtrlLock() throws Exception {
        client.setCurrentSession(first);
        ReflectionHelpers.setField(first, "mShellPid", 42);
        ReflectionHelpers.setField(second, "mShellPid", 43);
        activity.mTerminalView.mEmulator = first.getEmulator();
        ExtraKeysView keys = new ExtraKeysView(activity, null);
        keys.setExtraKeysViewClient(activity.getTermuxTerminalExtraKeys());
        keys.reload(new ExtraKeysInfo("[['BKSP','CTRL']]", "default", ExtraKeysConstants.CONTROL_CHARS_ALIASES), 64);
        activity.setExtraKeysView(keys);
        keys.getSpecialButtons().get(SpecialButton.CTRL).setIsActive(true);
        keys.getSpecialButtons().get(SpecialButton.CTRL).setIsLocked(true);

        holdBackspace(keys, first);
        client.setCurrentSession(second);
        activity.mTerminalView.mEmulator = second.getEmulator();
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS);
        assertEquals("", drain(first));
        assertEquals("", drain(second));
        assertEquals(Boolean.TRUE, keys.readSpecialButton(SpecialButton.CTRL, true));

        holdBackspace(keys, second);
        activity.getTerminalToolbarViewPager().setCurrentItem(1, false);
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS);
        assertEquals("", drain(second));
        activity.getTerminalToolbarViewPager().setCurrentItem(0, false);

        holdBackspace(keys, second);
        controller.stop();
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS);
        assertEquals("", drain(second));
        assertEquals(Boolean.TRUE, keys.readSpecialButton(SpecialButton.CTRL, true));
    }

    private void holdBackspace(ExtraKeysView keys, TerminalSession target) {
        long now = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 10, 10, 0);
        try {
            assertTrue(keys.getChildAt(0).dispatchTouchEvent(down));
        } finally {
            down.recycle();
        }
        ShadowLooper.idleMainLooper(keys.getLongPressTimeout() + keys.getLongPressRepeatDelay(), TimeUnit.MILLISECONDS);
        assertEquals("\b\b", drain(target)); // Two Ctrl+Backspaces.
    }

    @Test
    @Config(sdk = 33)
    public void switchAndStopInvalidateEvenAlreadyDequeuedThrottledBells() {
        client.setCurrentSession(first);
        Vibrator vibrator = (Vibrator) fixture.app.getSystemService(Context.VIBRATOR_SERVICE);
        BellHandler handler = BellHandler.getInstance(activity);
        ShadowLooper.idleMainLooper(200, TimeUnit.MILLISECONDS);
        emit(first, "\007\007");
        assertTrue(Shadows.shadowOf(vibrator).isVibrating());
        vibrator.cancel();
        Runnable stale = ReflectionHelpers.getField(handler, "bellRunnable");
        assertNotNull(stale);
        client.setCurrentSession(second);
        assertNull(ReflectionHelpers.getField(handler, "bellRunnable"));
        stale.run();
        assertFalse(Shadows.shadowOf(vibrator).isVibrating());
        ShadowLooper.idleMainLooper(160, TimeUnit.MILLISECONDS);
        assertFalse(Shadows.shadowOf(vibrator).isVibrating());

        emit(second, "\007\007");
        vibrator.cancel();
        Runnable current = ReflectionHelpers.getField(handler, "bellRunnable");
        assertNotNull(current);
        stale.run();
        assertSame(current, ReflectionHelpers.getField(handler, "bellRunnable"));
        assertFalse(Shadows.shadowOf(vibrator).isVibrating());
        ShadowLooper.idleMainLooper(160, TimeUnit.MILLISECONDS);
        assertTrue(Shadows.shadowOf(vibrator).isVibrating());

        vibrator.cancel();
        emit(second, "\007");
        assertNotNull(ReflectionHelpers.getField(handler, "bellRunnable"));
        controller.stop();
        ShadowLooper.idleMainLooper(160, TimeUnit.MILLISECONDS);
        assertFalse(Shadows.shadowOf(vibrator).isVibrating());
    }

    @Test
    @Config(sdk = 33)
    public void backgroundSessionBellDoesNotVibrate() {
        client.setCurrentSession(first);
        Vibrator vibrator = (Vibrator) fixture.app.getSystemService(Context.VIBRATOR_SERVICE);
        vibrator.cancel();
        ReflectionHelpers.setStaticField(BellHandler.class, "instance", null);
        ShadowLooper.idleMainLooper(200, TimeUnit.MILLISECONDS);

        emit(second, "\007");
        ShadowLooper.idleMainLooper(200, TimeUnit.MILLISECONDS);
        assertFalse(Shadows.shadowOf(vibrator).isVibrating());

        emit(first, "\007");
        assertTrue(Shadows.shadowOf(vibrator).isVibrating());
    }

    private void setProperty(String key, Object value) {
        try (FileWriter writer = new FileWriter(TestProperties.file)) {
            writer.write(key + "=" + value);
        } catch (IOException e) {
            throw new AssertionError(e);
        }
        activity.getProperties().loadTermuxPropertiesFromDisk();
    }

    private TextView row(int position) {
        return (TextView) drawer.getAdapter().getView(position, null, drawer);
    }
}
