package com.termux.app.fragments.settings.termux;

import static org.junit.Assert.*;

import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.provider.Settings;

import androidx.appcompat.app.AppCompatActivity;
import androidx.preference.Preference;
import androidx.preference.SwitchPreferenceCompat;

import com.termux.R;
import com.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class, sdk = 28)
public class TerminalNotificationPreferencesTest {
    public static class Host extends AppCompatActivity {
        @Override protected void onCreate(Bundle state) {
            setTheme(R.style.Theme_TermuxApp_DayNight_DarkActionBar);
            super.onCreate(state);
        }
    }

    private final Context app = RuntimeEnvironment.getApplication();

    @After public void reset() {
        TermuxAppSharedPreferences preferences = TermuxAppSharedPreferences.build(app);
        preferences.setTerminalNotificationsEnabled(true);
        preferences.setTerminalNotificationsSilent(false);
    }

    @Test public void switchesPersistThroughExistingDataStoreAndDependencyFollowsEnableState() {
        reset();
        Host host = Robolectric.buildActivity(Host.class).setup().get();
        TerminalIOPreferencesFragment fragment = new TerminalIOPreferencesFragment();
        host.getSupportFragmentManager().beginTransaction().add(android.R.id.content, fragment).commitNow();
        SwitchPreferenceCompat enabled = fragment.findPreference("terminal_notifications_enabled");
        SwitchPreferenceCompat silent = fragment.findPreference("terminal_notifications_silent");
        assertNotNull(enabled);
        assertNotNull(silent);
        assertTrue(enabled.isChecked());
        assertFalse(silent.isChecked());
        silent.setChecked(true);
        assertTrue(TermuxAppSharedPreferences.build(app).areTerminalNotificationsSilent());
        enabled.setChecked(false);
        assertFalse(TermuxAppSharedPreferences.build(app).areTerminalNotificationsEnabled());
        assertFalse(silent.isEnabled());
        host.finish();
    }

    @Test public void systemSettingsEntryOpensAndroidNotificationPermissionPage() {
        Host host = Robolectric.buildActivity(Host.class).setup().get();
        TerminalIOPreferencesFragment fragment = new TerminalIOPreferencesFragment();
        host.getSupportFragmentManager().beginTransaction().add(android.R.id.content, fragment).commitNow();
        Preference settings = fragment.findPreference("terminal_notifications_system_settings");
        assertNotNull(settings);
        assertTrue(settings.getOnPreferenceClickListener().onPreferenceClick(settings));
        Intent intent = Shadows.shadowOf(host).getNextStartedActivity();
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, intent.getAction());
        assertEquals(app.getPackageName(), intent.getStringExtra(Settings.EXTRA_APP_PACKAGE));
        host.finish();
    }
}
