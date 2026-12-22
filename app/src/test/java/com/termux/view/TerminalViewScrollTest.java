package com.termux.view;

import static com.termux.terminal.TerminalViewTestSession.drain;
import static org.junit.Assert.*;

import android.app.Activity;
import android.app.Application;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;

import com.termux.shared.termux.terminal.TermuxTerminalViewClientBase;
import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalViewTestSession;
import com.termux.view.textselection.TextSelectionCursorController;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.util.ReflectionHelpers;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

/** Exercises the real gesture listener, Android frame callbacks and bytes destined for the PTY. */
@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class, sdk = 33)
public class TerminalViewScrollTest {
    private TerminalView view;
    private TerminalSession session;

    @Before public void setup() {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        view = new TerminalView(activity, null);
        view.setTerminalViewClient(new TermuxTerminalViewClientBase());
        view.setTextSize(20);
        // Deterministic 10x20 cells with a 4px top inset, independent of host font metrics.
        ReflectionHelpers.setField(view.mRenderer, "mFontWidth", 10f);
        ReflectionHelpers.setField(view.mRenderer, "mFontLineSpacing", 20);
        ReflectionHelpers.setField(view.mRenderer, "mFontLineSpacingAndAscent", 4);
        activity.setContentView(view, new ViewGroup.LayoutParams(400, 124));
        view.layout(0, 0, 400, 124);
        session = TerminalViewTestSession.create(40, 6);
        view.attachSession(session);
        ShadowLooper.idleMainLooper();
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
    }

    @After public void tearDown() {
        view.cancelFling();
        ShadowChoreographer.reset();
    }

    private void emit(String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        view.mEmulator.append(bytes, bytes.length);
        view.onScreenUpdated();
    }

    private void history(int lines) {
        StringBuilder output = new StringBuilder("row0");
        for (int i = 1; i < lines; i++) output.append("\r\nrow").append(i);
        emit(output.toString());
    }

    private Runnable fling(float velocity) {
        long now = SystemClock.uptimeMillis();
        MotionEvent up = MotionEvent.obtain(now, now, MotionEvent.ACTION_UP, 30, 50, 0);
        try {
            assertTrue(view.mTouchController.mGestureRecognizer.mListener.onFling(up, 0, velocity));
        } finally {
            up.recycle();
        }
        assertNotNull(view.mTouchController.mFlingRunnable);
        return view.mTouchController.mFlingRunnable;
    }

