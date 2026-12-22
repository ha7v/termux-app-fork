package com.termux.app;

import android.app.Application;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;

import com.google.android.material.button.MaterialButton;
import com.termux.R;
import com.termux.shared.termux.data.TermuxUrlUtils;
import com.termux.shared.termux.extrakeys.ExtraKeyButton;
import com.termux.shared.termux.extrakeys.ExtraKeysConstants;
import com.termux.shared.termux.extrakeys.ExtraKeysInfo;
import com.termux.shared.termux.extrakeys.ExtraKeysView;
import com.termux.shared.termux.extrakeys.SpecialButton;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class, sdk = 33)
public class TermuxActivityTest {

    @Test
    public void losingTopResumedStopsExtraKeyRepeatsWithoutClearingExplicitLocks() throws Exception {
        TermuxActivity activity = Robolectric.buildActivity(TermuxActivity.class).get();
        activity.setTheme(R.style.Theme_TermuxActivity_DayNight_NoActionBar);
        ExtraKeysView keys = new ExtraKeysView(activity, null);
        activity.setExtraKeysView(keys);
        keys.reload(new ExtraKeysInfo("[['LEFT','CTRL']]", "default", ExtraKeysConstants.CONTROL_CHARS_ALIASES), 64);
        keys.getSpecialButtons().get(SpecialButton.CTRL).setIsLocked(true);
        AtomicInteger repeats = new AtomicInteger();
        keys.setExtraKeysViewClient(new ExtraKeysView.IExtraKeysView() {
            @Override public void onExtraKeyButtonClick(View view, ExtraKeyButton key, MaterialButton button) {
                repeats.incrementAndGet();
            }

            @Override public boolean performExtraKeyButtonHapticFeedback(View view, ExtraKeyButton key, MaterialButton button) {
                return true;
            }
        });

        View left = keys.getChildAt(0);
        long now = SystemClock.uptimeMillis();
        MotionEvent touch = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 10, 10, 0);
        try {
            Assert.assertTrue(left.dispatchTouchEvent(touch));
            activity.onTopResumedActivityChanged(true);
            ShadowLooper.idleMainLooper(keys.getLongPressTimeout() + keys.getLongPressRepeatDelay(), TimeUnit.MILLISECONDS);
            Assert.assertEquals(2, repeats.get());
            activity.onTopResumedActivityChanged(false);
            ShadowLooper.idleMainLooper(600, TimeUnit.MILLISECONDS);
            touch.setAction(MotionEvent.ACTION_UP);
            left.dispatchTouchEvent(touch);
            Assert.assertEquals(2, repeats.get());
            Assert.assertEquals(Boolean.TRUE, keys.readSpecialButton(SpecialButton.CTRL, true));
            Assert.assertEquals(Boolean.TRUE, keys.readSpecialButton(SpecialButton.CTRL, true));
        } finally {
            touch.recycle();
        }
    }

    private void assertUrlsAre(String text, String... urls) {
        LinkedHashSet<String> expected = new LinkedHashSet<>();
        Collections.addAll(expected, urls);
        Assert.assertEquals(expected, TermuxUrlUtils.extractUrls(text));
    }

    @Test
    public void testExtractUrls() {
        assertUrlsAre("hello http://example.com world", "http://example.com");

        assertUrlsAre("http://example.com\nhttp://another.com", "http://example.com", "http://another.com");

        assertUrlsAre("hello http://example.com world and http://more.example.com with secure https://more.example.com",
            "http://example.com", "http://more.example.com", "https://more.example.com");

        assertUrlsAre("hello https://example.com/#bar https://example.com/foo#bar",
            "https://example.com/#bar", "https://example.com/foo#bar");

        // Markdown/parenthesized URLs strip unmatched trailing ')' while preserving balanced parens.
        assertUrlsAre(
            "[TerminalRow.java](file:///home/user/workspace/termux-app/terminal-emulator/src/main/java/com/termux/terminal/TerminalRow.java#L80-L111).",
            "file:///home/user/workspace/termux-app/terminal-emulator/src/main/java/com/termux/terminal/TerminalRow.java#L80-L111");
        assertUrlsAre("see (https://en.wikipedia.org/wiki/Rust_(lang)), ok",
            "https://en.wikipedia.org/wiki/Rust_(lang)");

        // Dotfile/underscore file paths, explicit host file://, ssh://, and IPv6 literals.
        assertUrlsAre("file:///.bashrc file:///_tmp/a.txt file://devbox/etc/hosts ssh://user@10.0.0.1:22 http://[::1]:8080/api",
            "file:///.bashrc", "file:///_tmp/a.txt", "file://devbox/etc/hosts", "ssh://user@10.0.0.1:22", "http://[::1]:8080/api");

        // Reject malformed http:/// and pathless file://host, and stop before CJK punctuation.
        assertUrlsAre("http:///bad file://hostonly 详情：file:///tmp/a，见上",
            "file:///tmp/a");
    }

    @Test
    public void testExtractUrlAtOffsetAndFilePathExtraction() {
        String cjkPrefixed = "详情：https://a.com/x，请看";
        Assert.assertNull(TermuxUrlUtils.extractUrlAtOffset(cjkPrefixed, 0));
        Assert.assertEquals("https://a.com/x", TermuxUrlUtils.extractUrlAtOffset(cjkPrefixed, 3));
        Assert.assertNull(TermuxUrlUtils.extractUrlAtOffset(cjkPrefixed, cjkPrefixed.indexOf('，')));

        String adjacent = "[a](https://a.com)[b](file:///home/user/b.java#L10)";
        Assert.assertEquals("https://a.com", TermuxUrlUtils.extractUrlAtOffset(adjacent, adjacent.indexOf("a.com")));
        Assert.assertEquals("file:///home/user/b.java#L10",
            TermuxUrlUtils.extractUrlAtOffset(adjacent, adjacent.indexOf("b.java")));

        // Pure file path extraction strips scheme, hostname, query, fragment, and decodes UTF-8 %XX.
        Assert.assertEquals(
            "/home/user/workspace/termux-app/terminal-emulator/src/main/java/com/termux/terminal/TerminalRow.java",
            TermuxUrlUtils.extractFilePath(
                "file:///home/user/workspace/termux-app/terminal-emulator/src/main/java/com/termux/terminal/TerminalRow.java#L80-L111"));
        Assert.assertEquals("/home/user/a b/c++/中文#1.md",
            TermuxUrlUtils.extractFilePath("file://devbox.local/home/user/a%20b/c++/%E4%B8%AD%E6%96%87%231.md?line=10#L1-L5"));
        Assert.assertEquals("/", TermuxUrlUtils.extractFilePath("file:///"));
        Assert.assertNull(TermuxUrlUtils.extractFilePath("file://devbox"));
        Assert.assertNull(TermuxUrlUtils.extractFilePath("file:///bad%00path"));
        Assert.assertEquals("https://example.com/x", TermuxUrlUtils.getClipboardTextForUrl("https://example.com/x"));

        // External ACTION_VIEW policy blocks file/content/intent/javascript/data.
        Assert.assertFalse(TermuxUrlUtils.isExternalOpenAllowed("file:///home/user/a.java"));
        Assert.assertFalse(TermuxUrlUtils.isExternalOpenAllowed("javascript:alert(1)"));
        Assert.assertFalse(TermuxUrlUtils.isExternalOpenAllowed("intent://scan"));
        Assert.assertFalse(TermuxUrlUtils.isExternalOpenAllowed("content://a/b"));
        Assert.assertFalse(TermuxUrlUtils.isExternalOpenAllowed("data:text/plain,hi"));
        Assert.assertTrue(TermuxUrlUtils.isExternalOpenAllowed("https://example.com"));
        Assert.assertTrue(TermuxUrlUtils.isExternalOpenAllowed("ssh://user@host"));
    }

    @Test
    public void testComputeEdgeGestureExclusionBounds() {
        // Standard portrait window (1080x2400) with 90px exclusion width, 600px max height, 72px status bar, 800px IME padding.
        int[] bounds = TermuxActivity.computeEdgeGestureExclusionBounds(1080, 2400, 72, 800, 90, 600);
        Assert.assertArrayEquals(new int[]{90, 990, 1000, 1600}, bounds);

        // Short visible content clamps exclusion top to paddingTop.
        int[] clampedTop = TermuxActivity.computeEdgeGestureExclusionBounds(1080, 1000, 100, 600, 90, 600);
        Assert.assertArrayEquals(new int[]{90, 990, 100, 400}, clampedTop);

        // Exclusion width wider than half the screen clamps cleanly to rootWidth / 2.
        int[] clampedWidth = TermuxActivity.computeEdgeGestureExclusionBounds(200, 1000, 0, 0, 150, 400);
        Assert.assertArrayEquals(new int[]{100, 100, 600, 1000}, clampedWidth);

        // Disabled (0px) or empty bounds return null so exclusion rects are cleared.
        Assert.assertNull(TermuxActivity.computeEdgeGestureExclusionBounds(1080, 2400, 0, 0, 0, 600));
        Assert.assertNull(TermuxActivity.computeEdgeGestureExclusionBounds(0, 2400, 0, 0, 90, 600));
        Assert.assertNull(TermuxActivity.computeEdgeGestureExclusionBounds(1080, 400, 400, 0, 90, 600));
    }

}
