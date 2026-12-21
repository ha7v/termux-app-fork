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
import android.service.notification.StatusBarNotification;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;

import com.termux.R;
import com.termux.app.TermuxActivity;
import com.termux.shared.logger.Logger;
import com.termux.shared.notification.NotificationUtils;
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
    public static final String SILENT_CHANNEL_ID = "termux_terminal_notifications_silent_v2";
    static final String TAG = "termux.osc99";
    static final String ACTION_ACTIVATE = TermuxConstants.TERMUX_PACKAGE_NAME + ".terminal_notification.ACTIVATE";
    static final String ACTION_DISMISS = TermuxConstants.TERMUX_PACKAGE_NAME + ".terminal_notification.DISMISS";
    private static final int MAX_NOTIFICATIONS = 32;
    private static final int MAX_PER_SESSION = 8;
    private static final String LOG_TAG = "TerminalNotification";
    private static volatile WeakReference<TerminalNotificationController> sActive = new WeakReference<>(null);

    public interface Sessions {
        @Nullable TerminalSession find(String handle);
    }

    private final Object mLock = new Object();
    private final Context mContext;
    private final Sessions mSessions;
    private final NotificationManager mManager;
    @Nullable private final TermuxAppSharedPreferences mPreferences;
    private final LinkedHashMap<String, Entry> mEntries = new LinkedHashMap<>();
    private final SharedPreferences.OnSharedPreferenceChangeListener mPreferenceListener = (preferences, key) -> {
        if (TERMUX_APP.KEY_TERMINAL_NOTIFICATIONS_ENABLED.equals(key) && !enabled()) clear();
    };
    private String mVisibleSession;
    private boolean mVisible, mFocused, mClosed;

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
        synchronized (mLock) {
            mVisibleSession = handle;
            mVisible = visible;
            mFocused = visible && focused;
        }
    }

    private boolean shouldShowLocked(TerminalSession session, TerminalNotification notification) {
        boolean visible = mVisible && session.mHandle.equals(mVisibleSession);
        boolean focused = visible && mFocused;
        switch (notification.getOccasion()) {
            case UNFOCUSED: return !focused;
            case INVISIBLE: return !focused && !visible;
            default: return true;
        }
    }

    public void post(TerminalSession session, TerminalNotification notification) {
        if (!enabled() || mManager == null) return;
        boolean notificationsEnabled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N
            ? mManager.areNotificationsEnabled() : NotificationManagerCompat.from(mContext).areNotificationsEnabled();
        if (!notificationsEnabled) return;

        // Quick unlocked check before allocating PendingIntents; re-verified under mLock below.
        synchronized (mLock) {
            if (mClosed || !shouldShowLocked(session, notification)) return;
        }

        // notify() can silently drop a blocked channel. Check before allocating intents or
        // replacing an existing card (including a same-id card on the other channel).
        boolean silent = notification.isSilent() || mPreferences.areTerminalNotificationsSilent();
        String channelId = silent ? SILENT_CHANNEL_ID : CHANNEL_ID;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = mManager.getNotificationChannel(channelId);
            if (channel != null && channel.getImportance() == NotificationManager.IMPORTANCE_NONE) return;
        }

        // Build PendingIntents and Notification outside mLock so AMS Binder IPCs never block
        // state transitions or leak evicted entries if PendingIntent creation throws.
        Entry entry = new Entry(session.mHandle, notification);
        final Notification built;
        try {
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

            NotificationCompat.Builder builder = new NotificationCompat.Builder(mContext, channelId)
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
            built = builder.build();
        } catch (RuntimeException e) {
            entry.cancelIntents();
            Logger.logStackTraceWithMessage(LOG_TAG, "Unable to build terminal notification", e);
            return;
        }

        Entry replaced = null;
        boolean posted = false;
        synchronized (mLock) {
            if (!mClosed && enabled() && shouldShowLocked(session, notification)) {
                replaced = findLocked(session.mHandle, notification.getId());
                int number;
                if (replaced != null) {
                    number = replaced.number;
                } else {
                    ArrayList<Entry> own = new ArrayList<>();
                    for (Entry existing : mEntries.values()) if (existing.handle.equals(session.mHandle)) own.add(existing);
                    if (own.size() >= MAX_PER_SESSION) {
                        replaced = own.get(0);
                        number = replaced.number;
                    } else if (mEntries.size() >= MAX_NOTIFICATIONS) {
                        replaced = mEntries.values().iterator().next();
                        number = replaced.number;
                    } else {
                        number = freeNumberLocked();
                    }
                }
                entry.number = number;
                try {
                    mManager.notify(TAG, number, built);
                    if (replaced != null) mEntries.remove(replaced.token);
                    mEntries.put(entry.token, entry);
                    posted = true;
                } catch (RuntimeException e) {
                    Logger.logStackTraceWithMessage(LOG_TAG, "Unable to post terminal notification", e);
                }
            }
        }

        if (posted) {
            if (replaced != null) replaced.cancelIntents();
        } else {
            entry.cancelIntents();
        }
    }

    private int freeNumberLocked() {
        for (int number = 1; number <= MAX_NOTIFICATIONS; number++) {
            boolean used = false;
            for (Entry entry : mEntries.values()) if (entry.number == number) { used = true; break; }
            if (!used) return number;
        }
        throw new IllegalStateException("Notification limit was not enforced");
    }

    @Nullable
    private Entry findLocked(String handle, @Nullable String id) {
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
        Entry entry;
        synchronized (mLock) {
            entry = entryForIntentLocked(intent);
            if (entry == null) return null;
            mEntries.remove(entry.token);
            if (mManager != null) mManager.cancel(TAG, entry.number);
        }
        entry.cancelIntents();
        TerminalSession session = mSessions.find(entry.handle);
        if (session != null && entry.notification.isReportOnActivate() && session.hasChildProcess())
            session.writeProtocolReply(entry.notification.getActivationReport());
        return entry.notification.isFocusOnActivate() ? session : null;
    }

    @Nullable
    private Entry entryForIntentLocked(Intent intent) {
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
            Entry entry;
            synchronized (active.mLock) {
                entry = active.entryForIntentLocked(intent);
                if (entry != null) {
                    active.mEntries.remove(entry.token);
                    if (active.mManager != null) active.mManager.cancel(TAG, entry.number);
                }
            }
            if (entry != null) entry.cancelIntents();
        } else if (isActivation(intent)) {
            // A broadcast is only used for a=-focus. Foreground launches go directly to Activity.
            boolean shouldActivate;
            synchronized (active.mLock) {
                Entry entry = active.entryForIntentLocked(intent);
                shouldActivate = entry != null && !entry.notification.isFocusOnActivate();
            }
            if (shouldActivate) active.activate(intent);
        }
    }

    public void withdraw(TerminalSession session, String id) {
        Entry entry;
        synchronized (mLock) {
            entry = findLocked(session.mHandle, id);
            if (entry != null) {
                mEntries.remove(entry.token);
                if (mManager != null) mManager.cancel(TAG, entry.number);
            }
        }
        if (entry != null) entry.cancelIntents();
    }

    public void forgetSession(String handle) {
        ArrayList<Entry> removed = new ArrayList<>();
        synchronized (mLock) {
            for (Entry entry : new ArrayList<>(mEntries.values())) {
                if (entry.handle.equals(handle)) {
                    mEntries.remove(entry.token);
                    if (mManager != null) mManager.cancel(TAG, entry.number);
                    removed.add(entry);
                }
            }
        }
        for (Entry entry : removed) entry.cancelIntents();
    }

    private void clear() {
        ArrayList<Entry> removed;
        synchronized (mLock) {
            removed = new ArrayList<>(mEntries.values());
            mEntries.clear();
            if (mManager != null) {
                // Explicitly cancel tracked slots first so FIFO ordering cancels any in-flight notify()
                // not yet visible to getActiveNotifications(), then sweep leftover cards from prior runs.
                for (Entry entry : removed) mManager.cancel(TAG, entry.number);
                cancelAllActiveNotificationsLocked();
            }
        }
        for (Entry entry : removed) entry.cancelIntents();
    }

    private void cancelAllActiveNotificationsLocked() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                StatusBarNotification[] active = mManager.getActiveNotifications();
                if (active != null) {
                    for (StatusBarNotification sbn : active) {
                        if (sbn != null && TAG.equals(sbn.getTag())) {
                            mManager.cancel(TAG, sbn.getId());
                        }
                    }
                    return;
                }
            } catch (RuntimeException e) {
                Logger.logStackTraceWithMessage(LOG_TAG, "Unable to query active notifications", e);
            }
        }
        for (int number = 1; number <= MAX_NOTIFICATIONS; number++) mManager.cancel(TAG, number);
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
        NotificationUtils.deleteNotificationChannels(mContext, "termux_terminal_notifications_silent");
    }

    @Override
    public void close() {
        synchronized (mLock) {
            mClosed = true;
        }
        clear();
        if (mPreferences != null) mPreferences.getSharedPreferences()
            .unregisterOnSharedPreferenceChangeListener(mPreferenceListener);
        if (sActive.get() == this) sActive.clear();
    }

    private static final class Entry {
        int number;
        final String token = UUID.randomUUID().toString();
        final String handle;
        final TerminalNotification notification;
        PendingIntent click, dismiss;

        Entry(String handle, TerminalNotification notification) {
            this.handle = handle;
            this.notification = notification;
        }
        void cancelIntents() {
            if (click != null) click.cancel();
            if (dismiss != null) dismiss.cancel();
        }
    }
}