    private void frame() {
        ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS);
    }

    @Test public void downTakesOverFlingAndConsecutiveFlingOwnsTheScroller() {
        history(80);
        Runnable first = fling(5000);
        frame();
        int heldRow = view.getTopRow();
        assertTrue(heldRow < 0);
        long now = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 30, 50, 0);
        try {
            view.onTouchEvent(down);
            assertNull(view.mTouchController.mFlingRunnable);
            assertTrue(view.mTouchController.mScroller.isFinished());
            first.run(); // A callback already dequeued at takeover cannot move the viewport.
            frame();
            assertEquals(heldRow, view.getTopRow());
            down.setAction(MotionEvent.ACTION_CANCEL);
            view.onTouchEvent(down);
        } finally {
            down.recycle();
        }

        view.setTopRow(-30);
        Runnable previous = fling(5000);
        Runnable replacement = fling(-5000);
        assertNotSame(previous, replacement);
        previous.run();
        assertSame(replacement, view.mTouchController.mFlingRunnable);
        // Scroller interpolates the clamped distance; the first frame can be sub-cell.
        ShadowLooper.idleMainLooper(96, TimeUnit.MILLISECONDS);
        assertTrue("new fling did not move toward bottom: " + view.getTopRow(), view.getTopRow() > -30);
        assertEquals("", drain(session));
    }

    @Test public void enteringAlternateScreenMidFlingCannotTurnHistoryMotionIntoArrowKeys() {
        history(80);
        Runnable stale = fling(5000);
        frame();
        assertTrue(view.getTopRow() < 0);
        assertSame(stale, view.mTouchController.mFlingRunnable);
        emit("\033[?1049h");
        assertNull(view.mTouchController.mFlingRunnable);
        assertTrue(view.mTouchController.mScroller.isFinished());
        stale.run();
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS);
        assertEquals(0, view.getTopRow());
        assertEquals("", drain(session));
    }

    @Test public void alternateScreenFlingWithoutMouseTrackingSendsBoundedArrowSteps() {
        emit("\033[?1049h");
        assertFalse(view.mEmulator.isMouseTrackingActive());
        // Simulate jank: enough pixels accumulate between frames to exercise the six-step cap.
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(240));
        assertFlingSteps(12000, "\033[A");
        assertFlingSteps(-12000, "\033[B");
    }

    private void assertFlingSteps(float velocity, String arrow) {
        fling(velocity);
        int total = 0, peak = 0;
        for (int i = 0; i < 36 && view.mTouchController.mFlingRunnable != null; i++) {
            ShadowLooper.idleMainLooper(240, TimeUnit.MILLISECONDS);
            String keys = drain(session);
            assertEquals("", keys.replace(arrow, ""));
            int steps = keys.length() / arrow.length();
            peak = Math.max(peak, steps);
            total += steps;
        }
        assertNull("fling did not finish, steps=" + total + ", y=" + view.mTouchController.mScroller.getCurrY()
            + ", duration=" + view.mTouchController.mScroller.getDuration(), view.mTouchController.mFlingRunnable);
        assertEquals("peak keys per frame", 6, peak);
        assertTrue("unbounded fling: " + total, total <= 64);
        assertEquals(0, view.getTopRow());
    }

    private boolean wheel(float vertical, float horizontal, int column, int row) {
        MotionEvent.PointerProperties pointer = new MotionEvent.PointerProperties();
        pointer.id = 0;
        pointer.toolType = MotionEvent.TOOL_TYPE_MOUSE;
        MotionEvent.PointerCoords coords = new MotionEvent.PointerCoords();
        coords.x = (column - 0.5f) * 10;
        coords.y = 4 + (row - 0.5f) * 20;
        coords.setAxisValue(MotionEvent.AXIS_VSCROLL, vertical);
        coords.setAxisValue(MotionEvent.AXIS_HSCROLL, horizontal);
        long now = SystemClock.uptimeMillis();
        MotionEvent event = MotionEvent.obtain(now, now, MotionEvent.ACTION_SCROLL, 1,
            new MotionEvent.PointerProperties[]{pointer}, new MotionEvent.PointerCoords[]{coords},
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0);
        try {
            return view.onGenericMotionEvent(event);
        } finally {
            event.recycle();
        }
    }

    @Test public void horizontalWheelIsIgnoredAndFractionalDeltasAccumulateAcrossEvents() {
        history(16);
        assertFalse(wheel(0, 1, 2, 2));
        assertEquals(0, view.getTopRow());
        for (int i = 1; i <= 8; i++) {
            assertTrue(wheel(0.125f, 0, 2, 2));
            assertEquals(-(i * 3 / 8), view.getTopRow());
        }
        assertFalse(wheel(0, -1, 2, 2));
        assertEquals(-3, view.getTopRow());
        assertTrue(wheel(-1, 0, 2, 2));
        assertEquals(0, view.getTopRow());
        assertEquals("", drain(session));
    }

    @Test public void trackedWheelTargetsTheCurrentTuiPane() {
        emit("\033[?1049h\033[?1000h\033[?1006h");
        assertFalse(wheel(0, 1, 2, 2));
        assertEquals("", drain(session));
        wheel(0.5f, 0, 2, 2);
        assertEquals("\033[<64;2;2M", drain(session));
        wheel(0.5f, 0, 32, 5);
        assertEquals("\033[<64;32;5M\033[<64;32;5M", drain(session));
        wheel(-0.5f, 0, 3, 4);
        assertEquals("\033[<65;3;4M", drain(session));
    }

    private void shiftPage(int key) {
        KeyEvent event = new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, key, 0, KeyEvent.META_SHIFT_ON);
        assertTrue(view.onKeyDown(key, event));
    }

    @Test public void shiftPageIsLocalOnMainEvenWithMouseTrackingButReachesAlternateTui() {
        history(20);
        for (String mode : new String[]{"\033[?1000l", "\033[?1000h"}) {
            emit(mode);
            shiftPage(KeyEvent.KEYCODE_PAGE_UP);
            assertEquals(-6, view.getTopRow());
            shiftPage(KeyEvent.KEYCODE_PAGE_DOWN);
            assertEquals(0, view.getTopRow());
            assertEquals("", drain(session));
        }
        emit("\033[?1049h");
        shiftPage(KeyEvent.KEYCODE_PAGE_UP);
        shiftPage(KeyEvent.KEYCODE_PAGE_DOWN);
        assertEquals("\033[5;2~\033[6;2~", drain(session));
    }

    @Test public void setTopRowRefreshesCursorAnchorAndExposesOnlyTheVisibleRows() {
        history(16);
        InputConnection connection = view.onCreateInputConnection(new EditorInfo());
        assertTrue(connection.requestCursorUpdates(InputConnection.CURSOR_UPDATE_MONITOR
            | InputConnection.CURSOR_UPDATE_IMMEDIATE));
        assertTrue(view.mImeBridge.mLastCursorAnchorVisible);
        view.setTopRow(-3);
        assertTrue(view.mImeBridge.mCursorAnchorInfoUpdatePending);
        assertEquals("row7\nrow8\nrow9\nrow10\nrow11\nrow12", view.getText());
        frame();
        assertFalse(view.mImeBridge.mCursorAnchorInfoUpdatePending);
        assertFalse(view.mImeBridge.mLastCursorAnchorVisible);
        view.setTopRow(0);
        frame();
        assertTrue(view.mImeBridge.mLastCursorAnchorVisible);
        assertEquals("row10\nrow11\nrow12\nrow13\nrow14\nrow15", view.getText());
    }

    @Test public void narrowResizeDiscardsOnlyFullyClippedSelectionsIncludingWideGlyphs() {
        view.layout(0, 0, 800, 124);
        assertEquals(80, view.mEmulator.mColumns);
        emit("中😀\033[1;40HXab中😀");
        TextSelectionCursorController selection = view.getTextSelectionCursorController();
        selection.setDragSelection(42, 0, 45, 0);
        selection.finishDragSelection();
        assertEquals("中😀", view.getSelectedText());
        view.layout(0, 0, 400, 124);
        assertEquals(40, view.mEmulator.mColumns);
        assertFalse(selection.hasSelection());
        assertFalse(view.isSelectingText());
        assertEquals("", view.mEmulator.getSelectedText(42, 0, 45, 0));

        view.layout(0, 0, 800, 124);
        selection.setDragSelection(39, 0, 45, 0);
        selection.finishDragSelection();
        view.layout(0, 0, 400, 124);
        assertTrue(view.isSelectingText());
        assertEquals("X", view.getSelectedText());
        int[] selectors = new int[4];
        selection.getSelectors(selectors);
        assertArrayEquals(new int[]{0, 0, 39, 39}, selectors);
        emit("\033[?1049h");
        assertFalse(selection.hasSelection());
    }

    @Test public void dragCanContinueFromFirstSurvivingColumnWhenItsAnchorRowIsClipped() {
        view.layout(0, 0, 800, 124);
        emit("first\r\nsecond-row");
        TextSelectionCursorController selection = view.getTextSelectionCursorController();
        selection.beginCharDragSelection(55, 0);
        selection.updateAnchoredDragSelection(3, 1);
        view.layout(0, 0, 400, 124);
        assertEquals("seco", selection.getSelectedText());
        selection.updateAnchoredDragSelection(6, 1);
        assertEquals("second-", selection.getSelectedText());
    }

    @Test public void heightResizeShiftsActiveSelectionToFollowItsText() {
        view.layout(0, 0, 400, 124); // 40x6
        emit("row0\r\nrow1\r\nrow2\r\nrow3\r\nrow4\r\nrow5");
        TextSelectionCursorController selection = view.getTextSelectionCursorController();
        selection.setDragSelection(0, 2, 3, 2);
        selection.finishDragSelection();
        assertEquals("row2", view.getSelectedText());

        // Shrink from 6 rows to 4 rows: row2 rotates from y=2 to y=0, selection must follow it.
        view.layout(0, 0, 400, 84);
        assertEquals(4, view.mEmulator.mRows);
        assertTrue(view.isSelectingText());
        assertEquals("row2", view.getSelectedText());

        // Expanding back to 6 rows shifts selection back cleanly.
        view.layout(0, 0, 400, 124);
        assertEquals(6, view.mEmulator.mRows);
        assertEquals("row2", view.getSelectedText());
    }

    @Test public void altScreenFlingStopsOnKeyboardInputOrWindowFocusLoss() {
        emit("\033[?1049h");
        fling(3900);
        frame();
        assertTrue("First alt-screen fling frame should emit scroll arrows", drain(session).contains("\033[A"));

        // Typing a character must cancel the active alt-screen fling so no more arrows follow.
        view.inputCodePoint(0, 'x', false, false);
        assertEquals("x", drain(session));
        frame();
        assertEquals("", drain(session));

        // Losing window focus must also cancel an in-progress alt-screen fling.
        fling(3900);
        frame();
        assertTrue(drain(session).contains("\033[A"));
        view.onWindowFocusChanged(false);
        frame();
        assertEquals("", drain(session));

        // Shared paste preparation (flushComposingText) must cancel alt-screen flings even without composing text.
        fling(3900);
        frame();
        assertTrue(drain(session).contains("\033[A"));
        view.flushComposingText();
        frame();
        assertEquals("", drain(session));
    }

    @Test public void widthReflowRemapsSelectionAcrossNarrowWrapAndWidenUnwrap() {
        view.layout(0, 0, 80, 124); // 8x6
        assertEquals(8, view.mEmulator.mColumns);
        emit("abcdefgh\r\nGOOD");
        TextSelectionCursorController selection = view.getTextSelectionCursorController();
        selection.setDragSelection(0, 1, 3, 1);
        selection.finishDragSelection();
        assertEquals("GOOD", view.getSelectedText());

        // Narrowing 8 -> 4 wraps "abcdefgh" across rows 0..1 and pushes "GOOD" to row 2.
        view.layout(0, 0, 40, 124); // 4x6
        assertEquals(4, view.mEmulator.mColumns);
        assertTrue(view.isSelectingText());
        assertEquals("GOOD", view.getSelectedText());

        // Select wrapped tail "efgh" on row 1 cols 0..3, then widen 4 -> 8 so it joins row 0 cols 4..7.
        selection.setDragSelection(0, 1, 3, 1);
        selection.finishDragSelection();
        assertEquals("efgh", view.getSelectedText());
        view.layout(0, 0, 80, 124); // 8x6
        assertTrue(view.isSelectingText());
        assertEquals("efgh", view.getSelectedText());
    }

    @Test public void wideningPartiallyMergesWrappedRowWithoutLosingSelectedTail() {
        view.layout(0, 0, 40, 84); // 4x4
        emit("abcdefgh");
        TextSelectionCursorController selection = view.getTextSelectionCursorController();
        selection.setDragSelection(2, 1, 3, 1);
        selection.finishDragSelection();
        assertEquals("gh", view.getSelectedText());
        view.layout(0, 0, 60, 84); // abcdef / gh
        assertTrue(view.isSelectingText());
        int[] selectors = new int[4];
        selection.getSelectors(selectors);
        assertArrayEquals(new int[]{1, 1, 0, 1}, selectors);
        assertEquals("gh", view.getSelectedText());
    }

    @Test public void narrowingMapsCrossRowSelectionAndDragToExactWrappedCells() {
        view.layout(0, 0, 80, 124); // 8x6
        emit("abcdefgh\r\nGOOD");
        TextSelectionCursorController selection = view.getTextSelectionCursorController();
        selection.beginCharDragSelection(6, 0);
        selection.updateAnchoredDragSelection(1, 1);
        assertEquals("gh\nGO", selection.getSelectedText());
        view.layout(0, 0, 40, 124); // abcd / efgh / GOOD
        int[] selectors = new int[4];
        selection.getSelectors(selectors);
        assertArrayEquals(new int[]{1, 2, 2, 1}, selectors);
        assertEquals("gh\nGO", selection.getSelectedText());
        selection.updateAnchoredDragSelection(1, 1);
        assertEquals("fg", selection.getSelectedText());
        selection.updateAnchoredDragSelection(1, 2);
        selection.finishDragSelection();
        assertEquals("gh\nGO", view.getSelectedText());
    }

    @Test public void narrowingClipsEvictedHistoryWithoutLosingTheSurvivingEndpoint() {
        view.layout(0, 0, 80, 124);
        StringBuilder text = new StringBuilder();
        for (int row = 0; row < 100; row++) {
            if (row > 0) text.append("\r\n");
            text.append(row == 50 ? "SURVIVES" : "abcdefgh");
        }
        emit(text.toString());
        // The 100-row ring will retain only old rows 50..99 after every line splits in two.
        TextSelectionCursorController selection = view.getTextSelectionCursorController();
        selection.setDragSelection(6, -45, 5, -44);
        assertEquals("gh\nSURVIV", selection.getSelectedText());
        view.layout(0, 0, 40, 124);
        assertTrue(selection.hasSelection());
        assertEquals("SURVIV", selection.getSelectedText());
        int[] selectors = new int[4];
        selection.getSelectors(selectors);
        assertArrayEquals(new int[]{-94, -93, 0, 1}, selectors);
    }

    @Test public void shiftAndCtrlHomeEndJumpToHistoryEdgesOnMainEvenWhenScrollLockedAndReachAltTui() {
        history(30); // 30 lines on 6-row screen -> activeTranscriptRows = 24
        assertEquals(0, view.getTopRow());

        // Enable Scrl lock and mouse tracking on main screen: both Shift+Home/End and Ctrl+Home/End
        // must jump straight to -24 / 0 without leaking escape bytes into the PTY.
        view.mEmulator.toggleAutoScrollDisabled();
        emit("\033[?1000h");

        assertTrue(view.onKeyDown(KeyEvent.KEYCODE_MOVE_HOME,
            new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MOVE_HOME, 0, KeyEvent.META_CTRL_ON)));
        assertEquals(-24, view.getTopRow());
        assertEquals("", drain(session));

        assertTrue(view.onKeyDown(KeyEvent.KEYCODE_MOVE_END,
            new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MOVE_END, 0, KeyEvent.META_CTRL_ON)));
        assertEquals(0, view.getTopRow());
        assertEquals("", drain(session));

        assertTrue(view.onKeyDown(KeyEvent.KEYCODE_MOVE_HOME,
            new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MOVE_HOME, 0, KeyEvent.META_SHIFT_ON)));
        assertEquals(-24, view.getTopRow());
        assertEquals("", drain(session));

        assertTrue(view.onKeyDown(KeyEvent.KEYCODE_MOVE_END,
            new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MOVE_END, 0, KeyEvent.META_SHIFT_ON)));
        assertEquals(0, view.getTopRow());
        assertEquals("", drain(session));

        // On alternate screen (?1049h), all four combinations pass straight through to the TUI.
        emit("\033[?1049h");
        assertTrue(view.onKeyDown(KeyEvent.KEYCODE_MOVE_HOME,
            new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MOVE_HOME, 0, KeyEvent.META_SHIFT_ON)));
        assertTrue(view.onKeyDown(KeyEvent.KEYCODE_MOVE_END,
            new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MOVE_END, 0, KeyEvent.META_SHIFT_ON)));
        assertTrue(view.onKeyDown(KeyEvent.KEYCODE_MOVE_HOME,
            new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MOVE_HOME, 0, KeyEvent.META_CTRL_ON)));
        assertTrue(view.onKeyDown(KeyEvent.KEYCODE_MOVE_END,
            new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MOVE_END, 0, KeyEvent.META_CTRL_ON)));
        assertEquals("\033[1;2H\033[1;2F\033[1;5H\033[1;5F", drain(session));
    }

    @Test public void wideningPastOmittedWidePaddingDoesNotExpandSelectionOntoNextWideGlyph() {
        view.layout(0, 0, 40, 124); // 4 columns x 6 rows
        emit("abc界");
        TextSelectionCursorController selection = view.getTextSelectionCursorController();
        // Row 0 is "abc_" where col 3 is omitted WIDE_PADDING before '界' on row 1.
        selection.setDragSelection(0, 0, 3, 0);
        assertEquals("abc", selection.getSelectedText());

        // Widening to 6 columns merges '界' onto row 0 cols 3..4; selection must stay "abc".
        view.layout(0, 0, 60, 124);
        assertTrue(selection.hasSelection());
        assertEquals("abc", selection.getSelectedText());

        // Selecting only the omitted padding cell drops cleanly instead of expanding onto '界'.
        view.layout(0, 0, 40, 124);
        selection.setDragSelection(3, 0, 3, 0);
        view.layout(0, 0, 60, 124);
        assertFalse(selection.hasSelection());

        // An active drag anchored on an omitted wide-wrap padding cell cancels cleanly on reflow
        // instead of snapping its anchor onto the preceding character and expanding when reversed.
        emit("\033[2J\033[H");
        view.layout(0, 0, 40, 124);
        emit("abcdefg界");
        selection.beginCharDragSelection(3, 1);
        selection.updateAnchoredDragSelection(0, 1);
        assertEquals("efg", selection.getSelectedText());
        view.layout(0, 0, 70, 124);
        assertFalse(selection.hasSelection());
        selection.updateAnchoredDragSelection(0, 1);
        assertFalse(selection.hasSelection());
    }
}
