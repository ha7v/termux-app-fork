package com.termux.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import android.app.Application;
import android.app.Notification;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.PowerManager;

import com.termux.shared.termux.TermuxConstants.TERMUX_APP.TERMUX_SERVICE;
import com.termux.shared.termux.shell.TermuxShellManager;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class, sdk = {28, 33})
public class TermuxServiceNotificationTest {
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
}
