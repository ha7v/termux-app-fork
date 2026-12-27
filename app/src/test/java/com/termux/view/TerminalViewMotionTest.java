package com.termux.view;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.app.Application;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;

import com.termux.shared.termux.extrakeys.ExtraKeyButtonView;
import com.termux.shared.termux.extrakeys.ExtraKeysConstants;
import com.termux.shared.termux.extrakeys.ExtraKeysInfo;
import com.termux.shared.termux.extrakeys.ExtraKeysView;
import com.termux.shared.termux.extrakeys.SpecialButton;
import com.termux.shared.termux.terminal.TermuxTerminalSessionClientBase;
import com.termux.shared.termux.terminal.TermuxTerminalViewClientBase;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalOutput;
import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalViewTestSession;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class)
public class TerminalViewMotionTest {

    private static final TerminalViewClient NO_OP_CLIENT = new TermuxTerminalViewClientBase() {
        @Override public void logError(String tag, String message) {}
        @Override public void logWarn(String tag, String message) {}
        @Override public void logInfo(String tag, String message) {}
        @Override public void logDebug(String tag, String message) {}
        @Override public void logVerbose(String tag, String message) {}
        @Override public void logStackTraceWithMessage(String tag, String message, Exception e) {}
        @Override public void logStackTrace(String tag, Exception e) {}
    };

    private static void ensureNonZeroFontMetrics(TerminalRenderer renderer) throws Exception {
        if (renderer.mFontLineSpacing <= 0) {
            Field spacing = TerminalRenderer.class.getDeclaredField("mFontLineSpacing");
            spacing.setAccessible(true);
            spacing.setInt(renderer, 20);
            Field spacingAndAscent = TerminalRenderer.class.getDeclaredField("mFontLineSpacingAndAscent");
            spacingAndAscent.setAccessible(true);
            spacingAndAscent.setInt(renderer, 4);
        }
        if (renderer.mFontWidth <= 0f) {
            Field width = TerminalRenderer.class.getDeclaredField("mFontWidth");
            width.setAccessible(true);
            width.setFloat(renderer, 10f);
        }
    }

