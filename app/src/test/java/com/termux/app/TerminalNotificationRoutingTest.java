package com.termux.app;

import static org.junit.Assert.*;

import android.app.Application;
import android.app.Notification;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;

import com.termux.R;
import com.termux.app.notification.TerminalNotificationController;
import com.termux.app.terminal.TermuxTerminalSessionActivityClient;
import com.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences;
import com.termux.shared.termux.shell.TermuxShellManager;
import com.termux.shared.termux.shell.command.runner.terminal.TermuxSession;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalSession;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class, sdk = 28)
public class TerminalNotificationRoutingTest {
    private TerminalSessionTestFixture fixture;
    private Application app;
    private TermuxService service;
    private TerminalNotificationController notifications;
    private TermuxActivity activity;
    private RecordingClient client;
    private TerminalSession selected;
    private int selections;
    private TermuxShellManager shells;

    private final class RecordingClient extends TermuxTerminalSessionActivityClient {
        RecordingClient() { super(activity); }
        @Override public void setCurrentSession(TerminalSession session) { selected = session; selections++; }
        @Override public void setCurrentStoredSession() {}
        @Override public TerminalSession getCurrentStoredSessionOrLast() {
            TermuxSession last = service.getLastTermuxSession();
            return last == null ? null : last.getTerminalSession();
        }
        @Override public Integer getTerminalCursorStyle() { return TerminalEmulator.DEFAULT_TERMINAL_CURSOR_STYLE; }
    }

    @Before public void setup() {
        fixture = new TerminalSessionTestFixture();
        app = fixture.app;
        TermuxAppSharedPreferences preferences = TermuxAppSharedPreferences.build(app);
        preferences.setTerminalNotificationsEnabled(true);
        preferences.setTerminalNotificationsSilent(false);
        service = fixture.service;
        shells = fixture.shells;
        notifications = new TerminalNotificationController(app, service::getTerminalSessionForHandle);
        ReflectionHelpers.setField(service, "mTerminalNotifications", notifications);
        activity = Robolectric.buildActivity(TermuxActivity.class).get();
        activity.setTheme(R.style.Theme_TermuxActivity_DayNight_NoActionBar);
        activity.setContentView(R.layout.activity_termux);
        client = new RecordingClient();
        activity.mTermuxTerminalSessionActivityClient = client;
    }

    @After public void teardown() { notifications.close(); }

    private TerminalSession session() throws Exception {
        return fixture.session();
    }

    private void emit(TerminalSession session, String message) {
        TerminalSessionTestFixture.emit(session, "\033]99;;" + message + "\033\\");
    }

    private Intent postedClick() {
        NotificationManager manager = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
        Notification notification = Shadows.shadowOf(manager).getAllNotifications().get(0);
        return Shadows.shadowOf(notification.contentIntent).getSavedIntent();
    }

    @Test public void coldClickWaitsForBindingAndSelectsOriginalSession() throws Exception {
        TerminalSession source = session();
        session();
        emit(source, "cold");
        Intent click = postedClick();
        activity.onNewIntent(click);
        assertSame(click, activity.getIntent());
        assertEquals(0, selections);
        activity.onServiceConnected(new ComponentName(app, TermuxService.class), service.new LocalBinder());
        assertSame(source, selected);
        assertNull(activity.getIntent());
        assertEquals(1, selections);
        assertEquals(2, shells.mTermuxSessions.size());
    }

    @Test public void warmClickUsesNewIntentAndIsConsumedBeforeActivityRecreation() throws Exception {
        TerminalSession source = session();
        session();
        activity.mTermuxService = service;
        service.setTermuxTerminalSessionClient(client);
        emit(source, "warm");
        activity.onNewIntent(postedClick());
        assertSame(source, selected);
        assertNull(activity.getIntent());
        assertEquals(1, selections);
        assertTrue(Shadows.shadowOf((NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE))
            .getAllNotifications().isEmpty());
    }

    @Test public void missingSourceNeverCreatesReplacementShell() throws Exception {
        TerminalSession source = session();
        emit(source, "stale");
        Intent click = postedClick();
        shells.mTermuxSessions.clear();
        activity.setIntent(click);
        activity.onServiceConnected(new ComponentName(app, TermuxService.class), service.new LocalBinder());
        assertTrue(shells.mTermuxSessions.isEmpty());
        assertEquals(0, selections);
        assertTrue(activity.isFinishing());
        assertNull(activity.getIntent());
        assertNotSame(client, service.getTermuxTerminalSessionClient());
    }

    @Test public void staleColdClickShowsAnExistingSessionWithoutCreatingAnother() throws Exception {
        TerminalSession source = session();
        TerminalSession remaining = session();
        emit(source, "stale source");
        Intent click = postedClick();
        shells.mTermuxSessions.remove(0);
        activity.setIntent(click);
        activity.onServiceConnected(new ComponentName(app, TermuxService.class), service.new LocalBinder());
        assertSame(remaining, selected);
        assertEquals(1, shells.mTermuxSessions.size());
        assertFalse(activity.isFinishing());
    }

    @Test public void bothActivityAndServiceClientsDeliverNotificationsThroughSessionCallbacks() throws Exception {
        TerminalSession source = session();
        emit(source, "service");
        assertNotNull(postedClick());
        notifications.forgetSession(source.mHandle);
        activity.mTermuxService = service;
        service.setTermuxTerminalSessionClient(client);
        emit(source, "activity");
        assertNotNull(postedClick());
        notifications.forgetSession(source.mHandle);
        service.unsetTermuxTerminalSessionClient(client);
        emit(source, "background");
        assertNotNull(postedClick());
    }

