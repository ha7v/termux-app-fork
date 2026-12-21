package com.termux.app.notification;

import static org.junit.Assert.*;

import android.app.Application;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import com.termux.app.TermuxActivity;
import com.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalNotification;
import com.termux.terminal.TerminalOutput;
import com.termux.terminal.TerminalSession;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowNotificationManager;
import org.robolectric.util.ReflectionHelpers;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class, sdk = {23, 28, 33})
public class TerminalNotificationControllerTest {
    private Application app;
    private NotificationManager manager;
    private ShadowNotificationManager shadow;
    private TerminalNotificationController controller;
    private TermuxAppSharedPreferences preferences;
    private final Map<String, TerminalSession> sessions = new HashMap<>();

    @Before
    public void setup() {
        app = RuntimeEnvironment.getApplication();
        manager = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
        shadow = Shadows.shadowOf(manager);
        preferences = TermuxAppSharedPreferences.build(app);
        assertNotNull(preferences);
        preferences.setTerminalNotificationsEnabled(true);
        preferences.setTerminalNotificationsSilent(false);
        controller = new TerminalNotificationController(app, sessions::get);
    }

    @After public void teardown() { controller.close(); }

    private TerminalSession session() {
        TerminalSession session = new TerminalSession("/unused", "/", new String[0], new String[0], 100, null);
        sessions.put(session.mHandle, session);
        return session;
    }

    private TerminalNotification notification(String data) {
        List<TerminalNotification> result = new ArrayList<>();
        TerminalOutput output = new TerminalOutput() {
            @Override public void write(byte[] bytes, int offset, int count) {}
            @Override public void titleChanged(String oldTitle, String newTitle) {}
            @Override public void onCopyTextToClipboard(String text) {}
            @Override public void onPasteTextFromClipboard() {}
            @Override public void onBell() {}
            @Override public void onColorsChanged() {}
            @Override public void onNotification(TerminalNotification value) { result.add(value); }
        };
        TerminalEmulator emulator = new TerminalEmulator(output, 20, 4, 13, 15, 100, null);
        byte[] bytes = ("\033]99;" + data + "\033\\").getBytes(StandardCharsets.UTF_8);
        emulator.append(bytes, bytes.length);
        assertEquals(1, result.size());
        return result.get(0);
    }

    private Notification card(int number) { return shadow.getNotification(TerminalNotificationController.TAG, number); }
    private Intent click(Notification card) throws Exception {
        card.contentIntent.send();
        return Shadows.shadowOf(app).getNextStartedActivity();
    }

    @Test public void backgroundNotificationHasTextAndDirectImmutableActivityIntent() throws Exception {
        TerminalSession session = session();
        controller.post(session, notification(";Agent complete"));
        Notification card = card(1);
        assertNotNull(card);
        assertEquals("Agent complete", card.extras.getCharSequence(Notification.EXTRA_TITLE));
        assertNull(card.extras.getCharSequence(Notification.EXTRA_TEXT));
        assertEquals(TermuxActivity.class.getName(), Shadows.shadowOf(card.contentIntent).getSavedIntent().getComponent().getClassName());
        card.contentIntent.send(app, 0, new Intent("wrong").putExtra("unexpected", true));
        Intent opened = Shadows.shadowOf(app).getNextStartedActivity();
        assertNull(opened.getExtras());
        assertEquals(TerminalNotificationController.ACTION_ACTIVATE, opened.getAction());
        assertSame(session, controller.activate(opened));
        assertNull(card(1));
        assertNull(controller.activate(opened));
    }

    @Test public void titleAndBodyRenderSeparatelyAndExpandToFullBody() {
        TerminalSession session = session();
        controller.post(session, notification("i=done:d=0;Agent complete\033\\\033]99;i=done:p=body;Tests passed"));
        Notification card = card(1);
        assertEquals("Agent complete", card.extras.getCharSequence(Notification.EXTRA_TITLE));
        assertEquals("Tests passed", card.extras.getCharSequence(Notification.EXTRA_TEXT));
        assertEquals("Tests passed", card.extras.getCharSequence(Notification.EXTRA_BIG_TEXT));
    }

