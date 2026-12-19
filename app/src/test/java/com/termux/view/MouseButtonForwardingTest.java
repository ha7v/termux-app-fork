package com.termux.view;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.app.Application;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Typeface;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;

import com.termux.shared.termux.terminal.TermuxTerminalViewClientBase;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalOutput;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;

/**
 * End-to-end tests for external mouse ({@code SOURCE_MOUSE}) right-button and middle-button
 * TUI forwarding, DECSET 1000/1002 motion gating, Shift-bypass local fallback, active-selection
 * local fallback, {@code ACTION_CANCEL} / mid-stream tracking-off safety, and idempotent release.
 */
@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class, sdk = 28)
public class MouseButtonForwardingTest {

    private static final class CapturingOutput extends TerminalOutput {
        final StringBuilder buffer = new StringBuilder();

        @Override
        public void write(byte[] data, int offset, int count) {
            buffer.append(new String(data, offset, count, StandardCharsets.UTF_8));
        }

        @Override public void titleChanged(String oldTitle, String newTitle) {}
        @Override public void onCopyTextToClipboard(String text) {}
        @Override public void onPasteTextFromClipboard() {}
        @Override public void onBell() {}
        @Override public void onColorsChanged() {}

        String drain() {
            String out = buffer.toString();
            buffer.setLength(0);
            return out;
        }
    }

    private static final class TestViewClient extends TermuxTerminalViewClientBase {
        boolean stickyShift;
        int readShiftCalls;

        @Override
        public boolean isShiftModifierActive(MotionEvent e) {
            return (e.getMetaState() & KeyEvent.META_SHIFT_ON) != 0 || stickyShift;
        }

        @Override
        public boolean readShiftKey() {
            readShiftCalls++;
            boolean was = stickyShift;
            stickyShift = false;
            return was;
        }

        @Override public void logError(String tag, String message) {}
        @Override public void logWarn(String tag, String message) {}
        @Override public void logInfo(String tag, String message) {}
        @Override public void logDebug(String tag, String message) {}
        @Override public void logVerbose(String tag, String message) {}
        @Override public void logStackTraceWithMessage(String tag, String message, Exception e) {}
        @Override public void logStackTrace(String tag, Exception e) {}
    }

    private Activity activity;
    private TerminalView view;
    private CapturingOutput output;
    private TerminalEmulator emulator;
    private TestViewClient client;
    private int contextMenuCalls;

    @Before
    public void setUp() throws Exception {
        activity = Robolectric.buildActivity(Activity.class).create().start().resume().visible().get();
        contextMenuCalls = 0;
        view = new TerminalView(activity, null);
        view.setFocusable(true);
        view.setFocusableInTouchMode(true);
        view.setOnCreateContextMenuListener((menu, v, menuInfo) -> contextMenuCalls++);
        client = new TestViewClient();
        view.setTerminalViewClient(client);
        view.setTextSize(20);
        view.setTypeface(Typeface.MONOSPACE);

        Field spacing = TerminalRenderer.class.getDeclaredField("mFontLineSpacing");
        spacing.setAccessible(true);
        spacing.setInt(view.mRenderer, 20);
        Field spacingAndAscent = TerminalRenderer.class.getDeclaredField("mFontLineSpacingAndAscent");
        spacingAndAscent.setAccessible(true);
        spacingAndAscent.setInt(view.mRenderer, 4);
        Field width = TerminalRenderer.class.getDeclaredField("mFontWidth");
        width.setAccessible(true);
        width.setFloat(view.mRenderer, 10f);

        activity.setContentView(view, new ViewGroup.LayoutParams(400, 400));
        view.measure(
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, 400, 400);

        output = new CapturingOutput();
        emulator = new TerminalEmulator(output, 40, 20, 10, 20, 100, null);
        view.mEmulator = emulator;
    }

    private void feedTerminal(String seq) {
        byte[] bytes = seq.getBytes(StandardCharsets.UTF_8);
        emulator.append(bytes, bytes.length);
        output.drain();
    }

