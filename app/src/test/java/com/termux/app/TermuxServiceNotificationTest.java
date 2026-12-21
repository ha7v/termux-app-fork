package com.termux.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import android.app.Application;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.PowerManager;

import com.termux.shared.notification.NotificationUtils;
import com.termux.shared.termux.TermuxConstants;
import com.termux.shared.termux.TermuxConstants.TERMUX_APP.TERMUX_SERVICE;
import com.termux.shared.termux.shell.TermuxShellManager;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowNotificationManager;
import org.robolectric.util.ReflectionHelpers;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class, sdk = {28, 33})
public class TermuxServiceNotificationTest {
    @Implements(NotificationManager.class)
    public static class BoundChannelManager extends ShadowNotificationManager {
        @Override @Implementation protected void deleteNotificationChannel(String id) {
            if ("bound".equals(id)) throw new SecurityException("Channel still has a foreground service");
            super.deleteNotificationChannel(id);
        }
    }

    private static Notification notification(TermuxService service) {
        return ReflectionHelpers.callInstanceMethod(service, "buildNotification");
    }

    @Test
    public void notificationActionsKeepTheirTargetsAndRejectSenderExtras() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        TermuxService service = Robolectric.buildService(TermuxService.class).get();
        ReflectionHelpers.setField(service, "mShellManager", new TermuxShellManager(app));
        Notification unlocked = notification(service);
        assertNotNull(unlocked);
        assertEquals(2, unlocked.actions.length);

        Intent fillIn = new Intent("unexpected.action").putExtra("unexpected", "value");
        unlocked.contentIntent.send(app, 0, fillIn);
        Intent open = Shadows.shadowOf(app).getNextStartedActivity();
        assertNotNull(open);
        assertEquals(new ComponentName(app, TermuxActivity.class), open.getComponent());
        assertNull(open.getAction());
        assertNull(open.getStringExtra("unexpected"));

        unlocked.actions[0].actionIntent.send(app, 0, fillIn);
        Intent exit = Shadows.shadowOf(app).getNextStartedService();
        assertNotNull(exit);
        assertEquals(new ComponentName(app, TermuxService.class), exit.getComponent());
        assertEquals(TERMUX_SERVICE.ACTION_STOP_SERVICE, exit.getAction());
        assertNull(exit.getStringExtra("unexpected"));

        unlocked.actions[1].actionIntent.send(app, 0, fillIn);
        Intent lock = Shadows.shadowOf(app).getNextStartedService();
        assertNotNull(lock);
        assertEquals(new ComponentName(app, TermuxService.class), lock.getComponent());
        assertEquals(TERMUX_SERVICE.ACTION_WAKE_LOCK, lock.getAction());
        assertNull(lock.getStringExtra("unexpected"));

        PowerManager manager = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
        ReflectionHelpers.setField(service, "mWakeLock",
            manager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "notification-test"));
        Notification locked = notification(service);
        assertEquals(unlocked.contentIntent, locked.contentIntent);
        assertEquals(unlocked.actions[0].actionIntent, locked.actions[0].actionIntent);
        assertNotEquals(unlocked.actions[1].actionIntent, locked.actions[1].actionIntent);
        locked.actions[1].actionIntent.send(app, 0, fillIn);
        Intent unlock = Shadows.shadowOf(app).getNextStartedService();
        assertNotNull(unlock);
        assertEquals(new ComponentName(app, TermuxService.class), unlock.getComponent());
        assertEquals(TERMUX_SERVICE.ACTION_WAKE_UNLOCK, unlock.getAction());
        assertNull(unlock.getStringExtra("unexpected"));
    }

    @Test
    @Config(sdk = 33, shadows = BoundChannelManager.class)
    public void boundChannelDoesNotPreventCleanupOfOtherLegacyChannels() {
        Application app = RuntimeEnvironment.getApplication();
        NotificationManager manager = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
        manager.createNotificationChannel(new NotificationChannel("bound", "Active", NotificationManager.IMPORTANCE_LOW));
        manager.createNotificationChannel(new NotificationChannel("unused", "Old", NotificationManager.IMPORTANCE_LOW));
        NotificationUtils.deleteNotificationChannels(app, "bound", "unused");
        assertNotNull(manager.getNotificationChannel("bound"));
        assertNull(manager.getNotificationChannel("unused"));
    }

    @Test
    public void foregroundServicesMoveToFreshSilentChannelsAndDeleteLegacyOnes() {
        Application app = RuntimeEnvironment.getApplication();
        NotificationManager manager = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
        for (String legacy : new String[]{"termux_notification_channel", "termux_run_command_notification_channel"}) {
            NotificationChannel old = new NotificationChannel(legacy, "Legacy", NotificationManager.IMPORTANCE_HIGH);
            old.enableVibration(true);
            manager.createNotificationChannel(old);
        }

        TermuxService service = Robolectric.buildService(TermuxService.class).get();
        ReflectionHelpers.setField(service, "mShellManager", new TermuxShellManager(app));
        ReflectionHelpers.callInstanceMethod(service, "runStartForeground");
        assertEquals("termux_notification_channel_v2", Shadows.shadowOf(service).getLastForegroundNotification().getChannelId());
        assertNull(manager.getNotificationChannel("termux_notification_channel"));

        RunCommandService commands = Robolectric.buildService(RunCommandService.class).get();
        ReflectionHelpers.callInstanceMethod(commands, "runStartForeground");
        assertEquals("termux_run_command_notification_channel_v2",
            Shadows.shadowOf(commands).getLastForegroundNotification().getChannelId());
        assertNull(manager.getNotificationChannel("termux_run_command_notification_channel"));
        for (String id : new String[]{TermuxConstants.TERMUX_APP_NOTIFICATION_CHANNEL_ID,
            TermuxConstants.TERMUX_RUN_COMMAND_NOTIFICATION_CHANNEL_ID}) {
            NotificationChannel channel = manager.getNotificationChannel(id);
            assertNotNull(channel);
            assertEquals(NotificationManager.IMPORTANCE_LOW, channel.getImportance());
            assertNull(channel.getSound());
            assertFalse(channel.shouldVibrate());
        }
    }

    @Test
    public void foregroundServiceNotificationAndChannelAreExplicitlySilent() {
        Application app = RuntimeEnvironment.getApplication();
        TermuxService service = Robolectric.buildService(TermuxService.class).get();
        ReflectionHelpers.setField(service, "mShellManager", new TermuxShellManager(app));
        ReflectionHelpers.callInstanceMethod(service, "setupNotificationChannel");

        Notification notification = notification(service);
        assertNotNull(notification);
        assertEquals(Notification.FLAG_ONLY_ALERT_ONCE, notification.flags & Notification.FLAG_ONLY_ALERT_ONCE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            assertEquals(TermuxConstants.TERMUX_APP_NOTIFICATION_CHANNEL_ID + ":silent", notification.getGroup());
            assertNotEquals("silent", notification.getGroup());
            assertEquals(Notification.GROUP_ALERT_SUMMARY, notification.getGroupAlertBehavior());
            NotificationManager manager = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
            NotificationChannel channel = manager.getNotificationChannel(TermuxConstants.TERMUX_APP_NOTIFICATION_CHANNEL_ID);
            assertNotNull(channel);
            assertEquals(NotificationManager.IMPORTANCE_LOW, channel.getImportance());
            assertNull(channel.getSound());
            assertEquals(false, channel.shouldVibrate());
        }
    }
}