    @Test
    @Config(sdk = {28, 33})
    public void androidPermissionBlockPreventsPosting() {
        shadow.setNotificationsEnabled(false);
        controller.post(session(), notification(";blocked"));
        assertNull(card(1));
    }

    @Test
    @Config(sdk = {28, 33})
    public void permissionBlockDoesNotInvalidateAnExistingAction() throws Exception {
        TerminalSession session = session();
        controller.post(session, notification("i=task;original"));
        Notification original = card(1);
        shadow.setNotificationsEnabled(false);
        controller.post(session, notification("i=task;blocked update"));
        assertSame(session, controller.activate(click(original)));
    }

    @Test
    @Config(sdk = {28, 33})
    public void blockedChannelCannotReplaceSameIdOrEvictAnEnabledCardAtCapacity() throws Exception {
        TerminalSession session = session();
        for (int i = 1; i <= 8; i++) controller.post(session, notification("i=n" + i + ";card " + i));
        Notification oldest = card(1), latest = card(8);
        manager.getNotificationChannel(TerminalNotificationController.SILENT_CHANNEL_ID)
            .setImportance(NotificationManager.IMPORTANCE_NONE);

        controller.post(session, notification("i=n8:s=c2lsZW50;blocked update"));
        preferences.setTerminalNotificationsSilent(true);
        controller.post(session, notification("i=n9;blocked overflow"));
        assertEquals(8, shadow.getAllNotifications().size());
        assertEquals(oldest.contentIntent, card(1).contentIntent);
        assertEquals(latest.contentIntent, card(8).contentIntent);
        // The originals must remain actionable, not just visible with cancelled intents.
        assertSame(session, controller.activate(click(oldest)));
        assertSame(session, controller.activate(click(latest)));
    }

    @Test
    @Config(sdk = {28, 33})
    public void blockedNormalChannelDoesNotTakeASlotFromSilentNotifications() throws Exception {
        TerminalSession session = session();
        manager.getNotificationChannel(TerminalNotificationController.CHANNEL_ID)
            .setImportance(NotificationManager.IMPORTANCE_NONE);
        controller.post(session, notification(";blocked"));
        assertNull(card(1));
        controller.post(session, notification("i=task:s=c2lsZW50;quiet"));
        Notification quiet = card(1);
        assertNotNull(quiet);
        controller.post(session, notification("i=task;blocked replacement"));
        assertSame(session, controller.activate(click(quiet)));
    }

    @Test
    @Config(sdk = {28, 33})
    public void newSilentChannelReplacesLegacyChannelButKeepsNormalChannelSettings() {
        controller.close();
        String legacyId = "termux_terminal_notifications_silent";
        NotificationChannel old = new NotificationChannel(legacyId, "Legacy", NotificationManager.IMPORTANCE_HIGH);
        old.enableVibration(true);
        manager.createNotificationChannel(old);
        manager.getNotificationChannel(TerminalNotificationController.CHANNEL_ID)
            .setImportance(NotificationManager.IMPORTANCE_NONE);
        controller = new TerminalNotificationController(app, sessions::get);
        assertNull(manager.getNotificationChannel(legacyId));
        assertEquals("termux_terminal_notifications_silent_v2", TerminalNotificationController.SILENT_CHANNEL_ID);
        NotificationChannel silent = manager.getNotificationChannel(TerminalNotificationController.SILENT_CHANNEL_ID);
        assertEquals(NotificationManager.IMPORTANCE_LOW, silent.getImportance());
        assertNull(silent.getSound());
        assertFalse(silent.shouldVibrate());
        assertEquals(NotificationManager.IMPORTANCE_NONE,
            manager.getNotificationChannel(TerminalNotificationController.CHANNEL_ID).getImportance());
    }

    @Test public void conditionsArePerSessionAndVisibleUnfocusedIsNotInvisible() {
        TerminalSession a = session(), b = session();
        controller.setWindowState(a.mHandle, true, true);
        controller.post(a, notification("o=unfocused;hidden"));
        assertNull(card(1));
        controller.post(b, notification("o=invisible;other session"));
        assertNotNull(card(1));
        controller.setWindowState(a.mHandle, true, false);
        controller.post(a, notification("o=invisible;still visible"));
        assertNull(card(2));
        controller.post(a, notification("o=unfocused;visible but unfocused"));
        assertNotNull(card(2));
        controller.setWindowState(a.mHandle, false, false);
        controller.post(a, notification("o=invisible;background"));
        assertNotNull(card(3));
    }