    private static MotionEvent mouseEvent(long downTime, long eventTime, int action,
                                          float x, float y, int buttonState, int metaState) {
        MotionEvent.PointerProperties[] props = new MotionEvent.PointerProperties[1];
        props[0] = new MotionEvent.PointerProperties();
        props[0].id = 0;
        props[0].toolType = MotionEvent.TOOL_TYPE_MOUSE;
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[1];
        coords[0] = new MotionEvent.PointerCoords();
        coords[0].x = x;
        coords[0].y = y;
        coords[0].pressure = 1f;
        coords[0].size = 1f;
        return MotionEvent.obtain(downTime, eventTime, action, 1, props, coords,
            metaState, buttonState, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0);
    }

    private void dispatchTouch(long downTime, long eventTime, int action,
                               float x, float y, int buttonState, int metaState) {
        MotionEvent e = mouseEvent(downTime, eventTime, action, x, y, buttonState, metaState);
        try {
            view.onTouchEvent(e);
        } finally {
            e.recycle();
        }
    }

    // With mFontWidth=10, mFontLineSpacing=20, mFontLineSpacingAndAscent=4:
    // x=25 -> col = (int)(25/10)+1 = 3; y=44 -> row = (int)((44-4)/20)+1 = 3.
    // x=55 -> col = 6; y=64 -> row = 4.

    @Test
    public void decset1000SgrForwardsRightAndMiddlePressReleaseAndSuppressesMotion() {
        feedTerminal("\033[?1000h\033[?1006h");

        // Right button click + move (under 1000, move must not emit 34) + UP with buttonState=0.
        dispatchTouch(100, 100, MotionEvent.ACTION_DOWN, 25f, 44f, MotionEvent.BUTTON_SECONDARY, 0);
        assertEquals("\033[<2;3;3M", output.drain());
        assertEquals(TerminalEmulator.MOUSE_RIGHT_BUTTON, view.mForwardedMouseButton);

        dispatchTouch(100, 120, MotionEvent.ACTION_MOVE, 55f, 64f, MotionEvent.BUTTON_SECONDARY, 0);
        assertEquals("DECSET 1000 must not emit right-button drag motion", "", output.drain());

        dispatchTouch(100, 140, MotionEvent.ACTION_UP, 55f, 64f, 0, 0);
        assertEquals("\033[<2;6;4m", output.drain());
        assertEquals(TerminalView.NO_FORWARDED_MOUSE_BUTTON, view.mForwardedMouseButton);
        assertEquals(0, contextMenuCalls);

        // Middle button click + move + UP with buttonState=0.
        dispatchTouch(200, 200, MotionEvent.ACTION_DOWN, 25f, 44f, MotionEvent.BUTTON_TERTIARY, 0);
        assertEquals("\033[<1;3;3M", output.drain());
        assertEquals(TerminalEmulator.MOUSE_MIDDLE_BUTTON, view.mForwardedMouseButton);

        dispatchTouch(200, 220, MotionEvent.ACTION_MOVE, 55f, 64f, MotionEvent.BUTTON_TERTIARY, 0);
        assertEquals("DECSET 1000 must not emit middle-button drag motion", "", output.drain());

        dispatchTouch(200, 240, MotionEvent.ACTION_UP, 55f, 64f, 0, 0);
        assertEquals("\033[<1;6;4m", output.drain());
        assertEquals(TerminalView.NO_FORWARDED_MOUSE_BUTTON, view.mForwardedMouseButton);
    }

