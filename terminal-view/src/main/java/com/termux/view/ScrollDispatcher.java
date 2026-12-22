package com.termux.view;

import android.view.KeyEvent;

import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalSession;

/** One row convention for touch, wheel and momentum: negative is toward older text. */
final class ScrollDispatcher {
    private static final int MAX_STEPS_PER_FRAME = 6;
    private static final long WHEEL_TIMEOUT_MS = 500;
    private final TerminalView view;
    private final TerminalTouchController touch;
    private float mTouchRemainder;
    private float mWheelRemainder;
    private long mLastWheelTime;

    ScrollDispatcher(TerminalView view, TerminalTouchController touch) {
        this.view = view;
        this.touch = touch;
    }

    void reset() {
        mTouchRemainder = mWheelRemainder = 0;
        mLastWheelTime = 0;
    }

    void drag(float x, float y, float distanceY) {
        int spacing = Math.max(1, view.mRenderer.mFontLineSpacing);
        float pixels = distanceY + mTouchRemainder;
        int rows = (int) (pixels / spacing);
        mTouchRemainder = pixels - rows * spacing;
        scroll(x, y, rows);
    }

    void wheel(float x, float y, float vertical, long time) {
        float delta = -vertical * 3f;
        if (time - mLastWheelTime > WHEEL_TIMEOUT_MS || time < mLastWheelTime || delta * mWheelRemainder < 0)
            mWheelRemainder = 0;
        mLastWheelTime = time;
        mWheelRemainder += delta;
        int rows = (int) mWheelRemainder;
        mWheelRemainder -= rows;
        scroll(x, y, rows);
    }

    void scroll(float x, float y, int rows) {
        if (rows == 0 || view.mEmulator == null) return;
        boolean mouse = view.mEmulator.isMouseTrackingActive();
        if (!mouse && !view.mEmulator.isAlternateBufferActive()) {
            view.scrollHistoryBy(rows);
            return;
        }
        boolean up = rows < 0;
        for (int i = 0; i < Math.abs(rows); i++) {
            if (mouse) {
                touch.sendMouseEventCodeAt(up ? TerminalEmulator.MOUSE_WHEELUP_BUTTON : TerminalEmulator.MOUSE_WHEELDOWN_BUTTON, x, y, true);
            } else {
                view.handleKeyCode(up ? KeyEvent.KEYCODE_DPAD_UP : KeyEvent.KEYCODE_DPAD_DOWN, 0);
            }
        }
    }

    /** A fling owns its target for its entire lifetime. Never retain the detector's recycled event. */
    final class Fling implements Runnable {
        private final TerminalSession session = view.mTermSession;
        private final TerminalEmulator emulator = view.mEmulator;
        private final boolean alt = emulator.isAlternateBufferActive();
        private final boolean mouse = emulator.isMouseTrackingActive();
        private final int spacing = Math.max(1, view.mRenderer.mFontLineSpacing);
        private final float x, y;
        private final int startY, minY, maxY;
        private int emittedRows;

        Fling(float x, float y, float velocityY) {
            this.x = x;
            this.y = y;
            if (mouse || alt) {
                startY = 0;
                maxY = Math.max(emulator.mRows * 6, 64) * spacing;
                minY = -maxY;
            } else {
                startY = view.mTopRow * spacing;
                minY = -emulator.getScreen().getActiveTranscriptRows() * spacing;
                maxY = 0;
            }
            touch.mScroller.fling(0, startY, 0, -(int) velocityY, 0, 0, minY, maxY);
        }

        @Override
        public void run() {
            // A callback already taken out of the queue must not cancel its replacement.
            if (touch.mFlingRunnable != this) return;
            if (view.mTermSession != session || view.mEmulator != emulator
                || emulator.isAlternateBufferActive() != alt || emulator.isMouseTrackingActive() != mouse) {
                touch.cancelFling();
                return;
            }

            touch.mScroller.computeScrollOffset();
            int currY = touch.mScroller.getCurrY();
            // Quantize cumulative pixels, not frame deltas. Apply only the new steps to the
            // current reading position so intervening program output stays anchored.
            int totalRows = (currY - startY) / spacing;
            int rows = totalRows - emittedRows;
            if (mouse || alt) rows = Math.max(-MAX_STEPS_PER_FRAME, Math.min(MAX_STEPS_PER_FRAME, rows));
            scroll(x, y, rows);
            emittedRows += rows;

            boolean atBound = (currY == minY && currY < startY) || (currY == maxY && currY > startY);
            if (emittedRows == totalRows && (atBound || touch.mScroller.isFinished())) {
                touch.cancelFling();
            } else {
                view.postOnAnimation(this);
            }
        }
    }
}