    @Test public void resumedActivitySuppressesUnfocusedBeforeWindowFocusAndDuringTransientDialogs() throws Exception {
        TerminalSession source = session();
        TerminalSession other = session();
        activity.mTermuxService = service;
        service.setTermuxTerminalSessionClient(client);
        activity.mTerminalView = new com.termux.view.TerminalView(activity, null);
        activity.mTerminalView.attachSession(source);

        ReflectionHelpers.setField(activity, "mIsVisible", true);
        ReflectionHelpers.setField(activity, "mIsResumed", true);
        activity.updateTerminalNotificationWindowState();

        // Resumed entry before onWindowFocusChanged(true) suppresses o=unfocused for the active session.
        TerminalSessionTestFixture.emit(source, "\033]99;o=unfocused;entry\033\\");
        NotificationManager manager = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
        assertTrue(Shadows.shadowOf(manager).getAllNotifications().isEmpty());

        // Background session still notifies.
        TerminalSessionTestFixture.emit(other, "\033]99;o=invisible;other\033\\");
        assertEquals(1, Shadows.shadowOf(manager).getAllNotifications().size());
        notifications.forgetSession(other.mHandle);

        // Transient window focus loss while still resumed (dialog/IME) stays focused.
        activity.onWindowFocusChanged(false);
        TerminalSessionTestFixture.emit(source, "\033]99;o=unfocused;dialog\033\\");
        assertTrue(Shadows.shadowOf(manager).getAllNotifications().isEmpty());

        // Losing resumed state while still visible (split-screen) allows o=unfocused but not o=invisible.
        ReflectionHelpers.setField(activity, "mIsResumed", false);
        activity.updateTerminalNotificationWindowState();
        TerminalSessionTestFixture.emit(source, "\033]99;o=invisible;split-hidden\033\\");
        assertTrue(Shadows.shadowOf(manager).getAllNotifications().isEmpty());
        TerminalSessionTestFixture.emit(source, "\033]99;o=unfocused;split-unfocused\033\\");
        assertEquals(1, Shadows.shadowOf(manager).getAllNotifications().size());
    }

    @Test
    @Config(sdk = 33)
    public void multiResumeSplitScreenUsesTopResumedStateForUnfocusedOccasion() throws Exception {
        TerminalSession source = session();
        activity.mTermuxService = service;
        service.setTermuxTerminalSessionClient(client);
        activity.mTerminalView = new com.termux.view.TerminalView(activity, null);
        activity.mTerminalView.attachSession(source);

        ReflectionHelpers.setField(activity, "mIsVisible", true);
        ReflectionHelpers.setField(activity, "mIsResumed", true);
        activity.onTopResumedActivityChanged(true);

        NotificationManager manager = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
        TerminalSessionTestFixture.emit(source, "\033]99;o=unfocused;top-resumed\033\\");
        assertTrue(Shadows.shadowOf(manager).getAllNotifications().isEmpty());

        // In API 29+ split-screen, both activities remain resumed while the other becomes top-resumed.
        activity.onTopResumedActivityChanged(false);
        activity.onWindowFocusChanged(false);
        TerminalSessionTestFixture.emit(source, "\033]99;o=invisible;split-visible\033\\");
        assertTrue(Shadows.shadowOf(manager).getAllNotifications().isEmpty());
        TerminalSessionTestFixture.emit(source, "\033]99;o=unfocused;split-other-focused\033\\");
        assertEquals(1, Shadows.shadowOf(manager).getAllNotifications().size());
        notifications.forgetSession(source.mHandle);

        // Resuming as the unfocused split pane (never receiving onTopResumedActivityChanged) must stay unfocused.
        ReflectionHelpers.setField(activity, "mHasTopResumedState", false);
        ReflectionHelpers.setField(activity, "mIsTopResumed", false);
        Shadows.shadowOf(activity).setInMultiWindowMode(true);
        activity.updateTerminalNotificationWindowState();
        TerminalSessionTestFixture.emit(source, "\033]99;o=unfocused;split-resumed-unfocused\033\\");
        assertEquals(1, Shadows.shadowOf(manager).getAllNotifications().size());
        notifications.forgetSession(source.mHandle);

        // Pausing immediately drops focus even if WindowManager has not yet delivered onWindowFocusChanged(false).
        Shadows.shadowOf(activity).setInMultiWindowMode(false);
        activity.onWindowFocusChanged(true);
        ReflectionHelpers.setField(activity, "mIsResumed", false);
        activity.updateTerminalNotificationWindowState();
        TerminalSessionTestFixture.emit(source, "\033]99;o=unfocused;paused-before-focus-loss\033\\");
        assertEquals(1, Shadows.shadowOf(manager).getAllNotifications().size());
    }

    @Test public void invisibleColdConnectWithEmptySessionsFinishesWithoutClaimingServiceClient() {
        ReflectionHelpers.setField(activity, "mIsVisible", false);
        activity.onServiceConnected(new ComponentName(app, TermuxService.class), service.new LocalBinder());
        assertTrue(activity.isFinishing());
        assertNotSame(client, service.getTermuxTerminalSessionClient());
    }
}
