package com.termux.view;

import static org.junit.Assert.assertEquals;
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
        assertTrue(view.mHoldDetector.consumedCurrentGesture());
        assertTrue(view.mHoldDetector.isDraggingTextSelection());
        assertTrue(!view.mMultiFingerTapDetector.isTracking());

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
}
