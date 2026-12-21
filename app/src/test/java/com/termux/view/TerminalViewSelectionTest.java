package com.termux.view;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.app.Application;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.ColorDrawable;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.ViewGroup;

import com.termux.shared.termux.terminal.TermuxTerminalViewClientBase;
import com.termux.terminal.TerminalViewTestSession;
import com.termux.terminal.TextStyle;
import com.termux.view.textselection.TextSelectionCursorController;
import com.termux.view.textselection.TextSelectionHandleView;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.util.ReflectionHelpers;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class, sdk = 33)
public class TerminalViewSelectionTest {
    private TerminalView view;
    private TextSelectionCursorController selection;
    private TextSelectionHandleView start, end;

    @Before public void setup() {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        view = new TerminalView(activity, null);
        view.setTerminalViewClient(new TermuxTerminalViewClientBase());
        view.setFocusableInTouchMode(true);
        view.setTextSize(20);
        // Fixed 40x10 terminal, with a nonzero top inset.
        ReflectionHelpers.setField(view.mRenderer, "mFontWidth", 10f);
        ReflectionHelpers.setField(view.mRenderer, "mFontLineSpacing", 20);
        ReflectionHelpers.setField(view.mRenderer, "mFontLineSpacingAndAscent", 4);
        activity.setContentView(view, new ViewGroup.LayoutParams(400, 204));
        view.layout(0, 0, 400, 204);
        view.attachSession(TerminalViewTestSession.create(40, 10));
        ShadowLooper.idleMainLooper();
        selection = view.getTextSelectionCursorController();
        start = ReflectionHelpers.getField(selection, "mStartHandle");
        end = ReflectionHelpers.getField(selection, "mEndHandle");
    }

    private void emit(String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        view.mEmulator.append(bytes, bytes.length);
        view.onScreenUpdated();
    }

    private int[] selectors() {
        int[] bounds = new int[4];
        selection.getSelectors(bounds);
        return bounds;
    }

    private void assertRenderedRange(int row, int from, int to, String expected) {
        int[] bounds = selectors();
        assertArrayEquals(new int[]{row, row, from, to}, bounds);
        assertEquals(expected, selection.getSelectedText());

        // With the cursor hidden, the only runs painted in the terminal background color
        // are the actual reverse-video selection. Record those runs, including combining marks.
        StringBuilder highlighted = new StringBuilder();
        Canvas canvas = new Canvas() {
            @Override public void drawTextRun(char[] text, int index, int count, int contextIndex,
                                              int contextCount, float x, float y, boolean rtl, Paint paint) {
                if (paint.getColor() == view.mEmulator.mColors.mCurrentColors[TextStyle.COLOR_INDEX_BACKGROUND]) {
                    highlighted.append(text, index, count);
                }
            }
        };
        view.mRenderer.render(view.mEmulator, canvas, view.getTopRow(), bounds[0], bounds[1], bounds[2], bounds[3]);
        assertEquals(expected, highlighted.toString());
    }

    @Test public void wideAndCombiningCharactersHaveIdenticalRenderedAndCopiedRanges() {
        emit("\033[?25lA中B\r\ne\u0301 abc");
        for (int col = 1; col <= 2; col++) {
            selection.setDragSelection(col, 0, col, 0);
            assertRenderedRange(0, 1, 2, "中");
            selection.setDragSelection(0, 0, col, 0);
            assertRenderedRange(0, 0, 2, "A中");
            selection.setDragSelection(3, 0, col, 0);
            assertRenderedRange(0, 1, 3, "中B");
        }
        selection.setDragSelection(0, 1, 0, 1);
        assertRenderedRange(1, 0, 0, "e\u0301");
        selection.setDragSelection(0, 1, 4, 1);
        assertRenderedRange(1, 0, 4, "e\u0301 abc");
        selection.beginDragSelection(3, 1);
        assertRenderedRange(1, 2, 4, "abc");
    }