    @Test public void anonymousCardsStayIndependentAndSameIdIsScopedBySession() throws Exception {
        TerminalSession a = session(), b = session();
        controller.post(a, notification(";one"));
        controller.post(a, notification(";two"));
        assertNotEquals(card(1).contentIntent, card(2).contentIntent);
        controller.post(a, notification("i=task;old"));
        Notification old = card(3);
        Intent oldIntent = Shadows.shadowOf(old.contentIntent).getSavedIntent();
        controller.post(a, notification("i=task;new"));
        Notification updated = card(3);
        assertEquals("new", updated.extras.getCharSequence(Notification.EXTRA_TITLE));
        assertEquals(0, updated.flags & Notification.FLAG_ONLY_ALERT_ONCE);
        assertNotEquals(old.contentIntent, updated.contentIntent);
        assertNull(controller.activate(oldIntent));
        assertNotNull(card(3));
        controller.post(b, notification("i=task;other"));
        assertNotNull(card(4));
        assertSame(b, controller.activate(click(card(4))));
        assertSame(a, controller.activate(click(updated)));
    }

    @Test public void dismissDoesNotReportActivationAndNoFocusClickStaysInBackground() throws Exception {
        TerminalSession session = session();
        ReflectionHelpers.setField(session, "mShellPid", 42);
        controller.post(session, notification("a=report,-focus;done"));
        Notification card = card(1);
        assertTrue(Shadows.shadowOf(card.contentIntent).isBroadcastIntent());
        deliverBroadcast(card.deleteIntent);
        assertNull(card(1));
        assertEquals("", queuedInput(session));
        assertNull(Shadows.shadowOf(app).getNextStartedActivity());
        controller.post(session, notification("i=task:a=report,-focus;done again"));
        deliverBroadcast(card(1).contentIntent);
        assertEquals("\033]99;i=task;\033\\", queuedInput(session));
        assertNull(card(1));
        assertNull(Shadows.shadowOf(app).getNextStartedActivity());
    }

    @Test public void postAfterCloseIsIgnoredAndActivationReportPreservesScrollbackPosition() throws Exception {
        TerminalSession scrolled = com.termux.terminal.TerminalViewTestSession.create(20, 4);
        sessions.put(scrolled.mHandle, scrolled);
        byte[] lines = "0\r\n1\r\n2\r\n3\r\n4\r\n5\r\n6\r\n7\r\n".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        scrolled.getEmulator().append(lines, lines.length);
        scrolled.getEmulator().setTopRow(-3);

        controller.post(scrolled, notification("i=scroll:a=report,-focus;done"));
        deliverBroadcast(card(1).contentIntent);
        assertEquals("\033]99;i=scroll;\033\\", queuedInput(scrolled));
        assertEquals("Protocol activation report must not yank scrolled-up viewport back to bottom",
            -3, scrolled.getEmulator().getTopRow());

        controller.close();
        controller.post(scrolled, notification(";late after close"));
        assertNull("Controller must ignore late notifications after close()", card(1));
    }

    private void deliverBroadcast(PendingIntent intent) throws Exception {
        assertTrue(Shadows.shadowOf(intent).isBroadcastIntent());
        Intent delivered = Shadows.shadowOf(intent).getSavedIntent();
        assertEquals(new ComponentName(app, TerminalNotificationReceiver.class), delivered.getComponent());
        assertFalse(app.getPackageManager().getReceiverInfo(delivered.getComponent(), 0).exported);
        // Robolectric records explicit manifest broadcasts but does not instantiate their receiver.
        intent.send();
        new TerminalNotificationReceiver().onReceive(app, delivered);
    }

