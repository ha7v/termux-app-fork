package com.termux.app.fragments.settings.termux;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;

import androidx.annotation.Keep;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationManagerCompat;
import androidx.preference.Preference;
import androidx.preference.PreferenceDataStore;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceManager;

import com.termux.R;
import com.termux.shared.logger.Logger;
import com.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences;
import com.termux.shared.termux.settings.properties.TermuxAppSharedProperties;

@Keep
public class TerminalIOPreferencesFragment extends PreferenceFragmentCompat {

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
        Context context = getContext();
        if (context == null) return;

        PreferenceManager preferenceManager = getPreferenceManager();
        preferenceManager.setPreferenceDataStore(TerminalIOPreferencesDataStore.getInstance(context));

        setPreferencesFromResource(R.xml.termux_terminal_io_preferences, rootKey);
        Preference systemSettings = findPreference("terminal_notifications_system_settings");
        if (systemSettings != null) systemSettings.setOnPreferenceClickListener(preference -> {
            Intent intent = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.getPackageName())
                : new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + context.getPackageName()));
            try {
                startActivity(intent);
            } catch (ActivityNotFoundException e) {
                Intent fallback = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + context.getPackageName()));
                try {
                    startActivity(fallback);
                } catch (ActivityNotFoundException e2) {
                    Logger.logStackTraceWithMessage("TerminalIOPreferences", "Unable to open notification settings", e2);
                }
            }
            return true;
        });
    }

    @Override
    public void onResume() {
        super.onResume();
        Context context = getContext();
        Preference systemSettings = findPreference("terminal_notifications_system_settings");
        if (context != null && systemSettings != null) systemSettings.setSummary(
            NotificationManagerCompat.from(context).areNotificationsEnabled()
                ? R.string.terminal_notifications_system_settings_summary
                : R.string.terminal_notifications_system_settings_blocked);
    }

}

class TerminalIOPreferencesDataStore extends PreferenceDataStore {

    private final TermuxAppSharedPreferences mPreferences;

    private static TerminalIOPreferencesDataStore mInstance;

    private TerminalIOPreferencesDataStore(Context context) {
        Context appContext = context.getApplicationContext();
        mPreferences = TermuxAppSharedPreferences.build(appContext != null ? appContext : context, true);
    }

    public static synchronized TerminalIOPreferencesDataStore getInstance(Context context) {
        if (mInstance == null) {
            mInstance = new TerminalIOPreferencesDataStore(context);
        }
        return mInstance;
    }



    @Override
    public void putBoolean(String key, boolean value) {
        if (mPreferences == null) return;
        if (key == null) return;

        switch (key) {
            case "terminal_notifications_enabled":
                mPreferences.setTerminalNotificationsEnabled(value);
                break;
            case "terminal_notifications_silent":
                mPreferences.setTerminalNotificationsSilent(value);
                break;
            case "soft_keyboard_enabled":
                    mPreferences.setSoftKeyboardEnabled(value);
                break;
            case "soft_keyboard_enabled_only_if_no_hardware":
                mPreferences.setSoftKeyboardEnabledOnlyIfNoHardware(value);
                break;
            default:
                break;
        }
    }

    @Override
    public boolean getBoolean(String key, boolean defValue) {
        if (mPreferences == null || key == null) return false;

        switch (key) {
            case "terminal_notifications_enabled":
                return mPreferences.areTerminalNotificationsEnabled();
            case "terminal_notifications_silent":
                return mPreferences.areTerminalNotificationsSilent();
            case "soft_keyboard_enabled":
                return mPreferences.isSoftKeyboardEnabled();
            case "soft_keyboard_enabled_only_if_no_hardware":
                return mPreferences.isSoftKeyboardEnabledOnlyIfNoHardware();
            default:
                return false;
        }
    }

    @Override
    public void putString(String key, @Nullable String value) {
        if (mPreferences == null) return;
        if (key == null) return;

        switch (key) {
            case "keyboard_mode":
                if (value != null) {
                    mPreferences.setKeyboardMode(value);
                }
                break;
            case "ctrl_v_paste":
                if (value != null) {
                    mPreferences.setCtrlVPasteMode(value);
                }
                break;
            default:
                break;
        }
    }

    @Nullable
    @Override
    public String getString(String key, @Nullable String defValue) {
        if (mPreferences == null || key == null) return defValue;

        switch (key) {
            case "keyboard_mode": {
                TermuxAppSharedProperties properties = TermuxAppSharedProperties.getProperties();
                return mPreferences.getKeyboardMode(properties != null && properties.isEnforcingCharBasedInput());
            }
            case "ctrl_v_paste":
                return mPreferences.getCtrlVPasteMode();
            default:
                return defValue;
        }
    }

}
