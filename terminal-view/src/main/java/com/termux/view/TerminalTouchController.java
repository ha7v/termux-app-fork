package com.termux.view;

import android.content.Context;
import android.graphics.Canvas;
import android.os.Build;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.PointerIcon;
import android.view.VelocityTracker;
import android.view.ViewConfiguration;
import android.view.ViewParent;
import android.widget.Scroller;

import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;

import com.termux.terminal.TerminalEmulator;
import com.termux.view.textselection.TextSelectionCursorController;

/**
 * Package-private collaborator owning {@link TerminalView}'s touch, external mouse, pinch-zoom,
 * momentum fling, and selection edge auto-scroll gesture state machines.
 */
final class TerminalTouchController {

    private static final long HOLD_STAGE_1_TIMEOUT_MS = 450L;
    private static final long HOLD_STAGE_2_TIMEOUT_MS = 1200L;
    private static final long DRAG_AUTO_SCROLL_INTERVAL_MS = 60L;

    private final TerminalView mView;

    float mScaleFactor = 1.f;
    final GestureAndScaleRecognizer mGestureRecognizer;

    /** Detects two/three-finger taps, which the platform GestureDetector does not report. */
    final MultiFingerTapDetector mMultiFingerTapDetector;

    /** Detects a two-finger horizontal swipe for switching sessions (with pinch-zoom arbitration). */
    final MultiFingerSwipeDetector mMultiFingerSwipeDetector;

    final SingleFingerSessionSwipeDetector mSessionSwipeDetector;
    private final SessionSwipeFeedbackController mSessionSwipeFeedback;
    private final float mLeftDrawerEdgeGutterPx;
    private final int mMinFlingVelocity;
    private final int mMaxFlingVelocity;
    @Nullable private VelocityTracker mSessionVelocityTracker;

    /** Single-finger two-stage hold detector for selection and mouse right-click / drag. */
    final SingleFingerHoldDetector mHoldDetector;
    /** External mouse primary-button detector for drag/hold selection, Shift bypass and TUI clicks. */
    final MousePrimaryGestureDetector mMousePrimaryDetector;

    final Scroller mScroller;
    final ScrollDispatcher mScrollDispatcher;
    private boolean mScrollingWithFinger;
    /** Ignore remaining events of an in-progress touch stream after switching sessions. */
    private boolean mIgnoreCurrentTouchStream;

    /** Whether the current gesture triggered a pinch, so it must not also swipe or count as a tap. */
    boolean mGestureWasScale;
    /** Whether the current gesture was a two-finger swipe, so it must not scale or count as a tap. */
    boolean mGestureWasSwipe;

    /**
     * Mouse button ({@link TerminalEmulator#MOUSE_LEFT_BUTTON}, {@link TerminalEmulator#MOUSE_MIDDLE_BUTTON},
     * or {@link TerminalEmulator#MOUSE_RIGHT_BUTTON}) currently pressed in a mouse-aware program and
     * not released yet, or {@link TerminalView#NO_FORWARDED_MOUSE_BUTTON}.
     */
    int mForwardedMouseButton = TerminalView.NO_FORWARDED_MOUSE_BUTTON;
    /**
     * Non-primary external mouse button ({@link TerminalEmulator#MOUSE_MIDDLE_BUTTON} or
     * {@link TerminalEmulator#MOUSE_RIGHT_BUTTON}) owning the current mouse touch stream,
     * kept separate from {@link #mMousePrimaryDetector}.
     */
    private int mActiveNonPrimaryMouseButton = TerminalView.NO_FORWARDED_MOUSE_BUTTON;
    /** Last forwarded pointer position, used to release the button on cancel/detach. */
    float mForwardedX, mForwardedY;

    private int mLastHoverCol = -1, mLastHoverRow = -1;
    private int mLastDragCol = -1, mLastDragRow = -1;

    final Runnable mHoldStage1Runnable = this::onHoldStage1Timeout;
    private final Runnable mHoldStage2Runnable = this::onHoldStage2Timeout;
    private final Runnable mMouseStage1Runnable = this::onMouseStage1Timeout;
    private final Runnable mMouseStage2Runnable = this::onMouseStage2Timeout;
    private final Runnable mUpdateTouchDrag, mUpdateMouseDrag;
    /** A non-null owner means one tick is pending. Further MOVE events must not postpone it. */
    private Runnable mDragAutoScrollTarget;
    private int mDragAutoScrollDirection;
    Runnable mFlingRunnable;

    private final Runnable mDragAutoScrollRunnable = new Runnable() {
        @Override
        public void run() {
            Runnable update = mDragAutoScrollTarget;
            if (update == null || mView.mEmulator == null || mView.mEmulator.isAlternateBufferActive()) {
                mDragAutoScrollTarget = null;
                return;
            }
            int nextTopRow = mView.mEmulator.getScreen().clampTopRow(mView.mTopRow + mDragAutoScrollDirection);
            if (nextTopRow != mView.mTopRow) {
                mView.setTopRow(nextTopRow);
                update.run();
                if (!mView.awakenTerminalScrollBars()) mView.invalidate();
            }
            if (mDragAutoScrollTarget != update) return;
            if (mView.mTopRow != mView.mEmulator.getScreen().clampTopRow(mView.mTopRow + mDragAutoScrollDirection)) {
                mView.postDelayed(this, DRAG_AUTO_SCROLL_INTERVAL_MS);
            } else {
                mDragAutoScrollTarget = null;
            }
        }
    };