    @Test public void holdOnEitherRowOfWrappedUrlRetainsWholeWordOnRelease() {
        String url = "https://example.org/path/to/a/long/resource?query=1";
        emit("go " + url + " done");
        for (int row = 0; row <= 1; row++) {
            long now = SystemClock.uptimeMillis();
            MotionEvent down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 55, 14 + row * 20, 0);
            MotionEvent up = MotionEvent.obtain(now, now + 500, MotionEvent.ACTION_UP, 55, 14 + row * 20, 0);
            try {
                view.onTouchEvent(down);
                idle(500);
                assertArrayEquals(new int[]{0, 1, 3, 3 + url.length() - 41}, selectors());
                assertEquals(url, selection.getSelectedText());
                view.onTouchEvent(up);
            } finally {
                down.recycle();
                up.recycle();
            }
            assertEquals(url, view.getSelectedText());
            view.stopTextSelectionMode();
            assertFalse(view.isSelectingText());
        }
    }

    @Test public void draggingAcrossMultiRowAnchorRetainsBothEndsAndFollowsOutput() {
        String path = "/home/termux/work/terminal/long/file/path/log";
        emit("cat " + path + " end");
        selection.beginDragSelection(1, 1);
        selection.updateAnchoredDragSelection(0, 0);
        assertEquals("cat " + path, selection.getSelectedText());
        selection.updateAnchoredDragSelection(10, 0);
        assertEquals(path, selection.getSelectedText());
        selection.updateAnchoredDragSelection(4 + path.length() - 40 + 3, 1);
        assertEquals(path + " end", selection.getSelectedText());
        emit("\033[10;1H\r\n");
        selection.updateAnchoredDragSelection(0, -1);
        assertEquals("cat " + path, selection.getSelectedText());
        selection.updateAnchoredDragSelection(0, 0);
        assertEquals(path, selection.getSelectedText());
    }

    @Test public void inferredJoinIsOnlyUsedForTheWordNotForManualSelection() {
        String full = "0123456789012345678901234567890123456789";
        emit(full + "\r\nnext word");
        selection.beginDragSelection(2, 1);
        assertEquals(full + "next", selection.getSelectedText());
        selection.setDragSelection(0, 0, 3, 1);
        assertEquals(full + "\nnext", selection.getSelectedText());
    }

    private static void idle(long ms) {
        ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS);
    }

    /** Raw coordinates use the terminal's screen origin, not the moving popup's origin. */
    private void touch(TextSelectionHandleView handle, int action, float x, float y) {
        int[] origin = new int[2];
        view.getLocationOnScreen(origin);
        long now = SystemClock.uptimeMillis();
        MotionEvent event = MotionEvent.obtain(now, now, action, origin[0] + x, origin[1] + y, 0);
        try {
            assertTrue(handle.onTouchEvent(event));
        } finally {
            event.recycle();
        }
    }

    @Test public void touchingEitherHandleDoesNotJumpAndDragDeltasUseFontMetrics() {
        // Fractional cell width and tall lines make a fixed pixel offset particularly visible.
        ReflectionHelpers.setField(view.mRenderer, "mFontWidth", 8.25f);
        ReflectionHelpers.setField(view.mRenderer, "mFontLineSpacing", 34);
        selection.setDragSelection(4, 1, 11, 2);
        selection.finishDragSelection();
        touch(end, MotionEvent.ACTION_DOWN, 105, 117);
        touch(end, MotionEvent.ACTION_MOVE, 105, 117);
        touch(end, MotionEvent.ACTION_MOVE, 106, 118);
        assertArrayEquals(new int[]{1, 2, 4, 11}, selectors());
        touch(end, MotionEvent.ACTION_MOVE, 113.25f, 151);
        touch(end, MotionEvent.ACTION_UP, 113.25f, 151);
        assertArrayEquals(new int[]{1, 3, 4, 12}, selectors());

        touch(start, MotionEvent.ACTION_DOWN, 25, 89);
        touch(start, MotionEvent.ACTION_MOVE, 25, 89);
        assertArrayEquals(new int[]{1, 3, 4, 12}, selectors());
        touch(start, MotionEvent.ACTION_MOVE, 16.75f, 55);
        touch(start, MotionEvent.ACTION_UP, 16.75f, 55);
        assertArrayEquals(new int[]{0, 3, 3, 12}, selectors());
    }

    private void history() {
        StringBuilder lines = new StringBuilder();
        for (int i = 0; i < 36; i++) lines.append("row ").append(i).append(" text\r\n");
        emit(lines.toString());
        view.setTopRow(-8);
    }

    private void showHandlesInHistory() {
        history();
        selection.setDragSelection(2, -5, 8, -4);
        selection.finishDragSelection();
    }

    @Test public void handleEdgeScrollingIsTimedReprojectsTheCellAndStopsOnUpOrCancel() {
        showHandlesInHistory();
        touch(start, MotionEvent.ACTION_DOWN, 15, 92);
        for (int i = 0; i < 20; i++) touch(start, MotionEvent.ACTION_MOVE, 15, 3 + i % 2);
        assertEquals("MOVE frequency cannot advance history", -8, view.getTopRow());
        idle(185);
        assertEquals(-11, view.getTopRow());
        assertArrayEquals(new int[]{-11, -4, 2, 8}, selectors());
        touch(start, MotionEvent.ACTION_UP, 15, 4);
        idle(185);
        assertEquals(-11, view.getTopRow());
        assertTrue(view.isSelectingText());

        touch(end, MotionEvent.ACTION_DOWN, 97, 172);
        touch(end, MotionEvent.ACTION_MOVE, 97, 203);
        idle(185);
        assertEquals(-8, view.getTopRow());
        assertArrayEquals(new int[]{-11, 1, 2, 8}, selectors());
        touch(end, MotionEvent.ACTION_CANCEL, 97, 203);
        idle(185);
        assertEquals(-8, view.getTopRow());
        assertFalse(end.isDragging());
    }

    @Test public void hideAndSessionSwitchStopPendingHandleAutoScroll() {
        showHandlesInHistory();
        touch(start, MotionEvent.ACTION_DOWN, 15, 92);
        touch(start, MotionEvent.ACTION_MOVE, 15, 2);
        view.stopTextSelectionMode();
        idle(200);
        assertEquals(-8, view.getTopRow());
        assertFalse(start.isDragging());

        selection.setDragSelection(2, -5, 8, -4);
        selection.finishDragSelection();
        touch(start, MotionEvent.ACTION_DOWN, 15, 92);
        touch(start, MotionEvent.ACTION_MOVE, 15, 2);
        view.attachSession(TerminalViewTestSession.create(40, 10));
        history();
        idle(200);
        assertFalse(view.isSelectingText());
        assertFalse(start.isDragging());
        assertEquals(-8, view.getTopRow());
    }

    @Test public void endHandleAtRightEdgeSurvivesHalfPixelHotspotRounding() {
        // Fit the 40-column view exactly inside Robolectric's 320px window so clip.right == 320 == getPointX(40).
        ReflectionHelpers.setField(view.mRenderer, "mFontWidth", 8f);
        view.layout(0, 0, 320, 204);
        // Simulate 420dpi LEFT handle (126px wide -> mHotspotX = 94.5f) after right-edge orientation flip.
        ReflectionHelpers.setField(end, "mHandleLeftDrawable", new ColorDrawable() {
            @Override public int getIntrinsicWidth() { return 126; }
            @Override public int getIntrinsicHeight() { return 126; }
        });
        selection.setDragSelection(0, 0, 39, 0);
        selection.finishDragSelection();
        ShadowLooper.idleMainLooper();
        float hotspotX = ReflectionHelpers.getField(end, "mHotspotX");
        int pointX = ReflectionHelpers.getField(end, "mPointX");
        assertEquals(94.5f, hotspotX, 0.001f);
        assertEquals(321, Math.round(pointX + hotspotX));
        assertTrue("End handle at full-width right edge must stay visible without double-rounding past clip.right",
            end.isShowing());
    }
}