    private String queuedInput(TerminalSession session) {
        Object queue = ReflectionHelpers.getField(session, "mTerminalToProcessIOQueue");
        byte[] bytes = new byte[1024];
        int count = ReflectionHelpers.callInstanceMethod(queue, "read",
            ReflectionHelpers.ClassParameter.from(byte[].class, bytes), ReflectionHelpers.ClassParameter.from(boolean.class, false));
        return count <= 0 ? "" : new String(bytes, 0, count, StandardCharsets.UTF_8);
    }

    @Test public void removedSessionAndRepeatedActivationCannotTargetAnotherSession() throws Exception {
        TerminalSession a = session(), b = session();
        controller.post(a, notification("a=report;finished"));
        Intent intent = click(card(1));
        sessions.remove(a.mHandle);
        assertNull(controller.activate(intent));
        assertNull(card(1));
        assertEquals("", queuedInput(b));
    }

    @Test public void globalDisableWithdrawsExistingCardsAndAppliesWithoutRestart() {
        TerminalSession session = session();
        controller.post(session, notification(";first"));
        assertNotNull(card(1));
        preferences.setTerminalNotificationsEnabled(false);
        assertNull(card(1));
        controller.post(session, notification(";disabled"));
        assertNull(card(1));
        preferences.setTerminalNotificationsEnabled(true);
        controller.post(session, notification(";enabled again"));
        assertNotNull(card(1));
    }

    @Test public void globalAndProtocolSilenceUseQuietChannelAndNoAlertDefaults() {
        TerminalSession session = session();
        controller.post(session, notification(";normal"));
        Notification normal = card(1);
        if (Build.VERSION.SDK_INT < 26) assertTrue((normal.defaults & Notification.DEFAULT_SOUND) != 0);
        preferences.setTerminalNotificationsSilent(true);
        controller.post(session, notification(";global silent"));
        Notification silent = card(2);
        assertEquals(0, silent.defaults & (Notification.DEFAULT_SOUND | Notification.DEFAULT_VIBRATE));
        preferences.setTerminalNotificationsSilent(false);
        controller.post(session, notification("s=c2lsZW50;protocol silent"));
        Notification protocol = card(3);
        assertEquals(0, protocol.defaults & (Notification.DEFAULT_SOUND | Notification.DEFAULT_VIBRATE));
        if (Build.VERSION.SDK_INT >= 26) {
            assertEquals(TerminalNotificationController.CHANNEL_ID, normal.getChannelId());
            assertEquals(TerminalNotificationController.SILENT_CHANNEL_ID, silent.getChannelId());
            assertEquals(TerminalNotificationController.SILENT_CHANNEL_ID, protocol.getChannelId());
            NotificationChannel channel = manager.getNotificationChannel(TerminalNotificationController.SILENT_CHANNEL_ID);
            assertNull(channel.getSound());
            assertFalse(channel.shouldVibrate());
        }
    }

    @Test public void sessionAndGlobalCapsEvictOldCardsAndCloseReclaimsNamespace() {
        TerminalSession first = session();
        for (int i = 0; i < 9; i++) controller.post(first, notification("i=n" + i + ";message"));
        assertEquals(8, shadow.getAllNotifications().size());
        controller.forgetSession(first.mHandle);
        assertTrue(shadow.getAllNotifications().isEmpty());
        for (int i = 0; i < 40; i++) controller.post(session(), notification(";message"));
        assertEquals(32, shadow.getAllNotifications().size());
        controller.close();
        assertTrue(shadow.getAllNotifications().isEmpty());
    }

    @Test public void protocolWithdrawalCannotCancelSameIdInAnotherSession() {
        TerminalSession a = session(), b = session();
        controller.post(a, notification("i=same;one"));
        controller.post(b, notification("i=same;two"));
        controller.withdraw(a, "same");
        assertNull(card(1));
        assertNotNull(card(2));
    }

    @Test public void clearOnlyCancelsTaggedTerminalNotificationsAndPreservesServiceNotification() {
        Notification serviceCard = new Notification.Builder(app).setContentTitle("Termux").build();
        manager.notify(1337, serviceCard);
        TerminalSession session = session();
        controller.post(session, notification(";task done"));
        assertNotNull(card(1));
        controller.close();
        assertNull(card(1));
        assertNotNull(shadow.getNotification(1337));
    }
}