    TerminalTouchController(TerminalView view) {
        mView = view;
        Context context = view.getContext();
        ViewConfiguration viewConfiguration = ViewConfiguration.get(context);
        final int touchSlop = viewConfiguration.getScaledTouchSlop();
        float density = view.getResources().getDisplayMetrics().density;
        mLeftDrawerEdgeGutterPx = SingleFingerSessionSwipeDetector.LEFT_DRAWER_EDGE_GUTTER_DP * density;
        mMinFlingVelocity = viewConfiguration.getScaledMinimumFlingVelocity();
        mMaxFlingVelocity = viewConfiguration.getScaledMaximumFlingVelocity();
        mSessionSwipeDetector = SingleFingerSessionSwipeDetector.fromDisplayMetrics(density, touchSlop, HOLD_STAGE_1_TIMEOUT_MS);
        mSessionSwipeFeedback = new SessionSwipeFeedbackController(view);
        // A multi-finger tap allows modest touch slop across every finger, bounded to a short tap window.
        mMultiFingerTapDetector = new MultiFingerTapDetector(touchSlop * 4, 600);
        mMultiFingerSwipeDetector = new MultiFingerSwipeDetector(2, touchSlop * 3, touchSlop * 4,
            MultiFingerSwipeDetector.DEFAULT_SCALE_SPAN_RATIO_THRESHOLD, touchSlop);
        mHoldDetector = new SingleFingerHoldDetector(touchSlop, touchSlop * 1.25f);
        mMousePrimaryDetector = new MousePrimaryGestureDetector(touchSlop, touchSlop * 1.25f);
        mUpdateTouchDrag = () -> updateHoldDragSelection(mHoldDetector.getLastX(), mHoldDetector.getLastY());
        mUpdateMouseDrag = () -> updateHoldDragSelection(mMousePrimaryDetector.getLastX(), mMousePrimaryDetector.getLastY());
        mScrollDispatcher = new ScrollDispatcher(view, this);
        mGestureRecognizer = new GestureAndScaleRecognizer(context, new GestureAndScaleRecognizer.Listener() {

            @Override
            public void onUp() {
                mScrollingWithFinger = false;
                mScrollDispatcher.reset();
            }

            @Override
            public boolean onSingleTapUp(MotionEvent event) {
                if (mView.mEmulator == null || mSessionSwipeDetector.consumedCurrentGesture()
                    || mHoldDetector.consumedCurrentGesture() || mScrollingWithFinger
                    || mMultiFingerTapDetector.getMaxPointerCount() >= 2) {
                    return true;
                }
                if (mView.isSelectingText()) {
                    mView.stopTextSelectionMode();
                    return true;
                }
                if (mView.mClient.onModifiedSingleTap(event)) return true;
                if (mView.mEmulator.isMouseTrackingActive()) {
                    sendMouseEventCode(event, TerminalEmulator.MOUSE_LEFT_BUTTON, true);
                    sendMouseEventCode(event, TerminalEmulator.MOUSE_LEFT_BUTTON, false);
                    return true;
                }
                mView.requestFocus();
                mView.mClient.onSingleTapUp(event);
                return true;
            }

            @Override
            public boolean onScroll(MotionEvent e, float distanceX, float distanceY) {
                if (mView.mEmulator == null) return true;
                if (mSessionSwipeDetector.shouldSuppressVerticalScroll() || mHoldDetector.consumedCurrentGesture()) return true;
                if (e.getPointerCount() == 1 && mMultiFingerTapDetector.getMaxPointerCount() < 2) {
                    // Immediate vertical drags scroll in every mode.
                    mView.observeViewport(mView.mEmulator);
                    mScrollingWithFinger = true;
                    mMultiFingerTapDetector.onCancel();
                    mScrollDispatcher.drag(e.getX(), e.getY(), distanceY);
                }
                return true;
            }

            @Override
            public boolean onScale(float focusX, float focusY, float scale) {
                if (mView.mEmulator == null || mView.isSelectingText() || mMultiFingerSwipeDetector.isSwipeLocked()) return true;
                // Keep ScaleGestureDetector's previous span anchored until pinch wins arbitration so
                // gradual pinches do not lose their accumulated expansion before scale locks.
                if (!mMultiFingerSwipeDetector.isScaleLocked()) return false;
                mScaleFactor = mView.mClient.onScale(mScaleFactor * scale);
                return true;
            }

            @Override
            public boolean onFling(final MotionEvent e2, float velocityX, float velocityY) {
                if (mSessionSwipeDetector.consumedCurrentGesture()) return true;
                cancelFling();
                if (mView.mEmulator == null || mView.mRenderer == null) return true;
                // GestureDetector can qualify on X alone; only Y should start vertical inertia.
                if (Math.abs(velocityY) < mMinFlingVelocity) return true;
                // A hold gesture or multi-finger gesture must not fling the view.
                if (mHoldDetector.consumedCurrentGesture() || mMultiFingerTapDetector.getMaxPointerCount() >= 2) return true;
                mView.observeViewport(mView.mEmulator);
                final float flingX = e2.getX();
                final float flingY = e2.getY();
                mFlingRunnable = mScrollDispatcher.new Fling(flingX, flingY, velocityY);
                mView.postOnAnimation(mFlingRunnable);
                return true;
            }

            @Override
            public boolean onDown(float x, float y) {
                cancelFling();
                // Reset the accumulated pinch factor for each new gesture, otherwise small drifts
                // across gestures add up and trigger an unwanted zoom.
                mScaleFactor = 1.f;
                mGestureWasScale = false;
                mScrollingWithFinger = false;
                // Why is true not returned here?
                // https://developer.android.com/training/gestures/detector.html#detect-a-subset-of-supported-gestures
                // Although setting this to true still does not solve the following errors when long pressing in terminal view text area
                // ViewDragHelper: Ignoring pointerId=0 because ACTION_DOWN was not received for this pointer before ACTION_MOVE
                // Commenting out the call to mGestureDetector.onTouchEvent(event) in GestureAndScaleRecognizer#onTouchEvent() removes
                // the error logging, so issue is related to GestureDetector
                return false;
            }
        });
        mScroller = new Scroller(context);
    }

    boolean isScrollingOrFlinging() {
        return mScrollingWithFinger || mFlingRunnable != null;
    }

    void stopScrollingAndFling() {
        cancelFling();
        mScrollingWithFinger = false;
    }

    void cancelFling() {
        if (mFlingRunnable != null) {
            mView.removeCallbacks(mFlingRunnable);
            mFlingRunnable = null;
        }
        if (mScroller != null && !mScroller.isFinished()) {
            mScroller.abortAnimation();
        }
        mScrollDispatcher.reset();
    }

    /**
     * Reset all transient touch, multi-finger, hold, and forwarded mouse state when attaching a
     * different {@link com.termux.terminal.TerminalSession}. Must run before {@code mEmulator} is
     * cleared so any held forwarded mouse button can emit its release frame to the outgoing TUI.
     */
    void onSessionReplacing(boolean hasPreviousSession) {
        cancelActiveInteractions(hasPreviousSession, hasPreviousSession);
    }

    /**
     * Abort in-progress touch, hold timers, edge auto-scroll, and forwarded mouse presses when the
     * window loses focus (e.g. split-screen / dialog) without discarding an already finalized selection.
     */
    void onWindowFocusLost() {
        stopScrollingAndFling();
        cancelActiveInteractions(true, true);
    }

    void cancelActiveSelectionDrags() {
        if (mHoldDetector.isDraggingTextSelection()) cancelSingleFingerHold(false);
        if (mMousePrimaryDetector.isDraggingTextSelection()) cancelMousePrimaryGesture();
    }

    void onDetached() {
        cancelActiveInteractions(false, false);
        mSessionSwipeFeedback.onDetachedFromWindow();
    }

