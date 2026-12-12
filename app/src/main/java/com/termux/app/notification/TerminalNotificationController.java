package com.termux.app.notification;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;

import com.termux.R;
import com.termux.app.TermuxActivity;
import com.termux.shared.logger.Logger;
import com.termux.shared.termux.TermuxConstants;
import com.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences;
import com.termux.shared.termux.settings.preferences.TermuxPreferenceConstants.TERMUX_APP;
import com.termux.terminal.TerminalNotification;
import com.termux.terminal.TerminalSession;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.UUID;

/** Service-owned notifications. No Activity or View is retained, including while the app is stopped. */
public final class TerminalNotificationController implements AutoCloseable {
    public static final String CHANNEL_ID = "termux_terminal_notifications";
    public static final String SILENT_CHANNEL_ID = "termux_terminal_notifications_silent";
    static final String TAG = "termux.osc99";
    static final String ACTION_ACTIVATE = TermuxConstants.TERMUX_PACKAGE_NAME + ".terminal_notification.ACTIVATE";
    static final String ACTION_DISMISS = TermuxConstants.TERMUX_PACKAGE_NAME + ".terminal_notification.DISMISS";
    private static final int MAX_NOTIFICATIONS = 32;
    private static final int MAX_PER_SESSION = 8;
    private static final String LOG_TAG = "TerminalNotification";
    private static WeakReference<TerminalNotificationController> sActive = new WeakReference<>(null);

    public interface Sessions {
        @Nullable TerminalSession find(String handle);
    }

    private final Context mContext;
    private final Sessions mSessions;
    private final NotificationManager mManager;
    @Nullable private final TermuxAppSharedPreferences mPreferences;
    private final LinkedHashMap<String, Entry> mEntries = new LinkedHashMap<>();
    private final SharedPreferences.OnSharedPreferenceChangeListener mPreferenceListener = (preferences, key) -> {
        if (TERMUX_APP.KEY_TERMINAL_NOTIFICATIONS_ENABLED.equals(key) && !enabled()) clear();
    };
    private String mVisibleSession;
    private boolean mVisible, mFocused;

    public TerminalNotificationController(Context context, Sessions sessions) {
        mContext = context.getApplicationContext();
        mSessions = sessions;
        mManager = (NotificationManager) mContext.getSystemService(Context.NOTIFICATION_SERVICE);
        mPreferences = TermuxAppSharedPreferences.build(mContext);
        // A bounded, tagged namespace avoids collisions with the service and plugin notifications,
        // and lets us remove leftovers after process death even on API 21 (no active-notification API).
        clear();
        ensureChannels();
        if (mPreferences != null) mPreferences.getSharedPreferences()
            .registerOnSharedPreferenceChangeListener(mPreferenceListener);
        sActive = new WeakReference<>(this);
    }

    private boolean enabled() {
        return mPreferences != null && mPreferences.areTerminalNotificationsEnabled();
    }

    public void setWindowState(@Nullable String handle, boolean visible, boolean focused) {
        mVisibleSession = handle;
        mVisible = visible;
        mFocused = visible && focused;
    }

    private boolean shouldShow(TerminalSession session, TerminalNotification notification) {
        boolean visible = mVisible && session.mHandle.equals(mVisibleSession);
        boolean focused = visible && mFocused;
        switch (notification.getOccasion()) {
            case UNFOCUSED: return !focused;
            case INVISIBLE: return !focused && !visible;
            default: return true;
        }
    }

    public void post(TerminalSession session, TerminalNotification notification) {
        if (!enabled() || !shouldShow(session, notification) || mManager == null
            || !NotificationManagerCompat.from(mContext).areNotificationsEnabled()) return;

        Entry previous = find(session.mHandle, notification.getId());
        int number;
        if (previous != null) {
            number = previous.number;
        } else {
            ArrayList<Entry> own = new ArrayList<>();
            for (Entry entry : mEntries.values()) if (entry.handle.equals(session.mHandle)) own.add(entry);
            if (own.size() >= MAX_PER_SESSION) remove(own.get(0));
            if (mEntries.size() >= MAX_NOTIFICATIONS) remove(mEntries.values().iterator().next());
            number = freeNumber();
        }
        Entry entry = new Entry(number, session.mHandle, notification);
        Intent click = intent(ACTION_ACTIVATE, entry);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT
            | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0);
        if (notification.isFocusOnActivate()) {
            click.setClass(mContext, TermuxActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            entry.click = PendingIntent.getActivity(mContext, 0, click, flags);
        } else {
            entry.click = PendingIntent.getBroadcast(mContext, 0, click, flags);
        }
        entry.dismiss = PendingIntent.getBroadcast(mContext, 0, intent(ACTION_DISMISS, entry), flags);
        boolean silent = notification.isSilent() || mPreferences.areTerminalNotificationsSilent();
        NotificationCompat.Builder builder = new NotificationCompat.Builder(mContext, silent ? SILENT_CHANNEL_ID : CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_service_notification)
            .setColor(0xFF607D8B)
            .setContentTitle(notification.getTitle())
            .setContentText(notification.getBody())
            .setContentIntent(entry.click)
            .setDeleteIntent(entry.dismiss)
            .setAutoCancel(true)
            .setPriority(silent ? NotificationCompat.PRIORITY_LOW : NotificationCompat.PRIORITY_HIGH)
            .setDefaults(silent ? 0 : Notification.DEFAULT_ALL)
            .setSilent(silent);
        if (notification.getBody() != null) builder.setStyle(new NotificationCompat.BigTextStyle().bigText(notification.getBody()));
        String sessionName = session.mSessionName;
        if (sessionName == null || sessionName.trim().isEmpty()) sessionName = session.getTitle();
        if (sessionName != null && !sessionName.trim().isEmpty()) builder.setSubText(sessionName);
        try {
            mManager.notify(TAG, number, builder.build());
            if (previous != null) forget(previous);
            mEntries.put(entry.token, entry);
        } catch (RuntimeException e) {
            entry.cancelIntents();
            Logger.logStackTraceWithMessage(LOG_TAG, "Unable to post terminal notification", e);
        }
    }