    @Test
    public void decset1002SgrForwardsRightAndMiddleDragMotionWithCellDedup() {
        feedTerminal("\033[?1002h\033[?1006h");

        // Right drag: press at (3,3), jitter inside (3,3) -> deduped, move to (6,4) -> 34, release at (6,4).
        dispatchTouch(100, 100, MotionEvent.ACTION_DOWN, 25f, 44f, MotionEvent.BUTTON_SECONDARY, 0);
        assertEquals("\033[<2;3;3M", output.drain());

        dispatchTouch(100, 110, MotionEvent.ACTION_MOVE, 27f, 46f, MotionEvent.BUTTON_SECONDARY, 0);
        assertEquals("Same-cell drag jitter must be deduplicated", "", output.drain());

        dispatchTouch(100, 120, MotionEvent.ACTION_MOVE, 55f, 64f, MotionEvent.BUTTON_SECONDARY, 0);
        assertEquals("\033[<34;6;4M", output.drain());

        dispatchTouch(100, 140, MotionEvent.ACTION_UP, 55f, 64f, 0, 0);
        assertEquals("\033[<2;6;4m", output.drain());

        // Middle drag: press at (3,3), move to (6,4) -> 33, release at (6,4).
        dispatchTouch(200, 200, MotionEvent.ACTION_DOWN, 25f, 44f, MotionEvent.BUTTON_TERTIARY, 0);
        assertEquals("\033[<1;3;3M", output.drain());

        dispatchTouch(200, 220, MotionEvent.ACTION_MOVE, 55f, 64f, MotionEvent.BUTTON_TERTIARY, 0);
        assertEquals("\033[<33;6;4M", output.drain());

        dispatchTouch(200, 240, MotionEvent.ACTION_UP, 55f, 64f, 0, 0);
        assertEquals("\033[<1;6;4m", output.drain());
    }

    @Test
    public void shiftBypassTriggersLocalContextMenuAndClipboardPasteAndConsumesStickyShift() {
        feedTerminal("\033[?1000h\033[?1006h\033[?2004h");

        // Sticky Shift + Right-click -> local context menu, no TUI mouse sequence, sticky shift consumed.
        client.stickyShift = true;
        dispatchTouch(100, 100, MotionEvent.ACTION_DOWN, 25f, 44f, MotionEvent.BUTTON_SECONDARY, 0);
        dispatchTouch(100, 120, MotionEvent.ACTION_UP, 25f, 44f, 0, 0);
        assertEquals("", output.drain());
        assertEquals(1, contextMenuCalls);
        assertFalse("Sticky shift must be consumed by Shift+Right bypass", client.stickyShift);
        assertEquals(1, client.readShiftCalls);

        // Sticky Shift + Middle-click -> local clipboard paste with bracketed paste, sticky shift consumed.
        ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
        clipboard.setPrimaryClip(ClipData.newPlainText("test", "hello"));
        client.stickyShift = true;
        dispatchTouch(200, 200, MotionEvent.ACTION_DOWN, 25f, 44f, MotionEvent.BUTTON_TERTIARY, 0);
        dispatchTouch(200, 220, MotionEvent.ACTION_UP, 25f, 44f, 0, 0);
        assertEquals("\033[200~hello\033[201~", output.drain());
        assertFalse("Sticky shift must be consumed by Shift+Middle bypass", client.stickyShift);
        assertEquals(2, client.readShiftCalls);
    }

    @Test
    public void rightClickWhileSelectingTextUsesLocalContextMenuInsteadOfTuiForwarding() {
        feedTerminal("select me\r\n\033[?1000h\033[?1006h");

        MotionEvent startSelect = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 25f, 10f, 0);
        view.startTextSelectionMode(startSelect);
        startSelect.recycle();
        assertTrue(view.isSelectingText());
        // Advance past TextSelectionCursorController's 300ms post-show hide guard.
        org.robolectric.util.ReflectionHelpers.setField(view.getTextSelectionCursorController(), "mShowStartTime", 0L);

        dispatchTouch(300, 300, MotionEvent.ACTION_DOWN, 25f, 44f, MotionEvent.BUTTON_SECONDARY, 0);
        dispatchTouch(300, 320, MotionEvent.ACTION_UP, 25f, 44f, 0, 0);