    @Test
    public void dragAutoScrollDoesNotStarveUnderFrequentMoveEvents() throws Exception {
        Activity activity = Robolectric.buildActivity(Activity.class).create().start().resume().visible().get();
        TerminalView view = new TerminalView(activity, null);
        view.setTerminalViewClient(NO_OP_CLIENT);
        view.setTextSize(20);
        view.setTypeface(Typeface.MONOSPACE);
        ensureNonZeroFontMetrics(view.mRenderer);
        activity.setContentView(view, new ViewGroup.LayoutParams(400, 400));
        view.measure(
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, 400, 400);

        TerminalOutput output = new TerminalOutput() {
            @Override public void write(byte[] data, int offset, int count) {}
            @Override public void titleChanged(String oldTitle, String newTitle) {}
            @Override public void onCopyTextToClipboard(String text) {}
            @Override public void onPasteTextFromClipboard() {}
            @Override public void onBell() {}
            @Override public void onColorsChanged() {}
        };
        TerminalEmulator emulator = new TerminalEmulator(output, 40, 10, 10, 20, 100, null);
        StringBuilder lines = new StringBuilder();
        for (int i = 0; i < 30; i++) {
            lines.append("line ").append(i).append(" word\r\n");
        }
        byte[] bytes = lines.toString().getBytes(StandardCharsets.UTF_8);
        emulator.append(bytes, bytes.length);
        view.mEmulator = emulator;
        assertTrue(emulator.getScreen().getActiveTranscriptRows() >= 15);
        assertEquals(0, view.mTopRow);

        // Long-hold at center until stage 1 word selection triggers (450ms).
        long t0 = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, 200f, 200f, 0);
        view.onTouchEvent(down);
        down.recycle();
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS);

        // Drag into the top edge zone and keep sending jittering MOVE events every 16ms (~60Hz).
        // Previously each MOVE cancelled and rescheduled the 60ms timer, starving auto-scroll completely.
        for (int frame = 1; frame <= 12; frame++) {
            float jitterY = (frame % 2 == 0) ? 4f : 6f;
            MotionEvent move = MotionEvent.obtain(t0, t0 + 500 + frame * 16L, MotionEvent.ACTION_MOVE, 200f, jitterY, 0);
            view.onTouchEvent(move);
            move.recycle();
            ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS);
        }

        assertTrue("Expected drag auto-scroll to scroll into transcript despite 60Hz MOVE jitter, mTopRow=" + view.mTopRow,
            view.mTopRow <= -2);

        MotionEvent up = MotionEvent.obtain(t0, t0 + 800, MotionEvent.ACTION_UP, 200f, 5f, 0);
        view.onTouchEvent(up);
        up.recycle();
        assertTrue("The UP that finishes the drag must not dismiss its handles", view.isSelectingText());
        int finalTop = view.getTopRow();
        ShadowLooper.idleMainLooper(200, TimeUnit.MILLISECONDS);
        assertEquals(finalTop, view.getTopRow());
    }

    @Test
    public void extraKeysInPlaceColorUpdatePreservesViewsAndSpecialStates() throws Exception {
        Activity activity = Robolectric.buildActivity(Activity.class).create().start().resume().visible().get();
        ExtraKeysView extraKeysView = new ExtraKeysView(activity, null);
        ExtraKeysInfo info = new ExtraKeysInfo(
            "[[\"ESC\",\"CTRL\",\"KILL_SESSION\"]]",
            "default",
            ExtraKeysConstants.CONTROL_CHARS_ALIASES);
        extraKeysView.setButtonColors(Color.WHITE, Color.CYAN, Color.BLACK, Color.DKGRAY);
        extraKeysView.reload(info, 40f);

        assertEquals(3, extraKeysView.getChildCount());
        ExtraKeyButtonView escView = (ExtraKeyButtonView) extraKeysView.getChildAt(0);
        ExtraKeyButtonView ctrlView = (ExtraKeyButtonView) extraKeysView.getChildAt(1);
        ExtraKeyButtonView killView = (ExtraKeyButtonView) extraKeysView.getChildAt(2);

        // Latch CTRL active and arm KILL_SESSION in danger red.
        extraKeysView.readSpecialButton(SpecialButton.CTRL, false); // ensure initialized
        extraKeysView.setDangerKey("KILL_SESSION");
        assertEquals(ExtraKeyButtonView.DANGER_TEXT_COLOR, killView.getCurrentTextColor());

        // In-place recolor must NOT rebuild child views and must preserve danger red.
        extraKeysView.updateButtonTextColorInPlace(Color.YELLOW);
        assertSame("In-place recolor must reuse existing button views", escView, extraKeysView.getChildAt(0));
        assertSame(ctrlView, extraKeysView.getChildAt(1));
        assertSame(killView, extraKeysView.getChildAt(2));
        assertEquals(Color.YELLOW, extraKeysView.getButtonTextColor());
        assertEquals(Color.YELLOW, escView.getCurrentTextColor());
        assertEquals(ExtraKeyButtonView.DANGER_TEXT_COLOR, killView.getCurrentTextColor());
    }

    private static final class PasteCountingSessionClient extends TermuxTerminalSessionClientBase {
        int pasteRequests;

        @Override
        public void onPasteTextFromClipboard(TerminalSession session) {
            pasteRequests++;
        }
    }

    private static final class GestureClient extends TermuxTerminalViewClientBase {
        int taps, modifiedChecks, swipes, scales;
        boolean consumeModified;

        @Override public void onSingleTapUp(MotionEvent event) {
            assertEquals(MotionEvent.ACTION_UP, event.getActionMasked());
            taps++;
        }

        @Override public boolean onModifiedSingleTap(MotionEvent event) {
            modifiedChecks++;
            return consumeModified;
        }

        @Override public boolean onSessionSwipe(boolean forward) {
            swipes++;
            return true;
        }

        float maxScale = 1f;

        @Override public float onScale(float scale) {
            scales++;
            if (scale > maxScale) maxScale = scale;
            return scale;
        }
    }

    private static TerminalView createAttachedTouchView(PasteCountingSessionClient sessionClient) throws Exception {
        Activity activity = Robolectric.buildActivity(Activity.class).create().start().resume().visible().get();
        TerminalView view = new TerminalView(activity, null);
        view.setTerminalViewClient(NO_OP_CLIENT);
        view.setTextSize(20);
        view.setTypeface(Typeface.MONOSPACE);
        ensureNonZeroFontMetrics(view.mRenderer);
        TerminalSession session = new TerminalSession("/unused", "/unused", new String[0], new String[0], 100, sessionClient);
        int cols = Math.max(4, (int) (400 / view.mRenderer.mFontWidth));
        int rows = Math.max(4, (400 - view.mRenderer.mFontLineSpacingAndAscent) / view.mRenderer.mFontLineSpacing);
        int cellW = Math.max(1, Math.round(view.mRenderer.getFontWidth()));
        int cellH = view.mRenderer.getFontLineSpacing();
        // Match the 400x400 layout geometry so updateSize() does not call JNI.setPtyWindowSize.
        TerminalEmulator emulator = new TerminalEmulator(session, cols, rows, cellW, cellH, 100, sessionClient);
        Field pidField = TerminalSession.class.getDeclaredField("mShellPid");
        pidField.setAccessible(true);
        pidField.set(session, 424242);
        Field emuField = TerminalSession.class.getDeclaredField("mEmulator");
        emuField.setAccessible(true);
        emuField.set(session, emulator);

        // Attach while view is 0x0 so updateSize() skips JNI, then lay out to match 40x20.
        view.attachSession(session);
        view.mEmulator = emulator;
        activity.setContentView(view, new ViewGroup.LayoutParams(400, 400));
        view.measure(
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, 400, 400);
        return view;
    }

    private static void sendMultiTouch(TerminalView view, long downTime, long eventTime, int action,
                                       int[] pointerIds, float[][] positions) {
        MotionEvent.PointerProperties[] props = new MotionEvent.PointerProperties[positions.length];
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[positions.length];
        for (int i = 0; i < positions.length; i++) {
            props[i] = new MotionEvent.PointerProperties();
            props[i].id = pointerIds[i];
            props[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
            coords[i] = new MotionEvent.PointerCoords();
            coords[i].x = positions[i][0];
            coords[i].y = positions[i][1];
            coords[i].pressure = 1f;
            coords[i].size = 1f;
        }
        MotionEvent event = MotionEvent.obtain(downTime, eventTime, action, positions.length, props, coords,
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
        try {
            view.onTouchEvent(event);
        } finally {
            event.recycle();
        }
    }

    @Test
    public void tapsCommitSynchronouslyOnEachUpEvenWithinDoubleTapTimeout() throws Exception {
        TerminalView view = createAttachedTouchView(new PasteCountingSessionClient());
        GestureClient client = new GestureClient();
        view.setTerminalViewClient(client);
        for (int i = 0; i < 2; i++) {
            long now = SystemClock.uptimeMillis() + i * 100L;
            sendMultiTouch(view, now, now, MotionEvent.ACTION_DOWN, new int[]{0}, new float[][]{{25, 15}});
            assertEquals(i, client.taps);
            sendMultiTouch(view, now, now + 40, MotionEvent.ACTION_UP, new int[]{0}, new float[][]{{25, 15}});
            assertEquals(i + 1, client.taps);
            assertEquals(i + 1, client.modifiedChecks);
        }
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS);
        assertEquals(2, client.taps);
    }

    @Test
    public void selectionThenModifiedTapThenExactlyOneTuiClick() throws Exception {
        TerminalView view = createAttachedTouchView(new PasteCountingSessionClient());
        GestureClient client = new GestureClient();
        view.setTerminalViewClient(client);
        byte[] mode = "hello\033[?1000h\033[?1006h".getBytes(StandardCharsets.UTF_8);
        view.mEmulator.append(mode, mode.length);
        view.getTextSelectionCursorController().setDragSelection(0, 0, 4, 0);
        view.getTextSelectionCursorController().finishDragSelection();
        assertTrue(view.isSelectingText());

        float x = 1.5f * view.mRenderer.getFontWidth();
        float y = view.mRenderer.mFontLineSpacingAndAscent + 0.5f * view.mRenderer.getFontLineSpacing();
        client.consumeModified = true;
        tap(view, x, y);
        assertFalse(view.isSelectingText());
        assertEquals(0, client.modifiedChecks);
        assertEquals("", TerminalViewTestSession.drain(view.mTermSession));
        tap(view, x, y);
        assertEquals(1, client.modifiedChecks);
        assertEquals("", TerminalViewTestSession.drain(view.mTermSession));
        client.consumeModified = false;
        tap(view, x, y);
        assertEquals(2, client.modifiedChecks);
        assertEquals("\033[<0;2;1M\033[<0;2;1m", TerminalViewTestSession.drain(view.mTermSession));
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS);
        assertEquals("", TerminalViewTestSession.drain(view.mTermSession));
        assertEquals(0, client.taps);
    }

    private static void tap(TerminalView view, float x, float y) {
        long now = SystemClock.uptimeMillis();
        sendMultiTouch(view, now, now, MotionEvent.ACTION_DOWN, new int[]{0}, new float[][]{{x, y}});
        sendMultiTouch(view, now, now + 30, MotionEvent.ACTION_UP, new int[]{0}, new float[][]{{x, y}});
    }

    @Test
    public void symmetricSpreadLocksZoomBeforeDriftAndParallelSwipeStillSwitchesOnce() throws Exception {
        PasteCountingSessionClient session = new PasteCountingSessionClient();
        TerminalView view = createAttachedTouchView(session);
        GestureClient client = new GestureClient();
        view.setTerminalViewClient(client);
        twoFingerGesture(view, new float[][]{{80, 100}, {320, 100}},
            new float[][]{{60, 100}, {340, 100}}, new float[][]{{110, 100}, {390, 100}});
        assertTrue(view.mTouchController.mMultiFingerSwipeDetector.isScaleLocked());
        assertTrue(client.scales > 0);
        assertEquals(0, client.swipes);
        int scales = client.scales;
        twoFingerGesture(view, new float[][]{{150, 100}, {350, 100}}, new float[][]{{180, 100}, {380, 100}});
        assertEquals(1, client.swipes);
        assertEquals(scales, client.scales);
        assertEquals(0, session.pasteRequests);
        assertEquals(0, client.taps);
    }

    @Test
    public void smallAnchoredPinchCancelsPasteEvenIfOnlyPointerUpCrossesSlop() throws Exception {
        PasteCountingSessionClient session = new PasteCountingSessionClient();
        TerminalView view = createAttachedTouchView(session);
        GestureClient client = new GestureClient();
        view.setTerminalViewClient(client);
        int slop = ViewConfiguration.get(view.getContext()).getScaledTouchSlop();
        // Diagonal motion: span changes by > one slop, but each finger stays inside tap slop
        // and centroid translation is too large to lock a symmetric pinch.
        float[][] moved = {{100, 100}, {300 - 1.5f * slop, 100 + slop}};
        twoFingerGesture(view, moved, new float[][]{{100, 100}, {300, 100}});
        twoFingerGesture(view, moved);
        assertEquals(0, session.pasteRequests);
        assertEquals(0, client.swipes);
        assertEquals(0, client.taps);
    }

    /** Each sample except the last is a MOVE. The last is the final two-pointer UP position. */
    private static void twoFingerGesture(TerminalView view, float[][]... samples) {
        long now = SystemClock.uptimeMillis();
        int[] both = {0, 1};
        int second = 1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT;
        sendMultiTouch(view, now, now, MotionEvent.ACTION_DOWN, new int[]{0}, new float[][]{{100, 100}});
        sendMultiTouch(view, now, now + 10, MotionEvent.ACTION_POINTER_DOWN | second, both, new float[][]{{100, 100}, {300, 100}});
        for (int i = 0; i < samples.length; i++) {
            int action = i == samples.length - 1 ? MotionEvent.ACTION_POINTER_UP | second : MotionEvent.ACTION_MOVE;
            sendMultiTouch(view, now, now + 30 + i * 20L, action, both, samples[i]);
        }
        sendMultiTouch(view, now, now + 30 + samples.length * 20L, MotionEvent.ACTION_UP,
            new int[]{0}, new float[][]{samples[samples.length - 1][0]});
    }

    @Test
    public void movingSecondFingerMustCancelTwoFingerPaste() throws Exception {
        PasteCountingSessionClient sessionClient = new PasteCountingSessionClient();
        TerminalView view = createAttachedTouchView(sessionClient);
        int[] both = {0, 1};
        float[][] start = {{100, 100}, {300, 100}};
        float[][] moved = {{100, 100}, {300, 180}};

        sendMultiTouch(view, 1000, 1000, MotionEvent.ACTION_DOWN, new int[] {0}, new float[][] {{100, 100}});
        sendMultiTouch(view, 1000, 1010, MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), both, start);
        sendMultiTouch(view, 1000, 1050, MotionEvent.ACTION_MOVE, both, moved);
        sendMultiTouch(view, 1000, 1100, MotionEvent.ACTION_POINTER_UP | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), both, moved);
        sendMultiTouch(view, 1000, 1120, MotionEvent.ACTION_UP, new int[] {0}, new float[][] {{100, 100}});

        assertEquals("Moving a secondary finger by 80px must not paste clipboard", 0, sessionClient.pasteRequests);
    }

    @Test
    public void liftingPrimaryFingerThenMovingSecondCancelsTwoFingerPaste() throws Exception {
        PasteCountingSessionClient sessionClient = new PasteCountingSessionClient();
        TerminalView view = createAttachedTouchView(sessionClient);
        int[] both = {0, 1};
        float[][] start = {{100, 100}, {300, 100}};

        sendMultiTouch(view, 1000, 1000, MotionEvent.ACTION_DOWN, new int[] {0}, new float[][] {{100, 100}});
        sendMultiTouch(view, 1000, 1010, MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), both, start);
        sendMultiTouch(view, 1000, 1040, MotionEvent.ACTION_POINTER_UP, both, start);
        sendMultiTouch(view, 1000, 1080, MotionEvent.ACTION_MOVE, new int[] {1}, new float[][] {{300, 190}});
        sendMultiTouch(view, 1000, 1100, MotionEvent.ACTION_UP, new int[] {1}, new float[][] {{300, 190}});

        assertEquals("Moving remaining finger after primary lifts must not paste clipboard", 0, sessionClient.pasteRequests);
    }

    @Test
    public void longHoldOwnershipThenSecondFingerMustNotTriggerTwoFingerPaste() throws Exception {
        PasteCountingSessionClient sessionClient = new PasteCountingSessionClient();
        TerminalView view = createAttachedTouchView(sessionClient);
        byte[] text = "hello world\r\n".getBytes(StandardCharsets.UTF_8);
        view.mEmulator.append(text, text.length);

        long t0 = SystemClock.uptimeMillis();
        sendMultiTouch(view, t0, t0, MotionEvent.ACTION_DOWN, new int[] {0}, new float[][] {{20, 10}});
        // Advance past stage-1 hold timeout (450ms) so single-finger hold claims gesture ownership.
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS);
        assertTrue(view.mTouchController.mHoldDetector.consumedCurrentGesture());
        assertTrue(view.mTouchController.mHoldDetector.isDraggingTextSelection());
        assertTrue(!view.mTouchController.mMultiFingerTapDetector.isTracking());

        int[] both = {0, 1};
        float[][] pos = {{20, 10}, {300, 10}};
        sendMultiTouch(view, t0, t0 + 500, MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), both, pos);
        sendMultiTouch(view, t0, t0 + 530, MotionEvent.ACTION_POINTER_UP | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), both, pos);
        sendMultiTouch(view, t0, t0 + 550, MotionEvent.ACTION_UP, new int[] {0}, new float[][] {{20, 10}});

        assertEquals("A second finger after long-hold ownership must not paste", 0, sessionClient.pasteRequests);
    }

    @Test
    public void cleanTwoFingerTapTriggersPaste() throws Exception {
        PasteCountingSessionClient sessionClient = new PasteCountingSessionClient();
        TerminalView view = createAttachedTouchView(sessionClient);
        int[] both = {0, 1};
        float[][] pos = {{100, 100}, {300, 100}};

        sendMultiTouch(view, 1000, 1000, MotionEvent.ACTION_DOWN, new int[] {0}, new float[][] {{100, 100}});
        sendMultiTouch(view, 1000, 1015, MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), both, pos);
        sendMultiTouch(view, 1000, 1070, MotionEvent.ACTION_POINTER_UP | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), both, pos);
        sendMultiTouch(view, 1000, 1090, MotionEvent.ACTION_UP, new int[] {0}, new float[][] {{100, 100}});

        assertEquals(1, sessionClient.pasteRequests);
    }

    @Test
    public void fastTwoFingerSwipeOnPointerUpSwitchesSessionWithoutPasting() throws Exception {
        PasteCountingSessionClient sessionClient = new PasteCountingSessionClient();
        TerminalView view = createAttachedTouchView(sessionClient);
        GestureClient client = new GestureClient();
        view.setTerminalViewClient(client);
        int slop = ViewConfiguration.get(view.getContext()).getScaledTouchSlop();
        // Horizontal displacement between swipe threshold (3*slop) and tap slop (4*slop) delivered
        // directly on ACTION_POINTER_UP with no intervening ACTION_MOVE.
        float dx = slop * 3.5f;
        twoFingerGesture(view, new float[][]{{100 + dx, 100}, {300 + dx, 100}});
        assertEquals(1, client.swipes);
        assertEquals(0, sessionClient.pasteRequests);
    }

    @Test
    public void sessionSwitchMidTwoFingerTapCancelsPendingPaste() throws Exception {
        PasteCountingSessionClient firstClient = new PasteCountingSessionClient();
        PasteCountingSessionClient secondClient = new PasteCountingSessionClient();
        TerminalView view = createAttachedTouchView(firstClient);
        TerminalSession second = TerminalViewTestSession.create(40, 20);
        second.updateTerminalSessionClient(secondClient);
        int[] both = {0, 1};
        float[][] pos = {{100, 100}, {300, 100}};

        sendMultiTouch(view, 1000, 1000, MotionEvent.ACTION_DOWN, new int[]{0}, new float[][]{{100, 100}});
        sendMultiTouch(view, 1000, 1015, MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), both, pos);
        view.attachSession(second);
        sendMultiTouch(view, 1000, 1060, MotionEvent.ACTION_POINTER_UP | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), both, pos);
        sendMultiTouch(view, 1000, 1080, MotionEvent.ACTION_UP, new int[]{0}, new float[][]{{100, 100}});

        assertEquals(0, firstClient.pasteRequests);
        assertEquals("Session switch mid-tap must not paste into the newly attached session", 0, secondClient.pasteRequests);
    }

    @Test
    public void sessionSwitchMidSingleFingerTouchCancelsTapAndDragIntoNewSession() throws Exception {
        PasteCountingSessionClient firstClient = new PasteCountingSessionClient();
        PasteCountingSessionClient secondClient = new PasteCountingSessionClient();
        TerminalView view = createAttachedTouchView(firstClient);
        GestureClient client = new GestureClient();
        view.setTerminalViewClient(client);
        TerminalSession second = TerminalViewTestSession.create(40, 20);
        second.updateTerminalSessionClient(secondClient);
        byte[] mouseMode = "\033[?1000h\033[?1006h".getBytes(StandardCharsets.UTF_8);
        second.getEmulator().append(mouseMode, mouseMode.length);

        float x = 1.5f * view.mRenderer.getFontWidth();
        float y = view.mRenderer.mFontLineSpacingAndAscent + 0.5f * view.mRenderer.getFontLineSpacing();
        long now = SystemClock.uptimeMillis();
        sendMultiTouch(view, now, now, MotionEvent.ACTION_DOWN, new int[]{0}, new float[][]{{x, y}});
        view.attachSession(second);
        sendMultiTouch(view, now, now + 30, MotionEvent.ACTION_UP, new int[]{0}, new float[][]{{x, y}});
        assertEquals("Unfinished touch DOWN from session A must not send a tap click into session B",
            "", TerminalViewTestSession.drain(second));
        assertEquals(0, client.taps);

        // A fresh tap starting on session B still works immediately.
        tap(view, x, y);
        ShadowLooper.idleMainLooper();
        assertEquals("\033[<0;2;1M\033[<0;2;1m", TerminalViewTestSession.drain(second));
    }

    @Test
    public void gradualAnchoredVerticalPinchPreservesAccumulatedScaleFactor() throws Exception {
        PasteCountingSessionClient sessionClient = new PasteCountingSessionClient();
        TerminalView view = createAttachedTouchView(sessionClient);
        GestureClient client = new GestureClient();
        view.setTerminalViewClient(client);

        long now = SystemClock.uptimeMillis();
        int[] both = {0, 1};
        int second = 1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT;
        sendMultiTouch(view, now, now, MotionEvent.ACTION_DOWN, new int[]{0}, new float[][]{{100, 100}});
        sendMultiTouch(view, now, now + 10, MotionEvent.ACTION_POINTER_DOWN | second, both,
            new float[][]{{100, 100}, {100, 500}});
        for (int i = 1; i <= 12; i++) {
            sendMultiTouch(view, now, now + 10 + i * 16L, MotionEvent.ACTION_MOVE, both,
                new float[][]{{100, 100}, {100 + i, 500 + 10 * i}});
        }
        sendMultiTouch(view, now, now + 220, MotionEvent.ACTION_POINTER_UP | second, both,
            new float[][]{{100, 100}, {112, 620}});
        sendMultiTouch(view, now, now + 240, MotionEvent.ACTION_UP, new int[]{0}, new float[][]{{100, 100}});
        ShadowLooper.idleMainLooper();

        assertTrue(view.mTouchController.mMultiFingerSwipeDetector.isScaleLocked());
        assertTrue("Gradual anchored vertical pinch must deliver accumulated scale > 1.15, got " + client.maxScale,
            client.maxScale > 1.15f);
        assertEquals(0, client.swipes);
        assertEquals(0, sessionClient.pasteRequests);
    }

    private static MotionEvent obtainMouseEvent(long downTime, long eventTime, int action,
                                                float x, float y, int buttonState) {
        MotionEvent.PointerProperties[] props = new MotionEvent.PointerProperties[]{new MotionEvent.PointerProperties()};
        props[0].id = 0;
        props[0].toolType = MotionEvent.TOOL_TYPE_MOUSE;
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[]{new MotionEvent.PointerCoords()};
        coords[0].x = x;
        coords[0].y = y;
        return MotionEvent.obtain(downTime, eventTime, action, 1, props, coords,
            0, buttonState, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0);
    }

    @Test
    public void windowFocusLossCancelsPendingHoldTimersAndReleasesForwardedMouseButton() throws Exception {
        PasteCountingSessionClient sessionClient = new PasteCountingSessionClient();
        TerminalView view = createAttachedTouchView(sessionClient);
        GestureClient client = new GestureClient();
        view.setTerminalViewClient(client);
        byte[] text = "alpha beta gamma".getBytes(StandardCharsets.UTF_8);
        view.mEmulator.append(text, text.length);

        float x = 1.5f * view.mRenderer.getFontWidth();
        float y = view.mRenderer.mFontLineSpacingAndAscent + 0.5f * view.mRenderer.getFontLineSpacing();
        long now = SystemClock.uptimeMillis();
        sendMultiTouch(view, now, now, MotionEvent.ACTION_DOWN, new int[]{0}, new float[][]{{x, y}});
        ShadowLooper.idleMainLooper(300, TimeUnit.MILLISECONDS);
        view.onWindowFocusChanged(false);
        ShadowLooper.idleMainLooper(600, TimeUnit.MILLISECONDS);
        assertFalse("Pending hold detector must not enter drag selection on window focus loss",
            view.mTouchController.mHoldDetector.isDraggingTextSelection());
        assertTrue("No unfinalized drag selection may exist after window focus loss",
            view.peekTextSelectionCursorController() == null || !view.peekTextSelectionCursorController().hasSelection());
        // Trailing MOVE/UP from the cancelled stream must not produce a tap or selection.
        sendMultiTouch(view, now, now + 920, MotionEvent.ACTION_MOVE, new int[]{0}, new float[][]{{x + 2f, y}});
        sendMultiTouch(view, now, now + 940, MotionEvent.ACTION_UP, new int[]{0}, new float[][]{{x + 2f, y}});
        assertFalse(view.isSelectingText());
        assertEquals(0, client.taps);

        // An already-finalized selection stays intact across window focus loss.
        view.onWindowFocusChanged(true);
        view.getTextSelectionCursorController().setDragSelection(0, 0, 4, 0);
        view.getTextSelectionCursorController().finishDragSelection();
        assertTrue(view.isSelectingText());
        view.onWindowFocusChanged(false);
        assertTrue("Finalized selection must survive window focus loss", view.isSelectingText());
        view.stopTextSelectionMode();

        // Focus loss while holding an external mouse button in TUI mouse mode releases it immediately
        // and prevents the 1.2s escalation timer from firing into the unfocused window.
        view.onWindowFocusChanged(true);
        byte[] mouseMode = "\033[?1000h\033[?1006h".getBytes(StandardCharsets.UTF_8);
        view.mEmulator.append(mouseMode, mouseMode.length);
        TerminalViewTestSession.drain(view.getCurrentSession());

        MotionEvent down = obtainMouseEvent(now, now, MotionEvent.ACTION_DOWN, x, y, MotionEvent.BUTTON_PRIMARY);
        view.onTouchEvent(down);
        down.recycle();
        assertEquals("\033[<0;2;1M", TerminalViewTestSession.drain(view.getCurrentSession()));

        view.onWindowFocusChanged(false);
        assertEquals("Forwarded mouse press must release immediately on window focus loss",
            "\033[<0;2;1m", TerminalViewTestSession.drain(view.getCurrentSession()));
        ShadowLooper.idleMainLooper(1500, TimeUnit.MILLISECONDS);
        assertFalse("Mouse Stage 2 escalation timer must not enter drag selection after window focus loss",
            view.mTouchController.mMousePrimaryDetector.isDraggingTextSelection());
        assertTrue("No mouse escalation selection may exist after window focus loss",
            view.peekTextSelectionCursorController() == null || !view.peekTextSelectionCursorController().hasSelection());
    }

    @Test
    public void singleFingerHoldAndMouseDragApplyFinalUpCoordinatesToSelection() throws Exception {
        PasteCountingSessionClient sessionClient = new PasteCountingSessionClient();
        TerminalView view = createAttachedTouchView(sessionClient);
        Field widthField = TerminalRenderer.class.getDeclaredField("mFontWidth");
        widthField.setAccessible(true);
        widthField.setFloat(view.mRenderer, 10f);
        byte[] text = "alpha beta gamma delta".getBytes(StandardCharsets.UTF_8);
        view.mEmulator.append(text, text.length);

        float fw = view.mRenderer.getFontWidth();
        float y = view.mRenderer.mFontLineSpacingAndAscent + 0.5f * view.mRenderer.getFontLineSpacing();
        long now = SystemClock.uptimeMillis();

        // Single-finger hold on "alpha", MOVE onto "beta" (col 7), then lift directly at the end of "gamma" (col 15).
        sendMultiTouch(view, now, now, MotionEvent.ACTION_DOWN, new int[]{0}, new float[][]{{1.5f * fw, y}});
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS);
        assertTrue(view.mTouchController.mHoldDetector.isDraggingTextSelection());
        sendMultiTouch(view, now, now + 520, MotionEvent.ACTION_MOVE, new int[]{0}, new float[][]{{7.5f * fw, y}});
        sendMultiTouch(view, now, now + 540, MotionEvent.ACTION_UP, new int[]{0}, new float[][]{{15.5f * fw, y}});
        assertTrue(view.isSelectingText());
        assertEquals("alpha beta gamma", view.getSelectedText());
        view.stopTextSelectionMode();

        // External mouse DOWN -> UP across slop with no intervening MOVE selects the spanned characters.
        MotionEvent down = obtainMouseEvent(now + 600, now + 600, MotionEvent.ACTION_DOWN, 0.5f * fw, y, MotionEvent.BUTTON_PRIMARY);
        view.onTouchEvent(down);
        down.recycle();

        MotionEvent up = obtainMouseEvent(now + 600, now + 620, MotionEvent.ACTION_UP, 9.5f * fw, y, 0);
        view.onTouchEvent(up);
        up.recycle();

        assertTrue(view.isSelectingText());
        assertEquals("alpha beta", view.getSelectedText());
    }

    @Test
    public void twoFingerSwipeIsIgnoredWhileSelectingText() throws Exception {
        PasteCountingSessionClient sessionClient = new PasteCountingSessionClient();
        TerminalView view = createAttachedTouchView(sessionClient);
        GestureClient client = new GestureClient();
        view.setTerminalViewClient(client);
        byte[] text = "alpha beta".getBytes(StandardCharsets.UTF_8);
        view.mEmulator.append(text, text.length);

        float y = view.mRenderer.mFontLineSpacingAndAscent + 0.5f * view.mRenderer.getFontLineSpacing();
        long now = SystemClock.uptimeMillis();
        sendMultiTouch(view, now, now, MotionEvent.ACTION_DOWN, new int[]{0}, new float[][]{{15f, y}});
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS);
        sendMultiTouch(view, now, now + 520, MotionEvent.ACTION_UP, new int[]{0}, new float[][]{{15f, y}});
        assertTrue(view.isSelectingText());

        int slop = ViewConfiguration.get(view.getContext()).getScaledTouchSlop();
        float dx = slop * 5f;
        twoFingerGesture(view, new float[][]{{100 + dx, 100}, {300 + dx, 100}});
        assertEquals("Two-finger swipe must not switch sessions while text selection is active", 0, client.swipes);
        assertTrue(view.isSelectingText());
    }
}