    private int freeNumber() {
        for (int number = 1; number <= MAX_NOTIFICATIONS; number++) {
            boolean used = false;
            for (Entry entry : mEntries.values()) if (entry.number == number) { used = true; break; }
            if (!used) return number;
        }
        throw new IllegalStateException("Notification limit was not enforced");
    }

    @Nullable
    private Entry find(String handle, @Nullable String id) {
        if (id == null) return null;
        for (Entry entry : mEntries.values()) {
            if (entry.handle.equals(handle) && id.equals(entry.notification.getId())) return entry;
        }
        return null;
    }

    private Intent intent(String action, Entry entry) {
        return new Intent(mContext, TerminalNotificationReceiver.class).setAction(action)
            .setData(new Uri.Builder().scheme("termux-notification").authority("event")
                .appendPath(entry.token).appendPath(action.equals(ACTION_ACTIVATE) ? "activate" : "dismiss").build());
    }

    public static boolean isActivation(Intent intent) {
        return intent != null && ACTION_ACTIVATE.equals(intent.getAction());
    }

    /** Consume once; old intents from a replaced card cannot activate its replacement. */
    @Nullable
    public TerminalSession activate(Intent intent) {
        if (!isActivation(intent)) return null;
        Entry entry = entryForIntent(intent);
        if (entry == null) return null;
        TerminalSession session = mSessions.find(entry.handle);
        remove(entry);
        if (session != null && entry.notification.isReportOnActivate() && session.hasChildProcess())
            session.write(entry.notification.getActivationReport());
        return entry.notification.isFocusOnActivate() ? session : null;
    }

    @Nullable
    private Entry entryForIntent(Intent intent) {
        Uri uri = intent.getData();
        if (uri == null || !"termux-notification".equals(uri.getScheme()) || !"event".equals(uri.getAuthority())
            || uri.getPathSegments().size() != 2) return null;
        String purpose = ACTION_ACTIVATE.equals(intent.getAction()) ? "activate" : "dismiss";
        if (!purpose.equals(uri.getLastPathSegment())) return null;
        return mEntries.get(uri.getPathSegments().get(0));
    }

    static void receive(Intent intent) {
        TerminalNotificationController active = sActive.get();
        if (active == null || intent == null) return;
        if (ACTION_DISMISS.equals(intent.getAction())) {
            Entry entry = active.entryForIntent(intent);
            if (entry != null) active.remove(entry);
        } else if (isActivation(intent)) {
            // A broadcast is only used for a=-focus. Foreground launches go directly to Activity.
            Entry entry = active.entryForIntent(intent);
            if (entry != null && !entry.notification.isFocusOnActivate()) active.activate(intent);
        }
    }

    public void withdraw(TerminalSession session, String id) {
        Entry entry = find(session.mHandle, id);
        if (entry != null) remove(entry);
    }

    public void forgetSession(String handle) {
        for (Entry entry : new ArrayList<>(mEntries.values())) if (entry.handle.equals(handle)) remove(entry);
    }

    private void forget(Entry entry) {
        mEntries.remove(entry.token);
        entry.cancelIntents();
    }

    private void remove(Entry entry) {
        forget(entry);
        if (mManager != null) mManager.cancel(TAG, entry.number);
    }

    private void clear() {
        for (Entry entry : mEntries.values()) entry.cancelIntents();
        mEntries.clear();
        if (mManager != null) for (int number = 1; number <= MAX_NOTIFICATIONS; number++) mManager.cancel(TAG, number);
    }

    private void ensureChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || mManager == null) return;
        NotificationChannel normal = new NotificationChannel(CHANNEL_ID,
            mContext.getString(R.string.terminal_notification_channel), NotificationManager.IMPORTANCE_HIGH);
        normal.setDescription(mContext.getString(R.string.terminal_notification_channel_description));
        normal.enableVibration(true);
        mManager.createNotificationChannel(normal);
        NotificationChannel silent = new NotificationChannel(SILENT_CHANNEL_ID,
            mContext.getString(R.string.terminal_notification_silent_channel), NotificationManager.IMPORTANCE_LOW);
        silent.setDescription(mContext.getString(R.string.terminal_notification_channel_description));
        silent.setSound(null, null);
        silent.enableVibration(false);
        mManager.createNotificationChannel(silent);
    }

    @Override
    public void close() {
        clear();
        if (mPreferences != null) mPreferences.getSharedPreferences()
            .unregisterOnSharedPreferenceChangeListener(mPreferenceListener);
        if (sActive.get() == this) sActive.clear();
    }

    private static final class Entry {
        final int number;
        final String token = UUID.randomUUID().toString();
        final String handle;
        final TerminalNotification notification;
        PendingIntent click, dismiss;

        Entry(int number, String handle, TerminalNotification notification) {
            this.number = number;
            this.handle = handle;
            this.notification = notification;
        }
        void cancelIntents() {
            if (click != null) click.cancel();
            if (dismiss != null) dismiss.cancel();
        }
    }
}
