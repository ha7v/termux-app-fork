package com.termux.app.terminal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import android.app.Activity;
import android.app.Application;
import android.content.ActivityNotFoundException;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Looper;

import com.termux.shared.interact.ShareUtils;
import com.termux.shared.termux.terminal.TermuxTerminalSessionClientBase;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalSession;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowToast;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * End-to-end tests for URL open fallback to clipboard, pure-path copying for {@code file://} URIs,
 * and chronological URL collection across plain text and {@code OSC 8} hyperlinks.
 */
@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class)
public class TermuxUrlFallbackTest {

    public static final class NoHandlerActivity extends Activity {
        int startActivityAttempts;

        @Override
        public void startActivity(Intent intent) {
            startActivityAttempts++;
            throw new ActivityNotFoundException("No app handles " + intent.getData());
        }
    }

    private static String readClipboard(Context context) {
        ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null || cm.getPrimaryClip() == null || cm.getPrimaryClip().getItemCount() == 0) {
            return null;
        }
        CharSequence text = cm.getPrimaryClip().getItemAt(0).getText();
        return text != null ? text.toString() : null;
    }

    @Test
    public void openUrlNeverDispatchesFileUriAndCopiesPurePath() {
        Activity activity = Robolectric.buildActivity(Activity.class).create().get();
        String fileUrl = "file:///home/lyra/src/terminal/termux-app-fork/terminal-emulator/src/main/java/com/termux/terminal/TerminalRow.java#L80-L111";

        ShareUtils.openUrl(activity, fileUrl);
        Shadows.shadowOf(Looper.getMainLooper()).idle();

        assertNull("file:// must never be dispatched via ACTION_VIEW",
            Shadows.shadowOf(activity).getNextStartedActivity());
        assertEquals(
            "/home/lyra/src/terminal/termux-app-fork/terminal-emulator/src/main/java/com/termux/terminal/TerminalRow.java",
            readClipboard(activity));
        assertNull("file:// copy must be silent without a toast", ShadowToast.getLatestToast());
    }

    @Test
    public void openUrlFallsBackToClipboardWhenNoActivityHandlesScheme() {
        NoHandlerActivity activity = Robolectric.buildActivity(NoHandlerActivity.class).create().get();

        ShareUtils.openUrl(activity, "ssh://lyra@devbox:2222");
        Shadows.shadowOf(Looper.getMainLooper()).idle();

        assertEquals(1, activity.startActivityAttempts);
        assertEquals("ssh://lyra@devbox:2222", readClipboard(activity));
        assertNull("Fallback copy must be silent without a toast", ShadowToast.getLatestToast());
    }

    @Test
    public void copyUrlToClipboardExtractsPurePathForRemoteFileUri() {
        Activity activity = Robolectric.buildActivity(Activity.class).create().get();

        ShareUtils.copyUrlToClipboard(activity, "file://devbox.local/home/lyra/my%20file.txt#L12");
        Shadows.shadowOf(Looper.getMainLooper()).idle();

        assertEquals("/home/lyra/my file.txt", readClipboard(activity));
        assertNull("Explicit URL copy must be silent without a toast", ShadowToast.getLatestToast());
    }

    @Test
    public void collectUrlsChronologicallyInterleavesPlainAndOsc8AndRefreshesDuplicates() {
        TermuxTerminalSessionClientBase client = new TermuxTerminalSessionClientBase();
        TerminalSession session = new TerminalSession("/unused", "/unused", new String[0], new String[0], 100, client);
        TerminalEmulator emulator = new TerminalEmulator(session, 40, 6, 10, 20, 100, client);

        String stream =
            "\033]8;;file:///home/lyra/old.java#L1\007old.java\033]8;;\007\r\n" +
            "see https://middle.example/doc\r\n" +
            "\033]8;;file:///home/lyra/new.java#L9\007new.java\033]8;;\007\r\n" +
            "again https://middle.example/doc\r\n";
        byte[] bytes = stream.getBytes(StandardCharsets.UTF_8);
        emulator.append(bytes, bytes.length);

        List<CharSequence> urls = new ArrayList<>(TermuxTerminalViewClient.collectUrlsChronologically(emulator));
        assertEquals(
            Arrays.asList(
                "file:///home/lyra/old.java#L1",
                "file:///home/lyra/new.java#L9",
                "https://middle.example/doc"),
            urls);
    }
}