        assertEquals("Right-click while selecting text must not forward to TUI", "", output.drain());
        assertEquals(1, contextMenuCalls);
        assertFalse(view.isSelectingText());
    }

    @Test
    public void actionCancelAndTrackingDisabledMidStreamReleaseSafelyWithoutGarbage() {
        feedTerminal("\033[?1002h\033[?1006h");

        // ACTION_CANCEL while tracking is active must emit the release frame at last coordinates.
        dispatchTouch(100, 100, MotionEvent.ACTION_DOWN, 25f, 44f, MotionEvent.BUTTON_SECONDARY, 0);
        assertEquals("\033[<2;3;3M", output.drain());
        dispatchTouch(100, 120, MotionEvent.ACTION_MOVE, 55f, 64f, MotionEvent.BUTTON_SECONDARY, 0);
        assertEquals("\033[<34;6;4M", output.drain());
        dispatchTouch(100, 140, MotionEvent.ACTION_CANCEL, 55f, 64f, 0, 0);
        assertEquals("\033[<2;6;4m", output.drain());
        assertEquals(TerminalView.NO_FORWARDED_MOUSE_BUTTON, view.mForwardedMouseButton);

        // If TUI disables mouse tracking mid-press, ACTION_UP must reset state without typing garbage.
        dispatchTouch(200, 200, MotionEvent.ACTION_DOWN, 25f, 44f, MotionEvent.BUTTON_TERTIARY, 0);
        assertEquals("\033[<1;3;3M", output.drain());
        feedTerminal("\033[?1002l");
        assertFalse(emulator.isMouseTrackingActive());
        dispatchTouch(200, 220, MotionEvent.ACTION_MOVE, 55f, 64f, MotionEvent.BUTTON_TERTIARY, 0);
        dispatchTouch(200, 240, MotionEvent.ACTION_UP, 55f, 64f, 0, 0);
        assertEquals("Disabled tracking must suppress stale release frames", "", output.drain());
        assertEquals(TerminalView.NO_FORWARDED_MOUSE_BUTTON, view.mForwardedMouseButton);
    }

    @Test
    public void actionButtonReleaseFollowedByActionUpNeverDoubleReleases() {
        feedTerminal("\033[?1000h\033[?1006h");

        dispatchTouch(100, 100, MotionEvent.ACTION_DOWN, 25f, 44f, MotionEvent.BUTTON_SECONDARY, 0);
        assertEquals("\033[<2;3;3M", output.drain());

        MotionEvent buttonRelease = mouseEvent(100, 120, MotionEvent.ACTION_BUTTON_RELEASE, 25f, 44f, 0, 0);
        org.robolectric.util.ReflectionHelpers.callInstanceMethod(
            buttonRelease, "setActionButton",
            org.robolectric.util.ReflectionHelpers.ClassParameter.from(int.class, MotionEvent.BUTTON_SECONDARY));
        try {
            assertTrue(view.onGenericMotionEvent(buttonRelease));
        } finally {
            buttonRelease.recycle();
        }
        assertEquals("\033[<2;3;3m", output.drain());

        // Subsequent ACTION_UP must not emit a duplicate release.
        dispatchTouch(100, 125, MotionEvent.ACTION_UP, 25f, 44f, 0, 0);
        assertEquals("", output.drain());
        assertEquals(TerminalView.NO_FORWARDED_MOUSE_BUTTON, view.mForwardedMouseButton);
    }

    @Test
    public void decset1000X10ModeEmitsButtonThreeOnRightAndMiddleRelease() {
        feedTerminal("\033[?1000h");

        dispatchTouch(100, 100, MotionEvent.ACTION_DOWN, 25f, 44f, MotionEvent.BUTTON_SECONDARY, 0);
        assertEquals("\033[M" + (char) (32 + 2) + (char) (32 + 3) + (char) (32 + 3), output.drain());
        dispatchTouch(100, 120, MotionEvent.ACTION_UP, 25f, 44f, 0, 0);
        assertEquals("\033[M" + (char) (32 + 3) + (char) (32 + 3) + (char) (32 + 3), output.drain());

        dispatchTouch(200, 200, MotionEvent.ACTION_DOWN, 25f, 44f, MotionEvent.BUTTON_TERTIARY, 0);
        assertEquals("\033[M" + (char) (32 + 1) + (char) (32 + 3) + (char) (32 + 3), output.drain());
        dispatchTouch(200, 220, MotionEvent.ACTION_UP, 25f, 44f, 0, 0);
        assertEquals("\033[M" + (char) (32 + 3) + (char) (32 + 3) + (char) (32 + 3), output.drain());
    }
}