    private void cancelActiveInteractions(boolean ignoreRemainingTouchStream, boolean sendSyntheticCancel) {
        resetSessionSwipe();
        mMultiFingerTapDetector.onCancel();
        mMultiFingerSwipeDetector.onCancel();
        mGestureWasSwipe = false;
        mGestureWasScale = false;
        if (ignoreRemainingTouchStream) {
            mIgnoreCurrentTouchStream = true;
        }
        if (sendSyntheticCancel) {
            long now = SystemClock.uptimeMillis();
            MotionEvent cancelEvent = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0);
            try {
                mGestureRecognizer.onTouchEvent(cancelEvent);
            } finally {
                cancelEvent.recycle();
            }
        }
        cancelSingleFingerHold(true);
        cancelMousePrimaryGesture();
        cancelMouseNonPrimaryGesture();
        stopDragAutoScroll(mDragAutoScrollTarget);
        resetMouseMotionState();
        releaseForwardedButton();
        requestParentDisallowIntercept(false);
    }

    /** Send a single mouse event code to the terminal. */
    void sendMouseEventCode(MotionEvent e, int button, boolean pressed) {
        sendMouseEventCodeAt(button, e.getX(), e.getY(), pressed);
    }

    /** Send a single mouse event at a view-relative pixel position. */
    void sendMouseEventCodeAt(int button, float x, float y, boolean pressed) {
        dispatchMouseEventAtCell(button, mView.pixelToCol(x) + 1, mView.pixelToRow(y, false) + 1, pressed);
    }

    /** Like xterm, only report button drag motion when the pointer moves to a different cell. */
    private void dispatchMouseEventAtCell(int button, int column, int row, boolean pressed) {
        TerminalEmulator emulator = mView.mEmulator;
        int clampedCol = Math.max(1, Math.min(emulator.mColumns, column));
        int clampedRow = Math.max(1, Math.min(emulator.mRows, row));
        if (button == TerminalEmulator.MOUSE_LEFT_BUTTON_MOVED
            || button == TerminalEmulator.MOUSE_MIDDLE_BUTTON_MOVED
            || button == TerminalEmulator.MOUSE_RIGHT_BUTTON_MOVED) {
            if (clampedCol == mLastDragCol && clampedRow == mLastDragRow) {
                return;
            }
            mLastDragCol = clampedCol;
            mLastDragRow = clampedRow;
        } else if (button == TerminalEmulator.MOUSE_LEFT_BUTTON
            || button == TerminalEmulator.MOUSE_MIDDLE_BUTTON
            || button == TerminalEmulator.MOUSE_RIGHT_BUTTON) {
            mLastDragCol = pressed ? clampedCol : -1;
            mLastDragRow = pressed ? clampedRow : -1;
        }
        emulator.sendMouseEvent(button, clampedCol, clampedRow, pressed);
    }

    void resetMouseMotionState() {
        mLastHoverCol = -1;
        mLastHoverRow = -1;
        mLastDragCol = -1;
        mLastDragRow = -1;
    }

    /**
     * Resolve touch ownership before the platform recognizer sees each sample.
     *
     * <ul>
     *   <li>Single finger: swipe horizontally to switch sessions, drag vertically to scroll.
     *       A ~0.45s hold selects text (or arms mouse right-click / left-drag in TUI
     *       mouse mode, escalating to Termux selection at ~1.2s).</li>
     *   <li>Two fingers: tap pastes, horizontal swipe switches sessions, pinch zooms font size.</li>
     *   <li>Three fingers: tap opens the session drawer.</li>
     * </ul>
     */
    private void updateTouchGestures(MotionEvent event) {
        if (event.isFromSource(InputDevice.SOURCE_MOUSE)) return;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                cancelMousePrimaryGesture();
                cancelMouseNonPrimaryGesture();
                beginSessionSwipe(event);
                mMultiFingerTapDetector.onDown(event.getEventTime(), event.getPointerId(0), event.getX(), event.getY());
                mMultiFingerSwipeDetector.onDown();
                mGestureWasSwipe = false;
                stopHoldTimersAndAutoScroll();
                if (mView.isSelectingText()) {
                    mMultiFingerTapDetector.onCancel();
                    mHoldDetector.reset();
                } else {
                    mHoldDetector.onDown(event.getX(), event.getY(), mView.mEmulator.isMouseTrackingActive());
                    mView.postDelayed(mHoldStage1Runnable, HOLD_STAGE_1_TIMEOUT_MS);
                }
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                boolean wasCaptured = mSessionSwipeDetector.isCaptured();
                mSessionSwipeDetector.onSecondaryPointerDown();
                releaseSessionSwipe();
                if (wasCaptured) mMultiFingerSwipeDetector.onCancel();
                // Keep the parent (the drawer layout) from cancelling a multi-finger gesture; on some
                // ROMs its drag helper otherwise sends ACTION_CANCEL as soon as a second finger is
                // down, which would drop the two/three-finger gesture before it can be recognised.
                requestParentDisallowIntercept(true);
                if (mHoldDetector.consumedCurrentGesture()) {
                    // Single-finger hold already claimed ownership (selection or mouse hold/drag),
                    // so a subsequent second finger must not convert it into a multi-finger tap.
                    mMultiFingerTapDetector.onCancel();
                }
                cancelSingleFingerHold(true);
                int pointerCount = event.getPointerCount();
                int downIdx = event.getActionIndex();
                mMultiFingerTapDetector.onPointerDown(
                    event.getPointerId(downIdx), event.getX(downIdx), event.getY(downIdx), pointerCount);
                mMultiFingerSwipeDetector.onPointerCount(pointerCount, centroidX(event), centroidY(event), fingerSpan(event));
                if (TerminalView.TERMINAL_VIEW_KEY_LOGGING_ENABLED) {
                    mView.mClient.logInfo(TerminalView.LOG_TAG, "pointer down, count=" + pointerCount);
                }
                break;
            case MotionEvent.ACTION_MOVE:
                for (int i = 0, count = event.getPointerCount(); i < count; i++) {
                    mMultiFingerTapDetector.onPointerMove(event.getPointerId(i), event.getX(i), event.getY(i));
                }
                if (event.getPointerCount() == 1 && mMultiFingerTapDetector.getMaxPointerCount() == 1) {
                    if (!mHoldDetector.consumedCurrentGesture()) updateSessionSwipe(event);
                    if (!mSessionSwipeDetector.consumedCurrentGesture()) {
                        handleHoldAction(mHoldDetector.onMove(event.getX(), event.getY()));
                    }
                } else if (event.getPointerCount() == 2) {
                    handleTwoFingerMotion(event);
                }
                break;
            case MotionEvent.ACTION_POINTER_UP: {
                int upIdx = event.getActionIndex();
                int upPointerId = event.getPointerId(upIdx);
                // The final two-pointer sample may be the first to cross swipe or span slop.
                if (event.getPointerCount() == 2) {
                    handleTwoFingerMotion(event);
                }
                for (int i = 0; i < event.getPointerCount(); i++) {
                    mMultiFingerTapDetector.onPointerMove(event.getPointerId(i), event.getX(i), event.getY(i));
                }
                mMultiFingerTapDetector.onPointerUp(upPointerId);
                if (mForwardedMouseButton != TerminalView.NO_FORWARDED_MOUSE_BUTTON) {
                    releaseForwardedButton();
                }
                break;
            }
            case MotionEvent.ACTION_UP:
                mMultiFingerTapDetector.onPointerMove(event.getPointerId(0), event.getX(), event.getY());
                stopHoldTimersAndAutoScroll();
                if (finishSessionSwipe(event)) break;
                if (mMultiFingerTapDetector.getMaxPointerCount() == 1) {
                    handleHoldAction(mHoldDetector.onUp(event.getX(), event.getY()));
                    mMultiFingerTapDetector.onCancel();
                } else {
                    if (mForwardedMouseButton != TerminalView.NO_FORWARDED_MOUSE_BUTTON) releaseForwardedButton();
                    int tap = mMultiFingerTapDetector.onUp(event.getEventTime());
                    if (TerminalView.TERMINAL_VIEW_KEY_LOGGING_ENABLED) {
                        mView.mClient.logInfo(TerminalView.LOG_TAG,
                            "up: maxPointers=" + mMultiFingerTapDetector.getMaxPointerCount() + ", tap=" + tap);
                    }
                    if (tap != MultiFingerTapDetector.TAP_NONE && !mView.isSelectingText() && !mGestureWasScale && !mGestureWasSwipe) {
                        handleMultiFingerTap(tap);
                    }
                }
                requestParentDisallowIntercept(false);
                break;
            case MotionEvent.ACTION_CANCEL:
                if (TerminalView.TERMINAL_VIEW_KEY_LOGGING_ENABLED) {
                    mView.mClient.logInfo(TerminalView.LOG_TAG, "touch cancelled");
                }
                stopScrollingAndFling();
                resetSessionSwipe();
                mMultiFingerTapDetector.onCancel();
                mMultiFingerSwipeDetector.onCancel();
                cancelSingleFingerHold(true);
                if (mForwardedMouseButton != TerminalView.NO_FORWARDED_MOUSE_BUTTON) releaseForwardedButton();
                requestParentDisallowIntercept(false);
                break;
        }
    }

    private void beginSessionSwipe(MotionEvent event) {
        releaseSessionSwipe();
        // Leave the drawer's edge alone, even when the first move is a large horizontal jump.
        boolean allowSwipe = !mView.isSelectingText() && event.getX() >= mLeftDrawerEdgeGutterPx;
        mSessionSwipeDetector.onDown(allowSwipe, event.getPointerId(0), event.getEventTime(), event.getX(), event.getY());
        if (mSessionSwipeDetector.isActive()) {
            mSessionVelocityTracker = VelocityTracker.obtain();
            mSessionVelocityTracker.addMovement(event);
        }
    }

    private void updateSessionSwipe(MotionEvent event) {
        if (!mSessionSwipeDetector.isActive()) return;
        if (mSessionVelocityTracker != null) mSessionVelocityTracker.addMovement(event);
        int id = event.getPointerId(0);
        float x = event.getX(), y = event.getY();
        boolean wasCaptured = mSessionSwipeDetector.isCaptured();
        SingleFingerSessionSwipeDetector.MoveEvent move = wasCaptured
            ? mSessionSwipeDetector.onCapturedMove(id, x, y, mView.getWidth())
            : mSessionSwipeDetector.onPendingMove(id, event.getEventTime(), x, y, mView.getWidth());
        if (!mSessionSwipeDetector.isActive()) {
            releaseSessionSwipe();
            return;
        }
        if (!mSessionSwipeDetector.isCaptured()) return;
        if (!wasCaptured) {
            stopScrollingAndFling();
            cancelSingleFingerHold(true);
            mMultiFingerTapDetector.onCancel();
            requestParentDisallowIntercept(true);
        }
        mSessionSwipeFeedback.onMove(move, mSessionSwipeDetector.computeEdgePullFraction(), y);
    }

    /** Return ownership even on spring-back or when the callback synchronously replaces the session. */
    private boolean finishSessionSwipe(MotionEvent event) {
        boolean wasCaptured = mSessionSwipeDetector.isCaptured();
        float velocityX = 0f;
        if (mSessionSwipeDetector.isActive() && mSessionVelocityTracker != null) {
            mSessionVelocityTracker.addMovement(event);
            mSessionVelocityTracker.computeCurrentVelocity(1000, mMaxFlingVelocity);
            velocityX = mSessionVelocityTracker.getXVelocity(mSessionSwipeDetector.getActivePointerId());
            // VelocityTracker ignores UP coordinates. A DOWN-to-UP flick has no MOVE to measure.
            if (!wasCaptured && velocityX == 0f) {
                velocityX = mSessionSwipeDetector.averageVelocityX(event.getEventTime(), event.getX());
            }
        }
        releaseSessionSwipe();
        SingleFingerSessionSwipeDetector.ReleaseAction action = mSessionSwipeDetector.onUp(
            event.getPointerId(0), event.getEventTime(), event.getX(), event.getY(), velocityX, mView.getWidth());
        boolean consumed = mSessionSwipeDetector.consumedCurrentGesture();
        if (wasCaptured || consumed) requestParentDisallowIntercept(false);
        if (action != SingleFingerSessionSwipeDetector.ReleaseAction.SPRING_BACK) {
            mView.mClient.onSessionSwipe(action == SingleFingerSessionSwipeDetector.ReleaseAction.SWITCH_NEXT_SESSION);
        }
        return consumed;
    }

    private void releaseSessionSwipe() {
        mSessionSwipeFeedback.releaseStretchEdges();
        if (mSessionVelocityTracker != null) {
            mSessionVelocityTracker.recycle();
            mSessionVelocityTracker = null;
        }
    }

    private void resetSessionSwipe() {
        mSessionSwipeDetector.reset();
        releaseSessionSwipe();
    }

    void drawEdgeEffects(Canvas canvas) {
        mSessionSwipeFeedback.drawStretchEdges(canvas);
    }

    float getLastStartEdgePull() {
        return mSessionSwipeFeedback.getLastStartPull();
    }

    float getLastEndEdgePull() {
        return mSessionSwipeFeedback.getLastEndPull();
    }

    private void handleTwoFingerMotion(MotionEvent event) {
        if (mView.isSelectingText()) return;
        float span = fingerSpan(event);
        int swipe = mMultiFingerSwipeDetector.onMove(2, centroidX(event), centroidY(event), span);
        mGestureWasScale = mMultiFingerSwipeDetector.isScaleLocked();
        if (mGestureWasScale || mMultiFingerSwipeDetector.exceedsSpanSlop(span)) {
            mMultiFingerTapDetector.onCancel();
        }
        if (swipe != MultiFingerSwipeDetector.SWIPE_NONE) {
            mGestureWasSwipe = true;
            mMultiFingerTapDetector.onCancel();
            if (TerminalView.TERMINAL_VIEW_KEY_LOGGING_ENABLED) {
                mView.mClient.logInfo(TerminalView.LOG_TAG,
                    "two-finger swipe " + (swipe == MultiFingerSwipeDetector.SWIPE_RIGHT ? "right" : "left"));
            }
            mView.mClient.onSessionSwipe(swipe == MultiFingerSwipeDetector.SWIPE_LEFT);
        }
    }

    private void onHoldStage1Timeout() {
        if (mView.mEmulator == null) return;
        SingleFingerHoldDetector.Action action = mHoldDetector.onStage1Timeout();
        if (action != SingleFingerHoldDetector.Action.NONE) {
            mSessionSwipeDetector.onHoldTriggered();
            releaseSessionSwipe();
        }
        handleHoldAction(action);
    }

    private void onHoldStage2Timeout() {
        if (mView.mEmulator == null) return;
        handleHoldAction(mHoldDetector.onStage2Timeout());
    }

    private void handleHoldAction(SingleFingerHoldDetector.Action action) {
        if (mView.mEmulator == null) return;
        switch (action) {
            case NONE:
                break;
            case ABORT_TO_SCROLL:
                stopHoldTimersAndAutoScroll();
                break;
            case ARM_MOUSE_HOLD:
                cancelFling();
                mMultiFingerTapDetector.onCancel();
                performLightHoldHaptic();
                mView.postDelayed(mHoldStage2Runnable, HOLD_STAGE_2_TIMEOUT_MS - HOLD_STAGE_1_TIMEOUT_MS);
                break;
            case START_TEXT_SELECTION:
            case ESCALATE_TO_TEXT_SELECTION:
                cancelFling();
                mMultiFingerTapDetector.onCancel();
                stopHoldTimersAndAutoScroll();
                if (dispatchClientLongPress(mHoldDetector.getAnchorX(), mHoldDetector.getAnchorY())) {
                    mHoldDetector.onCancel(false);
                    break;
                }
                requestParentDisallowIntercept(true);
                mView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                beginHoldDragSelection(mHoldDetector.getAnchorX(), mHoldDetector.getAnchorY());
                break;
            case START_MOUSE_DRAG:
                mMultiFingerTapDetector.onCancel();
                stopHoldTimersAndAutoScroll();
                requestParentDisallowIntercept(true);
                if (mView.mEmulator.isMouseTrackingActive()) {
                    mForwardedMouseButton = TerminalEmulator.MOUSE_LEFT_BUTTON;
                    mForwardedX = mHoldDetector.getAnchorX();
                    mForwardedY = mHoldDetector.getAnchorY();
                    sendMouseEventCodeAt(TerminalEmulator.MOUSE_LEFT_BUTTON, mForwardedX, mForwardedY, true);
                    mForwardedX = mHoldDetector.getLastX();
                    mForwardedY = mHoldDetector.getLastY();
                    sendMouseEventCodeAt(TerminalEmulator.MOUSE_LEFT_BUTTON_MOVED, mForwardedX, mForwardedY, true);
                }
                break;
            case UPDATE_MOUSE_DRAG:
                if (mForwardedMouseButton == TerminalEmulator.MOUSE_LEFT_BUTTON && mView.mEmulator.isMouseTrackingActive()) {
                    mForwardedX = mHoldDetector.getLastX();
                    mForwardedY = mHoldDetector.getLastY();
                    sendMouseEventCodeAt(TerminalEmulator.MOUSE_LEFT_BUTTON_MOVED, mForwardedX, mForwardedY, true);
                }
                break;
            case FINISH_MOUSE_DRAG:
                mForwardedX = mHoldDetector.getLastX();
                mForwardedY = mHoldDetector.getLastY();
                releaseForwardedButton();
                break;
            case CANCEL_MOUSE_DRAG:
                releaseForwardedButton();
                break;
            case SEND_MOUSE_RIGHT_CLICK:
                stopHoldTimersAndAutoScroll();
                if (mView.mEmulator.isMouseTrackingActive()) {
                    float rx = mHoldDetector.getAnchorX();
                    float ry = mHoldDetector.getAnchorY();
                    sendMouseEventCodeAt(TerminalEmulator.MOUSE_RIGHT_BUTTON, rx, ry, true);
                    sendMouseEventCodeAt(TerminalEmulator.MOUSE_RIGHT_BUTTON, rx, ry, false);
                }
                break;
            case UPDATE_TEXT_SELECTION:
                mUpdateTouchDrag.run();
                updateDragAutoScroll(mHoldDetector.getLastY(), mUpdateTouchDrag);
                break;
            case FINISH_TEXT_SELECTION:
                stopHoldTimersAndAutoScroll();
                if (mHoldDetector.shouldUpdateSelectionOnFinish()) {
                    mUpdateTouchDrag.run();
                }
                finishDragSelection();
                break;
            case CANCEL_TEXT_SELECTION: {
                stopHoldTimersAndAutoScroll();
                TextSelectionCursorController controller = mView.peekTextSelectionCursorController();
                if (controller != null) {
                    controller.cancelDragSelection();
                }
                break;
            }
        }
    }

    private void cancelSingleFingerHold(boolean clearConsumedFlag) {
        stopHoldTimersAndAutoScroll();
        handleHoldAction(mHoldDetector.onCancel(clearConsumedFlag));
    }

    /** A disappearing handle must not stop the other handle's drag. */
    void stopDragAutoScroll(Runnable owner) {
        if (mDragAutoScrollTarget != owner) return;
        mDragAutoScrollTarget = null;
        mView.removeCallbacks(mDragAutoScrollRunnable);
    }

    private void stopHoldTimersAndAutoScroll() {
        mView.removeCallbacks(mHoldStage1Runnable);
        mView.removeCallbacks(mHoldStage2Runnable);
        stopDragAutoScroll(mUpdateTouchDrag);
    }

    private void onMouseStage1Timeout() {
        if (mView.mEmulator == null) return;
        handleMousePrimaryAction(mMousePrimaryDetector.onStage1Timeout(), null);
    }

    private void onMouseStage2Timeout() {
        if (mView.mEmulator == null) return;
        handleMousePrimaryAction(mMousePrimaryDetector.onStage2Timeout(), null);
    }

    private void stopMouseHoldTimersAndAutoScroll() {
        mView.removeCallbacks(mMouseStage1Runnable);
        mView.removeCallbacks(mMouseStage2Runnable);
        stopDragAutoScroll(mUpdateMouseDrag);
    }

    private void cancelMousePrimaryGesture() {
        stopMouseHoldTimersAndAutoScroll();
        handleMousePrimaryAction(mMousePrimaryDetector.onCancel(), null);
    }

    private void beginMouseCharDragSelection(float x, float y) {
        if (mView.mEmulator == null || mView.mRenderer == null) return;
        mView.getTextSelectionCursorController().beginCharDragSelection(mView.pixelToCol(x), mView.pixelToRow(y));
    }

    private void handleMousePrimaryAction(MousePrimaryGestureDetector.Action action, @Nullable MotionEvent event) {
        if (mView.mEmulator == null) return;
        switch (action) {
            case NONE:
                break;
            case STOP_TIMERS:
                stopMouseHoldTimersAndAutoScroll();
                break;
            case SCHEDULE_HOLD_STAGE_1:
                stopMouseHoldTimersAndAutoScroll();
                mView.postDelayed(mMouseStage1Runnable, HOLD_STAGE_1_TIMEOUT_MS);
                break;
            case SCHEDULE_HOLD_STAGE_2:
                stopMouseHoldTimersAndAutoScroll();
                mView.postDelayed(mMouseStage2Runnable, HOLD_STAGE_2_TIMEOUT_MS);
                break;
            case PRESS_TUI_AND_SCHEDULE_ESCALATION:
                stopMouseHoldTimersAndAutoScroll();
                if (mView.mEmulator.isMouseTrackingActive()) {
                    mForwardedX = mMousePrimaryDetector.getAnchorX();
                    mForwardedY = mMousePrimaryDetector.getAnchorY();
                    sendMouseEventCodeAt(TerminalEmulator.MOUSE_LEFT_BUTTON, mForwardedX, mForwardedY, true);
                    mForwardedMouseButton = TerminalEmulator.MOUSE_LEFT_BUTTON;
                }
                mView.postDelayed(mMouseStage2Runnable, HOLD_STAGE_2_TIMEOUT_MS);
                break;
            case MOVE_TUI_AND_CANCEL_ESCALATION:
                mView.removeCallbacks(mMouseStage2Runnable);
                // fall through
            case MOVE_TUI:
                if (mForwardedMouseButton == TerminalEmulator.MOUSE_LEFT_BUTTON && mView.mEmulator.isMouseTrackingActive()) {
                    mForwardedX = mMousePrimaryDetector.getLastX();
                    mForwardedY = mMousePrimaryDetector.getLastY();
                    sendMouseEventCodeAt(TerminalEmulator.MOUSE_LEFT_BUTTON_MOVED, mForwardedX, mForwardedY, true);
                }
                break;
            case RELEASE_TUI:
                stopMouseHoldTimersAndAutoScroll();
                if (event != null) {
                    mForwardedX = event.getX();
                    mForwardedY = event.getY();
                }
                releaseForwardedButton();
                break;
            case START_CHAR_DRAG_SELECTION:
                stopMouseHoldTimersAndAutoScroll();
                if (mView.isSelectingText()) mView.stopTextSelectionMode();
                if (mMousePrimaryDetector.usedShiftBypass()) mView.mClient.readShiftKey();
                requestParentDisallowIntercept(true);
                beginMouseCharDragSelection(mMousePrimaryDetector.getAnchorX(), mMousePrimaryDetector.getAnchorY());
                mUpdateMouseDrag.run();
                updateDragAutoScroll(mMousePrimaryDetector.getLastY(), mUpdateMouseDrag);
                break;
            case FINISH_CHAR_DRAG_SELECTION:
                stopMouseHoldTimersAndAutoScroll();
                if (mView.isSelectingText()) mView.stopTextSelectionMode();
                if (mMousePrimaryDetector.usedShiftBypass()) mView.mClient.readShiftKey();
                beginMouseCharDragSelection(mMousePrimaryDetector.getAnchorX(), mMousePrimaryDetector.getAnchorY());
                mUpdateMouseDrag.run();
                requestParentDisallowIntercept(false);
                finishDragSelection();
                break;
            case ESCALATE_TUI_TO_WORD_SELECTION:
                releaseForwardedButton();
                // fall through
            case START_WORD_SELECTION:
                cancelFling();
                stopMouseHoldTimersAndAutoScroll();
                if (dispatchClientLongPress(mMousePrimaryDetector.getAnchorX(), mMousePrimaryDetector.getAnchorY())) {
                    mMousePrimaryDetector.onCancel();
                    break;
                }
                if (mView.isSelectingText()) mView.stopTextSelectionMode();
                if (mMousePrimaryDetector.usedShiftBypass()) mView.mClient.readShiftKey();
                requestParentDisallowIntercept(true);
                mView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                beginHoldDragSelection(mMousePrimaryDetector.getAnchorX(), mMousePrimaryDetector.getAnchorY());
                break;
            case UPDATE_TEXT_SELECTION:
                mUpdateMouseDrag.run();
                updateDragAutoScroll(mMousePrimaryDetector.getLastY(), mUpdateMouseDrag);
                break;
            case FINISH_TEXT_SELECTION:
                stopMouseHoldTimersAndAutoScroll();
                if (mMousePrimaryDetector.shouldUpdateSelectionOnFinish()) {
                    mUpdateMouseDrag.run();
                }
                requestParentDisallowIntercept(false);
                finishDragSelection();
                break;
            case CANCEL_TEXT_SELECTION: {
                stopMouseHoldTimersAndAutoScroll();
                requestParentDisallowIntercept(false);
                TextSelectionCursorController controller = mView.peekTextSelectionCursorController();
                if (controller != null) {
                    controller.cancelDragSelection();
                }
                break;
            }
            case DISMISS_SELECTION:
                stopMouseHoldTimersAndAutoScroll();
                mView.stopTextSelectionMode();
                break;
            case PERFORM_MODIFIED_TAP:
                stopMouseHoldTimersAndAutoScroll();
                if (event != null) mView.mClient.onModifiedSingleTap(event);
                break;
            case PERFORM_SINGLE_TAP:
                stopMouseHoldTimersAndAutoScroll();
                if (event != null) mView.mClient.onSingleTapUp(event);
                break;
        }
    }

    private void performLightHoldHaptic() {
        int constant = Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP
            ? HapticFeedbackConstants.CLOCK_TICK
            : HapticFeedbackConstants.KEYBOARD_TAP;
        mView.performHapticFeedback(constant);
    }

    private boolean dispatchClientLongPress(float x, float y) {
        long now = SystemClock.uptimeMillis();
        MotionEvent synthetic = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, x, y, 0);
        try {
            return mView.mClient.onLongPress(synthetic);
        } finally {
            synthetic.recycle();
        }
    }

    private void beginHoldDragSelection(float x, float y) {
        if (mView.mEmulator == null || mView.mRenderer == null) return;
        mView.getTextSelectionCursorController().beginDragSelection(mView.pixelToCol(x), mView.pixelToRow(y));
    }

    private void finishDragSelection() {
        TextSelectionCursorController controller = mView.peekTextSelectionCursorController();
        if (controller != null) {
            mView.requestFocus();
            controller.finishDragSelection();
            mView.mClient.copyModeChanged(mView.isSelectingText());
        }
    }

    private void updateHoldDragSelection(float x, float y) {
        TextSelectionCursorController controller = mView.peekTextSelectionCursorController();
        if (mView.mEmulator == null || mView.mRenderer == null || controller == null) return;
        controller.updateAnchoredDragSelection(mView.pixelToCol(x), mView.pixelToRow(y));
    }

    private int computeDragAutoScrollDirection(float y) {
        if (mView.mRenderer == null) return 0;
        float edgeZone = mView.mRenderer.mFontLineSpacing * 1.5f;
        if (y < edgeZone) return -1;
        if (y > mView.getHeight() - edgeZone) return 1;
        return 0;
    }

    /** Shared timed edge scroll for touch, mouse and handles. Reproject the pointer after each row. */
    void updateDragAutoScroll(float y, Runnable updateSelection) {
        int dir = computeDragAutoScrollDirection(y);
        if (dir == 0 || mView.mEmulator == null || mView.mEmulator.isAlternateBufferActive()) {
            stopDragAutoScroll(updateSelection);
            return;
        }
        if (mDragAutoScrollTarget == null) {
            mView.postDelayed(mDragAutoScrollRunnable, DRAG_AUTO_SCROLL_INTERVAL_MS);
        }
        mDragAutoScrollDirection = dir;
        mDragAutoScrollTarget = updateSelection;
    }

    private void requestParentDisallowIntercept(boolean disallow) {
        ViewParent parent = mView.getParent();
        if (parent != null) parent.requestDisallowInterceptTouchEvent(disallow);
    }

    private static float centroidX(MotionEvent event) {
        float sum = 0f;
        for (int i = 0; i < event.getPointerCount(); i++) sum += event.getX(i);
        return sum / event.getPointerCount();
    }

    private static float centroidY(MotionEvent event) {
        float sum = 0f;
        for (int i = 0; i < event.getPointerCount(); i++) sum += event.getY(i);
        return sum / event.getPointerCount();
    }

    private static float fingerSpan(MotionEvent event) {
        if (event.getPointerCount() < 2) return 0f;
        float dx = event.getX(1) - event.getX(0);
        float dy = event.getY(1) - event.getY(0);
        return (float) Math.hypot(dx, dy);
    }

    /**
     * Release any forwarded mouse button press ({@code left}, {@code middle}, or {@code right}).
     * If the program stopped accepting mouse events, sending a release would be typed into the
     * shell as garbage, so it is skipped.
     */
    private void releaseForwardedButton() {
        int button = mForwardedMouseButton;
        if (button == TerminalView.NO_FORWARDED_MOUSE_BUTTON) return;
        mForwardedMouseButton = TerminalView.NO_FORWARDED_MOUSE_BUTTON;
        if (mView.mEmulator != null && mView.mEmulator.isMouseTrackingActive()) {
            sendMouseEventCodeAt(button, mForwardedX, mForwardedY, false);
        }
    }

    private void cancelMouseNonPrimaryGesture() {
        if (mActiveNonPrimaryMouseButton != TerminalView.NO_FORWARDED_MOUSE_BUTTON) {
            mActiveNonPrimaryMouseButton = TerminalView.NO_FORWARDED_MOUSE_BUTTON;
            releaseForwardedButton();
        }
    }

    private void beginMouseNonPrimaryForwarding(int button, float x, float y) {
        mActiveNonPrimaryMouseButton = button;
        mForwardedMouseButton = button;
        mForwardedX = x;
        mForwardedY = y;
        sendMouseEventCodeAt(button, x, y, true);
    }

    private void handleMultiFingerTap(int fingers) {
        if (fingers == MultiFingerTapDetector.TAP_TWO_FINGERS) {
            if (mView.mTermSession != null) mView.mTermSession.onPasteTextFromClipboard();
        } else if (fingers == MultiFingerTapDetector.TAP_THREE_FINGERS) {
            mView.mClient.onThreeFingerTap();
        }
    }

    /** Perform a scroll, either from dragging the screen or by scrolling a mouse wheel. */
    void doScroll(MotionEvent event, int rowsDown) {
        mScrollDispatcher.scroll(event.getX(), event.getY(), rowsDown);
    }

    @RequiresApi(api = Build.VERSION_CODES.N)
    @Nullable
    PointerIcon resolvePointerIcon(MotionEvent event) {
        if (mView.mEmulator != null && mView.mClient != null
            && event.isFromSource(InputDevice.SOURCE_MOUSE)
            && mView.mClient.isClickableUrlAt(event)) {
            return PointerIcon.getSystemIcon(mView.getContext(), PointerIcon.TYPE_HAND);
        }
        return null;
    }

    boolean onGenericMotionEvent(MotionEvent event) {
        if (mView.mEmulator != null && event.getActionMasked() == MotionEvent.ACTION_SCROLL
            && (event.isFromSource(InputDevice.SOURCE_CLASS_POINTER) || event.isFromSource(InputDevice.SOURCE_TOUCHPAD))) {
            float vScroll = event.getAxisValue(MotionEvent.AXIS_VSCROLL);
            if (vScroll == 0f || !Float.isFinite(vScroll)) return false;
            if (mFlingRunnable != null) cancelFling();
            mView.observeViewport(mView.mEmulator);
            mScrollDispatcher.wheel(event.getX(), event.getY(), vScroll, event.getEventTime());
            return true;
        }
        if (mView.mEmulator != null && event.isFromSource(InputDevice.SOURCE_MOUSE)) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_HOVER_MOVE && mView.mEmulator.isMouseTrackingAnyEvent()) {
                // DECSET 1003: report hover motion, once per cell change.
                int col = Math.max(1, Math.min(mView.mEmulator.mColumns, mView.pixelToCol(event.getX()) + 1));
                int row = Math.max(1, Math.min(mView.mEmulator.mRows, mView.pixelToRow(event.getY(), false) + 1));
                if (col != mLastHoverCol || row != mLastHoverRow) {
                    mLastHoverCol = col;
                    mLastHoverRow = row;
                    mView.mEmulator.sendMouseEvent(TerminalEmulator.MOUSE_MOTION_NO_BUTTON, col, row, true);
                }
                return true;
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && action == MotionEvent.ACTION_BUTTON_RELEASE) {
                return handleMouseButtonReleaseEvent(event);
            }
        }
        return false;
    }

    @RequiresApi(api = Build.VERSION_CODES.M)
    private boolean handleMouseButtonReleaseEvent(MotionEvent event) {
        int actionButton = event.getActionButton();
        if (actionButton == MotionEvent.BUTTON_PRIMARY) {
            if (mActiveNonPrimaryMouseButton == TerminalView.NO_FORWARDED_MOUSE_BUTTON && mMousePrimaryDetector.isActive()) {
                handleMousePrimaryAction(mMousePrimaryDetector.onUp(event.getX(), event.getY()), event);
                return true;
            }
            return false;
        }
        if (mActiveNonPrimaryMouseButton == TerminalView.NO_FORWARDED_MOUSE_BUTTON) return false;
        boolean matches =
            (actionButton == MotionEvent.BUTTON_SECONDARY && mActiveNonPrimaryMouseButton == TerminalEmulator.MOUSE_RIGHT_BUTTON) ||
            (actionButton == MotionEvent.BUTTON_TERTIARY && mActiveNonPrimaryMouseButton == TerminalEmulator.MOUSE_MIDDLE_BUTTON);
        if (!matches) return false;
        mForwardedX = event.getX();
        mForwardedY = event.getY();
        releaseForwardedButton();
        return true;
    }

    boolean onTouchEvent(MotionEvent event) {
        if (mView.mEmulator == null) return true;

        if (event.isFromSource(InputDevice.SOURCE_MOUSE)) {
            return handleMouseTouchEvent(event);
        }

        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            mIgnoreCurrentTouchStream = false;
        } else if (mIgnoreCurrentTouchStream) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                mIgnoreCurrentTouchStream = false;
                requestParentDisallowIntercept(false);
            }
            return true;
        }

        updateTouchGestures(event);
        // A session swipe can synchronously attach a different session and send synthetic CANCEL.
        if (mIgnoreCurrentTouchStream) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                mIgnoreCurrentTouchStream = false;
                requestParentDisallowIntercept(false);
            }
            return true;
        }

        if (mView.isSelectingText()) {
            mView.updateFloatingToolbarVisibility(event);
        }

        mGestureRecognizer.onTouchEvent(event);
        return true;
    }

    private boolean handleMouseTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                cancelFling();
                cancelSingleFingerHold(true);
                mView.requestFocus();
                if (event.isButtonPressed(MotionEvent.BUTTON_SECONDARY)) {
                    cancelMousePrimaryGesture();
                    cancelMouseNonPrimaryGesture();
                    boolean shiftBypass = mView.mClient != null && mView.mClient.isShiftModifierActive(event);
                    if (!mView.mEmulator.isMouseTrackingActive() || shiftBypass || mView.isSelectingText()) {
                        if (shiftBypass) mView.mClient.readShiftKey();
                        if (mView.isSelectingText()) {
                            TextSelectionCursorController controller = mView.peekTextSelectionCursorController();
                            if (controller != null) {
                                controller.storeSelectedText();
                            }
                            mView.stopTextSelectionMode();
                        }
                        mView.showContextMenu();
                    } else {
                        beginMouseNonPrimaryForwarding(TerminalEmulator.MOUSE_RIGHT_BUTTON, event.getX(), event.getY());
                    }
                } else if (event.isButtonPressed(MotionEvent.BUTTON_TERTIARY)) {
                    cancelMousePrimaryGesture();
                    cancelMouseNonPrimaryGesture();
                    boolean shiftBypass = mView.mClient != null && mView.mClient.isShiftModifierActive(event);
                    if (!mView.mEmulator.isMouseTrackingActive() || shiftBypass || mView.isSelectingText()) {
                        if (shiftBypass) mView.mClient.readShiftKey();
                        if (mView.isSelectingText()) {
                            mView.stopTextSelectionMode();
                        }
                        mView.pasteFromClipboard();
                    } else {
                        beginMouseNonPrimaryForwarding(TerminalEmulator.MOUSE_MIDDLE_BUTTON, event.getX(), event.getY());
                    }
                } else if (event.isButtonPressed(MotionEvent.BUTTON_PRIMARY)) {
                    cancelMousePrimaryGesture();
                    cancelMouseNonPrimaryGesture();
                    boolean modifiedIntercept = mView.mClient.shouldInterceptModifiedTap(event);
                    boolean shiftBypass = !modifiedIntercept && mView.mClient.isShiftModifierActive(event);
                    handleMousePrimaryAction(mMousePrimaryDetector.onDown(
                        event.getX(), event.getY(),
                        mView.mEmulator.isMouseTrackingActive(),
                        modifiedIntercept, shiftBypass, mView.isSelectingText()), event);
                }
                break;
            case MotionEvent.ACTION_MOVE:
                if (mActiveNonPrimaryMouseButton != TerminalView.NO_FORWARDED_MOUSE_BUTTON) {
                    int expectedMask = (mActiveNonPrimaryMouseButton == TerminalEmulator.MOUSE_RIGHT_BUTTON)
                        ? MotionEvent.BUTTON_SECONDARY : MotionEvent.BUTTON_TERTIARY;
                    int buttonState = event.getButtonState();
                    if (buttonState != 0 && (buttonState & expectedMask) == 0) {
                        // Released mid-stream while another button remained held.
                        mForwardedX = event.getX();
                        mForwardedY = event.getY();
                        releaseForwardedButton();
                    } else if (mForwardedMouseButton == mActiveNonPrimaryMouseButton && mView.mEmulator.isMouseTrackingActive()) {
                        mForwardedX = event.getX();
                        mForwardedY = event.getY();
                        int movedButton = (mActiveNonPrimaryMouseButton == TerminalEmulator.MOUSE_RIGHT_BUTTON)
                            ? TerminalEmulator.MOUSE_RIGHT_BUTTON_MOVED
                            : TerminalEmulator.MOUSE_MIDDLE_BUTTON_MOVED;
                        sendMouseEventCodeAt(movedButton, mForwardedX, mForwardedY, true);
                    }
                } else if (mMousePrimaryDetector.isActive()) {
                    int buttonState = event.getButtonState();
                    if (buttonState != 0 && (buttonState & MotionEvent.BUTTON_PRIMARY) == 0) {
                        // Primary button released while another mouse button remained held.
                        handleMousePrimaryAction(mMousePrimaryDetector.onUp(event.getX(), event.getY()), event);
                    } else {
                        handleMousePrimaryAction(mMousePrimaryDetector.onMove(event.getX(), event.getY()), event);
                    }
                }
                break;
            case MotionEvent.ACTION_UP:
                if (mActiveNonPrimaryMouseButton != TerminalView.NO_FORWARDED_MOUSE_BUTTON) {
                    mForwardedX = event.getX();
                    mForwardedY = event.getY();
                    mActiveNonPrimaryMouseButton = TerminalView.NO_FORWARDED_MOUSE_BUTTON;
                    releaseForwardedButton();
                } else {
                    handleMousePrimaryAction(mMousePrimaryDetector.onUp(event.getX(), event.getY()), event);
                }
                break;
            case MotionEvent.ACTION_CANCEL:
                cancelMousePrimaryGesture();
                cancelMouseNonPrimaryGesture();
                break;
        }
        return true;
    }
}
