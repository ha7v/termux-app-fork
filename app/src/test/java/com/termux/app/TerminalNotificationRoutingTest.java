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
import com.termux.app.terminal.TermuxTerminalSessionServiceClient;
import com.termux.shared.shell.command.ExecutionCommand;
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
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import java.lang.reflect.Constructor;
import java.nio.charset.StandardCharsets;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class, sdk = 28)
public class TerminalNotificationRoutingTest {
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
        app = RuntimeEnvironment.getApplication();
        TermuxAppSharedPreferences preferences = TermuxAppSharedPreferences.build(app);
        preferences.setTerminalNotificationsEnabled(true);
        preferences.setTerminalNotificationsSilent(false);
        service = Robolectric.buildService(TermuxService.class).get();
        shells = new TermuxShellManager(app);
        ReflectionHelpers.setField(service, "mShellManager", shells);
        notifications = new TerminalNotificationController(app, service::getTerminalSessionForHandle);
        ReflectionHelpers.setField(service, "mTerminalNotifications", notifications);
        activity = Robolectric.buildActivity(TermuxActivity.class).get();
        activity.setTheme(R.style.Theme_TermuxActivity_DayNight_NoActionBar);
        activity.setContentView(R.layout.activity_termux);
        client = new RecordingClient();
        ReflectionHelpers.setField(activity, "mTermuxTerminalSessionActivityClient", client);
    }

    @After public void teardown() { notifications.close(); }

    private TerminalSession session() throws Exception {
        TerminalSession session = new TerminalSession("/unused", "/", new String[0], new String[0], 100,
            new TermuxTerminalSessionServiceClient(service));
        Constructor<TermuxSession> constructor = TermuxSession.class.getDeclaredConstructor(TerminalSession.class,
            ExecutionCommand.class, TermuxSession.TermuxSessionClient.class, boolean.class);
        constructor.setAccessible(true);
        shells.mTermuxSessions.add(constructor.newInstance(session, new ExecutionCommand(), service, false));
        ReflectionHelpers.setField(session, "mEmulator", new TerminalEmulator(session, 20, 4, 13, 15, 100,
            new TermuxTerminalSessionServiceClient(service)));
        return session;
    }

    private void emit(TerminalSession session, String message) {
        byte[] bytes = ("\033]99;;" + message + "\033\\").getBytes(StandardCharsets.UTF_8);
        session.getEmulator().append(bytes, bytes.length);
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
        ReflectionHelpers.setField(activity, "mTermuxService", service);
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
        ReflectionHelpers.setField(activity, "mTermuxService", service);
        service.setTermuxTerminalSessionClient(client);
        emit(source, "activity");
        assertNotNull(postedClick());
        notifications.forgetSession(source.mHandle);
        service.unsetTermuxTerminalSessionClient(client);
        emit(source, "background");
        assertNotNull(postedClick());
    }
}
