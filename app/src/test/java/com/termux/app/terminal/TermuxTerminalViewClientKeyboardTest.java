package com.termux.app.terminal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.app.Application;
import android.view.KeyEvent;
import android.view.View;

import com.termux.app.TermuxActivity;
import com.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences;
import com.termux.shared.termux.settings.preferences.TermuxPreferenceConstants.TERMUX_APP;
import com.termux.shared.termux.settings.properties.TermuxAppSharedProperties;
import com.termux.shared.view.KeyboardUtils;
import com.termux.view.TerminalViewClient;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.util.ReflectionHelpers;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class)
public class TermuxTerminalViewClientKeyboardTest {

    @Test
    public void virtualVolumeModifierQueriesNeverChangeHeldState() {
        TermuxActivity activity = Robolectric.buildActivity(TermuxActivity.class).get();
        ReflectionHelpers.setField(activity, "mProperties", TermuxAppSharedProperties.init(RuntimeEnvironment.getApplication()));
        TermuxTerminalViewClient client = new TermuxTerminalViewClient(activity, null);
        KeyEvent ctrl = new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_DOWN);
        KeyEvent fn = new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP);
        assertTrue(client.isVirtualModifierKey(ctrl.getKeyCode(), ctrl));
        assertTrue(client.isVirtualModifierKey(fn.getKeyCode(), fn));
        assertFalse(client.isVirtualModifierKey(KeyEvent.KEYCODE_C, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_C)));
        assertFalse(client.mVirtualControlKeyDown);
        assertFalse(client.mVirtualFnKeyDown);

        assertTrue(client.onKeyDown(ctrl.getKeyCode(), ctrl, null));
        KeyEvent up = KeyEvent.changeAction(ctrl, KeyEvent.ACTION_UP);
        assertTrue(client.isVirtualModifierKey(up.getKeyCode(), up));
        assertTrue(client.mVirtualControlKeyDown);
        assertTrue(client.onKeyUp(up.getKeyCode(), up));
        assertFalse(client.mVirtualControlKeyDown);
    }

    @Test
    public void keyboardModeFallsBackToLegacyPropertyUntilExplicitlySet() {
        TermuxAppSharedPreferences preferences = TermuxAppSharedPreferences.build(RuntimeEnvironment.getApplication());
        assertNotNull(preferences);
        assertFalse(preferences.isKeyboardModeSet());

        assertEquals(TERMUX_APP.VALUE_KEYBOARD_MODE_STANDARD, preferences.getKeyboardMode(false));
        assertEquals(TERMUX_APP.VALUE_KEYBOARD_MODE_SECURE, preferences.getKeyboardMode(true));

        preferences.setKeyboardMode(TERMUX_APP.VALUE_KEYBOARD_MODE_STANDARD);
        assertTrue(preferences.isKeyboardModeSet());
        assertEquals(TERMUX_APP.VALUE_KEYBOARD_MODE_STANDARD, preferences.getKeyboardMode(true));

        preferences.setKeyboardMode(TERMUX_APP.VALUE_KEYBOARD_MODE_IME);
        assertEquals(TERMUX_APP.VALUE_KEYBOARD_MODE_IME, preferences.getKeyboardMode(true));
    }

    @Test
    public void returningToTerminalViewRestoresDisableSoftKeyboardFlagsInNonImeModes() {
        Activity activity = Robolectric.buildActivity(Activity.class).create().get();
        View view = new View(activity);
        view.setFocusable(true);
        view.setFocusableInTouchMode(true);
        activity.setContentView(view);

        KeyboardUtils.clearDisableSoftKeyboardFlags(activity);
        assertFalse(KeyboardUtils.areDisableSoftKeyboardFlagsSet(activity));

        AtomicBoolean pendingShowRan = new AtomicBoolean(false);
        Runnable showRunnable = () -> pendingShowRan.set(true);
        view.postDelayed(showRunnable, 500);

        TermuxTerminalViewClient.restoreSoftKeyboardStateForTerminalView(
            activity, view, showRunnable, TerminalViewClient.KEYBOARD_MODE_STANDARD, true);
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS);

        assertTrue(KeyboardUtils.areDisableSoftKeyboardFlagsSet(activity));
        assertTrue(view.hasFocus());
        assertFalse(pendingShowRan.get());
    }

    @Test
    public void returningToTerminalViewKeepsWindowImeFocusableInImeModeAndWhenEnabled() {
        Activity activity = Robolectric.buildActivity(Activity.class).create().get();
        View view = new View(activity);
        view.setFocusable(true);
        view.setFocusableInTouchMode(true);
        activity.setContentView(view);

        KeyboardUtils.clearDisableSoftKeyboardFlags(activity);

        TermuxTerminalViewClient.restoreSoftKeyboardStateForTerminalView(
            activity, view, null, TerminalViewClient.KEYBOARD_MODE_IME, true);
        assertFalse(KeyboardUtils.areDisableSoftKeyboardFlagsSet(activity));

        // Focus listener must keep keyboard hidden for terminal view in disabled `ime` mode,
        // while still allowing the toolbar text input view to request the soft keyboard.
        assertFalse(TermuxTerminalViewClient.shouldShowSoftKeyboardOnFocusChange(
            true, false, false, true, true));
        assertTrue(TermuxTerminalViewClient.shouldShowSoftKeyboardOnFocusChange(
            false, true, false, true, true));
        assertTrue(TermuxTerminalViewClient.shouldShowSoftKeyboardOnFocusChange(
            true, false, false, false, false));
        assertFalse(TermuxTerminalViewClient.shouldShowSoftKeyboardOnFocusChange(
            true, false, true, false, true));

        TermuxTerminalViewClient.restoreSoftKeyboardStateForTerminalView(
            activity, view, null, TerminalViewClient.KEYBOARD_MODE_STANDARD, false);
        assertFalse(KeyboardUtils.areDisableSoftKeyboardFlagsSet(activity));
    }

    @Test
    public void restartInputOnlyTriggersWhenKeyboardModeChanges() {
        TermuxTerminalViewClient client = new TermuxTerminalViewClient(null, null);

        // Initial observation establishes baseline without restarting input.
        assertFalse(client.shouldRestartInputForKeyboardMode(TerminalViewClient.KEYBOARD_MODE_STANDARD));
        // Resuming with unchanged mode must not restart input.
        assertFalse(client.shouldRestartInputForKeyboardMode(TerminalViewClient.KEYBOARD_MODE_STANDARD));
        // Mode change triggers restart once.
        assertTrue(client.shouldRestartInputForKeyboardMode(TerminalViewClient.KEYBOARD_MODE_IME));
        assertFalse(client.shouldRestartInputForKeyboardMode(TerminalViewClient.KEYBOARD_MODE_IME));
        // Subsequent change (e.g. legacy property reload) triggers restart again.
        assertTrue(client.shouldRestartInputForKeyboardMode(TerminalViewClient.KEYBOARD_MODE_SECURE));
        assertFalse(client.shouldRestartInputForKeyboardMode(TerminalViewClient.KEYBOARD_MODE_SECURE));
    }

    @Test
    public void singleTapSoftKeyboardRespectsImeModeDisabledConfig() {
        assertTrue(TermuxTerminalViewClient.shouldShowSoftKeyboardOnSingleTap(false, false, false));
        assertTrue(TermuxTerminalViewClient.shouldShowSoftKeyboardOnSingleTap(false, true, false));
        assertFalse(TermuxTerminalViewClient.shouldShowSoftKeyboardOnSingleTap(true, false, true));
        // In `ime` mode FLAG_ALT_FOCUSABLE_IM is intentionally never set, so config must still gate single-tap show.
        assertFalse(TermuxTerminalViewClient.shouldShowSoftKeyboardOnSingleTap(false, true, true));
    }

}
