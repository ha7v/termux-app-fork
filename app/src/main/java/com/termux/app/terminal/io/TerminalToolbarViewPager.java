package com.termux.app.terminal.io;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.os.Build;
import android.provider.Settings;
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.animation.DecelerateInterpolator;
import android.view.inputmethod.EditorInfo;
import android.widget.EdgeEffect;
import android.widget.EditText;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.view.ViewCompat;
import androidx.viewpager.widget.PagerAdapter;
import androidx.viewpager.widget.ViewPager;

import com.termux.R;
import com.termux.app.TermuxActivity;
import com.termux.app.terminal.TermuxTerminalViewClient;
import com.termux.shared.termux.extrakeys.ExtraKeysView;
import com.termux.shared.view.KeyboardUtils;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalSession;

public class TerminalToolbarViewPager extends ViewPager {

    /** Minimum horizontal drag distance required for a fast flick to switch sessions (~1 key width). */
    private static final float MIN_FLING_DISTANCE_DP = 48f;
    /** Matches {@code ViewPager.MIN_FLING_VELOCITY} (400dp/s). */
    private static final float MIN_FLING_VELOCITY_DP_PER_SEC = 400f;
    /** Distance required to arm and trigger a session switch when released without fling velocity. */
    private static final float MIN_SESSION_DRAG_DISTANCE_DP = 56f;
    /** Hysteresis ratio below {@link #MIN_SESSION_DRAG_DISTANCE_DP} where an armed drag disarms. */
    static final float SESSION_DISARM_FRACTION = 0.78f;
    /**
     * Horizontal interception geometry on page 0, shared with {@link ExtraKeysView}'s horizontal
     * yield corridor so every key has a uniform ±18.4° ({@code |dx| > 3 * |dy|}) horizontal band.
     */
    static final float MIN_HORIZONTAL_INTERCEPT_DP = 24f;
    static final float VERTICAL_LOCKOUT_SLOP_DP = 12f;
    static final float HORIZONTAL_AXIS_RATIO = 3.0f;

    /** Fraction of toolbar width required to pull left past native edge stretch into text-input page. */
    static final float LEFT_BREAKAWAY_FRACTION = 0.55f;
    /** Hysteresis fraction below which dragging back right re-attaches to page 0. */
    static final float LEFT_REATTACH_FRACTION = 0.38f;
    private static final float FALLBACK_TOOLBAR_WIDTH_DP = 360f;

    /** Width fraction over which the symmetric S-curve ramps from flat toe to plateau. */
    static final float STRETCH_RAMP_WIDTH_FRACTION = 0.35f;
    /** Main S-curve plateau pull fed into native {@link EdgeEffect}. */
    static final float STRETCH_PLATEAU_PULL = 0.44f;
    /** Soft C1 asymptotic tail added beyond the ramp span so deep pulls never feel hard-stopped. */
    static final float STRETCH_OVER_TAIL_PULL = 0.08f;
    /** Horizontal scale factor (as toolbar width fraction) for the asymptotic over-travel tail. */
    static final float STRETCH_OVER_SCALE_FRACTION = 0.35f;

    private static final long BREAKAWAY_CATCHUP_DURATION_MS = 140L;
    private static final long SPRING_BACK_DURATION_MS = 180L;

    private final PageZeroSwipeController mPageZeroController;
    private final EdgeEffect mStartStretchEdge;
    private final EdgeEffect mEndStretchEdge;
    private final int mMaxFlingVelocity;

    @Nullable
    private VelocityTracker mVelocityTracker;
    @Nullable
    private ValueAnimator mCatchUpAnimator;
    @Nullable
    private ValueAnimator mSpringAnimator;
    private float mCatchUpFraction = 1f;
    private int mDetachStartScrollX;
    private float mLastStartPull;
    private float mLastEndPull;
    private int mPageOnePointerId = MotionEvent.INVALID_POINTER_ID;
    private float mPageOneDownX;

    /** Listener invoked when a horizontal swipe on page 0 triggers a session switch. */
    public interface OnSessionSwipeListener {
        /**
         * @param forward {@code true} for next session (left swipe by default),
         *                {@code false} for previous session (right swipe by default).
         */
        void onSessionSwipe(boolean forward);
    }

    @Nullable
    private OnSessionSwipeListener mOnSessionSwipeListener;
    @Nullable
    private ExtraKeysView mExtraKeysView;

    public TerminalToolbarViewPager(@NonNull Context context) {
        this(context, null);
    }

    public TerminalToolbarViewPager(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        ViewConfiguration vc = ViewConfiguration.get(context);
        float density = context.getResources().getDisplayMetrics().density;
        float touchSlop = vc.getScaledTouchSlop();
        float minInterceptPx = Math.max(touchSlop * 2f, MIN_HORIZONTAL_INTERCEPT_DP * density);
        float verticalLockoutPx = Math.max(touchSlop * 1.5f, VERTICAL_LOCKOUT_SLOP_DP * density);
        // Guarantee strict monotonic ordering: intercept < fast-flick < slow-drag detent.
        float minFlingDistancePx = Math.max(minInterceptPx + 16f * density, MIN_FLING_DISTANCE_DP * density);
        float minSessionDragPx = Math.max(minFlingDistancePx + 8f * density, MIN_SESSION_DRAG_DISTANCE_DP * density);
        mMaxFlingVelocity = vc.getScaledMaximumFlingVelocity();
        mStartStretchEdge = new EdgeEffect(context);
        mEndStretchEdge = new EdgeEffect(context);

        mPageZeroController = new PageZeroSwipeController(
            touchSlop,
            minInterceptPx,
            verticalLockoutPx,
            HORIZONTAL_AXIS_RATIO,
            minFlingDistancePx,
            MIN_FLING_VELOCITY_DP_PER_SEC * density,
            minSessionDragPx,
            ViewConfiguration.getLongPressTimeout(),
            FALLBACK_TOOLBAR_WIDTH_DP * density
        );
    }

    /**
     * Listener invoked when a horizontal swipe on page 0 (extra keys toolbar) triggers a session
     * switch: short left swipe before the {@link #LEFT_BREAKAWAY_FRACTION} text-input detent maps
     * to next session ({@code forward = true}), right swipe maps to previous session
     * ({@code forward = false}), matching two-finger horizontal session swipes.
     */
    public void setOnSessionSwipeListener(@Nullable OnSessionSwipeListener listener) {
        mOnSessionSwipeListener = listener;
    }

    @Override
    public void onViewAdded(View child) {
        super.onViewAdded(child);
        if (child instanceof ExtraKeysView) {
            ExtraKeysView extraKeysView = (ExtraKeysView) child;
            mExtraKeysView = extraKeysView;
            extraKeysView.setHorizontalSwipeBottomRowOnly(true);
            extraKeysView.setHorizontalSwipeCorridorRatio(HORIZONTAL_AXIS_RATIO);
        }
    }

    @Override
    public void onViewRemoved(View child) {
        if (child instanceof ExtraKeysView) {
            ExtraKeysView extraKeysView = (ExtraKeysView) child;
            extraKeysView.setHorizontalSwipeCorridorRatio(0f);
            extraKeysView.setHorizontalSwipeBottomRowOnly(false);
            if (mExtraKeysView == extraKeysView) {
                mExtraKeysView = null;
            }
        }
        super.onViewRemoved(child);
    }

    @Override
    public void requestDisallowInterceptTouchEvent(boolean disallowIntercept) {
        if (disallowIntercept && getCurrentItem() == 1 && !isPageOneTextSelected()) {
            // Android 11+ Editor cursor-scrubbing requests disallow-intercept on horizontal drag
            // even in an empty single-line EditText, which would trap the user on page 1 outside
            // ViewPager's narrow left-edge gutter (colliding with system edge-back navigation).
            return;
        }
        super.requestDisallowInterceptTouchEvent(disallowIntercept);
    }

    @Override
    protected boolean canScroll(View v, boolean checkV, int dx, int x, int y) {
        if (getCurrentItem() == 1 && dx > 0 && !isPageOneTextSelected()) {
            // Let a right swipe anywhere on the text-input bar glide smoothly back to page 0.
            return false;
        }
        return super.canScroll(v, checkV, dx, x, y);
    }

    private boolean isPageOneTextSelected() {
        if (getCurrentItem() != 1) return false;
        EditText editText = findViewById(R.id.terminal_toolbar_text_input);
        return editText != null && editText.hasSelection();
    }

    private boolean isHorizontalSwipeAllowedAt(float x, float y) {
        if (mExtraKeysView == null) {
            return true;
        }
        float localX = x + getScrollX() - mExtraKeysView.getLeft();
        float localY = y + getScrollY() - mExtraKeysView.getTop();
        return mExtraKeysView.isHorizontalSwipeEligibleAt(localX, localY);
    }

    private void activatePageZeroTracking(boolean onRestingPageZero, @NonNull MotionEvent ev) {
        float downX = ev.getX(0);
        float downY = ev.getY(0);
        boolean allowHorizontalSwipe = onRestingPageZero && isHorizontalSwipeAllowedAt(downX, downY);
        mPageZeroController.onDown(
            onRestingPageZero, allowHorizontalSwipe, ev.getPointerId(0), ev.getEventTime(), downX, downY);
        if (allowHorizontalSwipe && mVelocityTracker == null) {
            mVelocityTracker = VelocityTracker.obtain();
            mVelocityTracker.addMovement(ev);
        }
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                cancelAnimationsAndSnapPageZero();
                resetPageZeroTouchTracking();
                mLastStartPull = 0f;
                mLastEndPull = 0f;
                mPageOnePointerId = ev.getPointerId(0);
                mPageOneDownX = ev.getX(0);
                boolean onRestingPageZero = getCurrentItem() == 0 && getScrollX() == 0;
                activatePageZeroTracking(onRestingPageZero, ev);
                return super.dispatchTouchEvent(ev);
            }

            case MotionEvent.ACTION_POINTER_DOWN: {
                // Observe secondary pointers at dispatch level so child FLAG_DISALLOW_INTERCEPT
                // cannot mask multi-touch transitions.
                boolean wasCaptured = mPageZeroController.isCaptured();
                mPageZeroController.onSecondaryPointerDown();
                recycleVelocityTracker();
                if (wasCaptured) {
                    cancelCatchUpAnimator();
                    releaseStretchEdges();
                    requestParentDisallowIntercept(false);
                    animateScrollToZero();
                    return true;
                }
                return super.dispatchTouchEvent(ev);
            }

            case MotionEvent.ACTION_MOVE: {
                if (mVelocityTracker != null && mPageZeroController.isActive()) {
                    mVelocityTracker.addMovement(ev);
                }
                return super.dispatchTouchEvent(ev);
            }

            case MotionEvent.ACTION_UP: {
                if (mVelocityTracker != null && mPageZeroController.isActive()) {
                    mVelocityTracker.addMovement(ev);
                }
                boolean handled = super.dispatchTouchEvent(ev);
                resetPageZeroTouchTracking();
                return handled;
            }

            case MotionEvent.ACTION_CANCEL: {
                boolean handled = super.dispatchTouchEvent(ev);
                resetPageZeroTouchTracking();
                return handled;
            }

            default:
                return super.dispatchTouchEvent(ev);
        }
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                boolean superIntercepted = superOnInterceptTouchEventSafe(ev);
                if (!superIntercepted && getCurrentItem() == 0 && getScrollX() == 0) {
                    if (!mPageZeroController.isTrackingPageZero()) {
                        // ViewPager snapped a <= mCloseEnough settle tail to scrollX == 0.
                        activatePageZeroTracking(true, ev);
                    }
                    return false;
                }
                return superIntercepted;
            }

            case MotionEvent.ACTION_POINTER_DOWN: {
                if (mPageZeroController.isTrackingPageZero()) {
                    return false;
                }
                break;
            }

            case MotionEvent.ACTION_MOVE: {
                if (mPageZeroController.isTrackingPageZero()) {
                    // Gestures starting on page 0 are owned exclusively by our unified controller
                    // and never fall through to raw ViewPager.onInterceptTouchEvent().
                    return mPageZeroController.isPending() && tryCapturePageZeroMove(ev);
                }

                // On resting page 1 (the last page), do not intercept leftward drags so EditText
                // cursor positioning works undisturbed while rightward drags return to page 0.
                int clientWidth = getClientWidthPx();
                if (getCurrentItem() == 1 && clientWidth > 0 && getScrollX() >= clientWidth) {
                    int idx = ev.findPointerIndex(mPageOnePointerId);
                    if (idx >= 0 && ev.getX(idx) < mPageOneDownX) {
                        return false;
                    }
                }
                break;
            }

            default:
                break;
        }

        return superOnInterceptTouchEventSafe(ev);
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        int action = ev.getActionMasked();

        if (mPageZeroController.isBlocked()) {
            return true;
        }

        if (mPageZeroController.isPending()) {
            // Direct touch on page 0 when no child button consumed ACTION_DOWN (e.g. empty matrix).
            if (action == MotionEvent.ACTION_MOVE) {
                tryCapturePageZeroMove(ev);
            }
            return true;
        }

        if (mPageZeroController.isCaptured()) {
            switch (action) {
                case MotionEvent.ACTION_MOVE: {
                    int idx = ev.findPointerIndex(mPageZeroController.getActivePointerId());
                    if (idx >= 0) {
                        PageZeroSwipeController.MoveEvent moveEvent = mPageZeroController.onCapturedMove(
                            ev.getX(idx), ev.getY(idx), getClientWidthPx());
                        handlePageZeroMoveEvent(moveEvent);
                        applyPageZeroFeedback();
                    }
                    return true;
                }

                case MotionEvent.ACTION_UP: {
                    float vx = 0f;
                    if (mVelocityTracker != null) {
                        mVelocityTracker.computeCurrentVelocity(1000, mMaxFlingVelocity);
                        vx = mVelocityTracker.getXVelocity(mPageZeroController.getActivePointerId());
                    }
                    cancelCatchUpAnimator();
                    releaseStretchEdges();
                    recycleVelocityTracker();
                    requestParentDisallowIntercept(false);

                    int actionIdx = ev.getActionIndex();
                    PageZeroSwipeController.ReleaseAction releaseAction = mPageZeroController.onUp(
                        ev.getPointerId(actionIdx),
                        ev.getX(actionIdx),
                        ev.getY(actionIdx),
                        vx,
                        getClientWidthPx()
                    );
                    switch (releaseAction) {
                        case OPEN_TEXT_INPUT:
                            setCurrentItem(1, true);
                            break;
                        case SWITCH_NEXT_SESSION:
                        case SWITCH_PREV_SESSION:
                            animateScrollToZero();
                            if (mOnSessionSwipeListener != null) {
                                mOnSessionSwipeListener.onSessionSwipe(
                                    releaseAction == PageZeroSwipeController.ReleaseAction.SWITCH_NEXT_SESSION);
                            }
                            break;
                        case SPRING_BACK:
                        default:
                            animateScrollToZero();
                            break;
                    }
                    return true;
                }

                case MotionEvent.ACTION_CANCEL: {
                    cancelCatchUpAnimator();
                    releaseStretchEdges();
                    requestParentDisallowIntercept(false);
                    animateScrollToZero();
                    mPageZeroController.reset();
                    return true;
                }

                default:
                    return true;
            }
        }

        return superOnTouchEventSafe(ev);
    }

    /** Evaluate pending horizontal capture and apply immediate stretch/detent feedback if captured. */
    private boolean tryCapturePageZeroMove(@NonNull MotionEvent ev) {
        int idx = ev.findPointerIndex(mPageZeroController.getActivePointerId());
        if (idx < 0) {
            return false;
        }
        PageZeroSwipeController.MoveEvent moveEvent = mPageZeroController.onPendingMove(
            ev.getPointerId(idx), ev.getEventTime(), ev.getX(idx), ev.getY(idx), getClientWidthPx());
        if (!mPageZeroController.isCaptured()) {
            return false;
        }
        requestParentDisallowIntercept(true);
        handlePageZeroMoveEvent(moveEvent);
        applyPageZeroFeedback();
        return true;
    }

    private void handlePageZeroMoveEvent(@NonNull PageZeroSwipeController.MoveEvent moveEvent) {
        switch (moveEvent) {
            case JUST_ARMED_SESSION_SWITCH:
                performDetentHapticFeedback();
                break;
            case JUST_DETACHED_LEFT: {
                int startScroll = getScrollX();
                cancelSpringAnimatorOnly();
                releaseStretchEdges();
                performDetentHapticFeedback();
                startBreakawayCatchUpAnimator(startScroll);
                break;
            }
            case JUST_REATTACHED:
                cancelCatchUpAnimator();
                mCatchUpFraction = 1f;
                animateScrollToZero();
                break;
            case NONE:
            default:
                break;
        }
    }

    private void resetPageZeroTouchTracking() {
        mPageOnePointerId = MotionEvent.INVALID_POINTER_ID;
        mPageZeroController.reset();
        recycleVelocityTracker();
    }

    @Override
    public void draw(Canvas canvas) {
        super.draw(canvas);
        boolean needsInvalidate = false;
        int overScrollMode = getOverScrollMode();
        if (overScrollMode == View.OVER_SCROLL_ALWAYS || overScrollMode == View.OVER_SCROLL_IF_CONTENT_SCROLLS) {
            int width = getWidth();
            int height = getHeight() - getPaddingTop() - getPaddingBottom();
            if (width > 0 && height > 0) {
                if (!mStartStretchEdge.isFinished()) {
                    int restoreCount = canvas.save();
                    canvas.rotate(270f);
                    canvas.translate(-height + getPaddingTop(), getScrollX());
                    mStartStretchEdge.setSize(height, width);
                    needsInvalidate |= mStartStretchEdge.draw(canvas);
                    canvas.restoreToCount(restoreCount);
                }
                if (!mEndStretchEdge.isFinished()) {
                    int restoreCount = canvas.save();
                    canvas.rotate(90f);
                    canvas.translate(getPaddingTop(), -(width + getScrollX()));
                    mEndStretchEdge.setSize(height, width);
                    needsInvalidate |= mEndStretchEdge.draw(canvas);
                    canvas.restoreToCount(restoreCount);
                }
            }
        } else {
            mStartStretchEdge.finish();
            mEndStretchEdge.finish();
        }
        if (needsInvalidate) {
            ViewCompat.postInvalidateOnAnimation(this);
        }
    }

    private boolean superOnInterceptTouchEventSafe(MotionEvent ev) {
        try {
            return super.onInterceptTouchEvent(ev);
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    private boolean superOnTouchEventSafe(MotionEvent ev) {
        try {
            return super.onTouchEvent(ev);
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    private int getClientWidthPx() {
        return getWidth() - getPaddingLeft() - getPaddingRight();
    }

    private void applyPageZeroFeedback() {
        if (getCurrentItem() != 0 || !mPageZeroController.isCaptured()) {
            return;
        }
        if (mPageZeroController.isDetachedLeft()) {
            scrollTo(mPageZeroController.computeDetachedScrollX(mDetachStartScrollX, mCatchUpFraction), 0);
            return;
        }
        if (mSpringAnimator != null) {
            // Do not snap EdgeEffect stretch onto a retreating non-zero scrollX while springing back.
            releaseStretchEdges();
            return;
        }
        if (getScrollX() != 0) {
            scrollTo(0, 0);
        }
        float edgePull = mPageZeroController.computeEdgePullFraction();
        if (edgePull > 0f) {
            if (!mEndStretchEdge.isFinished()) {
                mEndStretchEdge.finish();
            }
            mLastEndPull = 0f;
            updateEdgePull(mStartStretchEdge, edgePull, true);
        } else if (edgePull < 0f) {
            if (!mStartStretchEdge.isFinished()) {
                mStartStretchEdge.finish();
            }
            mLastStartPull = 0f;
            updateEdgePull(mEndStretchEdge, -edgePull, false);
        } else {
            updateEdgePull(mStartStretchEdge, 0f, true);
            updateEdgePull(mEndStretchEdge, 0f, false);
        }
    }

    private void updateEdgePull(@NonNull EdgeEffect edge, float targetDistance, boolean isStartEdge) {
        if (targetDistance <= 0f) {
            if (isStartEdge) {
                mLastStartPull = 0f;
            } else {
                mLastEndPull = 0f;
            }
            if (!edge.isFinished()) {
                edge.onRelease();
                ViewCompat.postInvalidateOnAnimation(this);
            }
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            float delta = targetDistance - edge.getDistance();
            if (Math.abs(delta) > 1e-4f) {
                edge.onPullDistance(delta, 0.5f);
            }
        } else {
            float prev = isStartEdge ? mLastStartPull : mLastEndPull;
            float delta = targetDistance - prev;
            if (delta > 0f) {
                edge.onPull(delta, 0.5f);
            }
        }
        if (isStartEdge) {
            mLastStartPull = targetDistance;
        } else {
            mLastEndPull = targetDistance;
        }
        ViewCompat.postInvalidateOnAnimation(this);
    }

    private void releaseStretchEdges() {
        mLastStartPull = 0f;
        mLastEndPull = 0f;
        boolean needsInvalidate = false;
        if (!mStartStretchEdge.isFinished()) {
            mStartStretchEdge.onRelease();
            needsInvalidate = true;
        }
        if (!mEndStretchEdge.isFinished()) {
            mEndStretchEdge.onRelease();
            needsInvalidate = true;
        }
        if (needsInvalidate) {
            ViewCompat.postInvalidateOnAnimation(this);
        }
    }

    private void startBreakawayCatchUpAnimator(int startScrollX) {
        cancelCatchUpAnimator();
        mDetachStartScrollX = startScrollX;
        mCatchUpFraction = 0f;
        ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(BREAKAWAY_CATCHUP_DURATION_MS);
        animator.setInterpolator(new DecelerateInterpolator(1.6f));
        animator.addUpdateListener(anim -> {
            mCatchUpFraction = (Float) anim.getAnimatedValue();
            applyPageZeroFeedback();
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (mCatchUpAnimator == animation) {
                    mCatchUpAnimator = null;
                }
            }
        });
        mCatchUpAnimator = animator;
        animator.start();
    }

    private void cancelCatchUpAnimator() {
        if (mCatchUpAnimator != null) {
            mCatchUpAnimator.cancel();
            mCatchUpAnimator = null;
        }
    }

    private void cancelSpringAnimatorOnly() {
        if (mSpringAnimator != null) {
            mSpringAnimator.cancel();
            mSpringAnimator = null;
        }
    }

    private void animateScrollToZero() {
        cancelCatchUpAnimator();
        cancelSpringAnimatorOnly();
        if (getCurrentItem() != 0) {
            return;
        }
        int startScrollX = getScrollX();
        if (startScrollX == 0) {
            return;
        }
        ValueAnimator animator = ValueAnimator.ofInt(startScrollX, 0);
        animator.setDuration(SPRING_BACK_DURATION_MS);
        animator.setInterpolator(new DecelerateInterpolator(1.8f));
        animator.addUpdateListener(anim -> {
            if (getCurrentItem() == 0) {
                scrollTo((Integer) anim.getAnimatedValue(), 0);
            }
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (mSpringAnimator == animation) {
                    mSpringAnimator = null;
                }
            }
        });
        mSpringAnimator = animator;
        animator.start();
    }

    private void cancelAnimationsAndSnapPageZero() {
        cancelCatchUpAnimator();
        if (mSpringAnimator != null) {
            mSpringAnimator.cancel();
            mSpringAnimator = null;
            if (getCurrentItem() == 0 && getScrollX() != 0) {
                scrollTo(0, 0);
            }
        }
    }

    private void performDetentHapticFeedback() {
        if (Settings.System.getInt(getContext().getContentResolver(),
            Settings.System.HAPTIC_FEEDBACK_ENABLED, 0) == 0) {
            return;
        }
        if (!performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)) {
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        }
    }

    private void requestParentDisallowIntercept(boolean disallow) {
        ViewParent parent = getParent();
        if (parent != null) {
            parent.requestDisallowInterceptTouchEvent(disallow);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelCatchUpAnimator();
        cancelSpringAnimatorOnly();
        mStartStretchEdge.finish();
        mEndStretchEdge.finish();
        mLastStartPull = 0f;
        mLastEndPull = 0f;
        resetPageZeroTouchTracking();
        super.onDetachedFromWindow();
    }

    private void recycleVelocityTracker() {
        if (mVelocityTracker != null) {
            mVelocityTracker.recycle();
            mVelocityTracker = null;
        }
    }

    float getLastStartPull() {
        return mLastStartPull;
    }

    float getLastEndPull() {
        return mLastEndPull;
    }

    boolean isCatchUpAnimatorRunning() {
        return mCatchUpAnimator != null && mCatchUpAnimator.isRunning();
    }

    boolean isSpringAnimatorRunning() {
        return mSpringAnimator != null && mSpringAnimator.isRunning();
    }

    /**
     * Unified pure-Java state machine and physics controller for page-0 horizontal drags:
     * <ul>
     *   <li><b>Single explicit lifecycle</b> ({@link State#IDLE} → {@link State#PENDING} →
     *       {@link State#BLOCKED} or {@link State#STRETCHING} ↔ {@link State#DETACHED_LEFT}):
     *       decides horizontal capture within the uniform ±18.4° ({@code |dx| > 3 * |dy|}) window
     *       while rejecting diagonal/vertical key gestures, multi-touch, and post-long-press slips.</li>
     *   <li><b>Symmetric S-curve native edge stretch &amp; detent ladder</b>: pulling left or right
     *       past intercept drives Android's native {@link EdgeEffect} symmetrically via a quintic
     *       {@code smootherstep} S-curve ({@code scrollX == 0}). Crossing the session-drag detent
     *       emits {@link MoveEvent#JUST_ARMED_SESSION_SWITCH} for light haptic confirmation with
     *       retraction hysteresis so lifting reliably matches what the thumb felt.</li>
     *   <li><b>55% left breakaway detent</b>: pulling left past {@code 55%} of toolbar width emits
     *       {@link MoveEvent#JUST_DETACHED_LEFT}, smoothly catches up {@code scrollX} to live finger
     *       displacement, and commits to opening page 1 unless retreated within the {@code 38%}
     *       hysteresis zone (which cancels cleanly without firing a session switch).</li>
     * </ul>
     */
    static final class PageZeroSwipeController {

        enum State {
            IDLE,
            PENDING,
            BLOCKED,
            STRETCHING,
            DETACHED_LEFT
        }

        enum MoveEvent {
            NONE,
            JUST_ARMED_SESSION_SWITCH,
            JUST_DETACHED_LEFT,
            JUST_REATTACHED
        }

        enum ReleaseAction {
            SPRING_BACK,
            SWITCH_NEXT_SESSION,
            SWITCH_PREV_SESSION,
            OPEN_TEXT_INPUT
        }

        private static final int INVALID_POINTER = -1;

        private final float mTouchSlop;
        private final float mMinInterceptPx;
        private final float mVerticalLockoutPx;
        private final float mHorizontalAxisRatio;
        private final float mMinFlingDistance;
        private final float mMinFlingVelocity;
        private final float mMinSessionDragDistance;
        private final long mLongPressTimeoutMs;
        private final float mFallbackWidthPx;

        private State mState = State.IDLE;
        private int mActivePointerId = INVALID_POINTER;
        private long mDownTimeMs;
        private float mDownX;
        private float mDownY;

        private boolean mDraggedLeft;
        private boolean mDraggedRight;
        private boolean mSessionArmed;
        private boolean mHasEverDetachedLeft;
        private float mCurrentDx;
        private float mCurrentDy;
        private int mLastWidthPx;

        PageZeroSwipeController(float touchSlop,
                                float minInterceptPx,
                                float verticalLockoutPx,
                                float horizontalAxisRatio,
                                float minFlingDistance,
                                float minFlingVelocity,
                                float minSessionDragDistance,
                                long longPressTimeoutMs,
                                float fallbackWidthPx) {
            mTouchSlop = touchSlop;
            mMinInterceptPx = minInterceptPx;
            mVerticalLockoutPx = verticalLockoutPx;
            mHorizontalAxisRatio = horizontalAxisRatio;
            mMinFlingDistance = minFlingDistance;
            mMinFlingVelocity = minFlingVelocity;
            mMinSessionDragDistance = minSessionDragDistance;
            mLongPressTimeoutMs = longPressTimeoutMs;
            mFallbackWidthPx = fallbackWidthPx;
        }

        void onDown(boolean onRestingPageZero, int pointerId, long eventTimeMs, float x, float y) {
            onDown(onRestingPageZero, true, pointerId, eventTimeMs, x, y);
        }

        void onDown(boolean onRestingPageZero, boolean allowHorizontalSwipe,
                    int pointerId, long eventTimeMs, float x, float y) {
            if (!onRestingPageZero) {
                mState = State.IDLE;
            } else {
                mState = allowHorizontalSwipe ? State.PENDING : State.BLOCKED;
            }
            mActivePointerId = (mState == State.PENDING) ? pointerId : INVALID_POINTER;
            mDownTimeMs = eventTimeMs;
            mDownX = x;
            mDownY = y;
            mDraggedLeft = false;
            mDraggedRight = false;
            mSessionArmed = false;
            mHasEverDetachedLeft = false;
            mCurrentDx = 0f;
            mCurrentDy = 0f;
            mLastWidthPx = 0;
        }

        void onSecondaryPointerDown() {
            if (mState != State.IDLE) {
                mState = State.BLOCKED;
                mSessionArmed = false;
                mCurrentDx = 0f;
                mCurrentDy = 0f;
            }
        }

        /**
         * Evaluate a move while in {@link State#PENDING}. Transitions to {@link State#STRETCHING}
         * (or {@link State#DETACHED_LEFT} on a large single-frame jump) once inside the horizontal
         * corridor past {@code mMinInterceptPx}, or to {@link State#BLOCKED} on vertical/diagonal
         * movement or post-long-press slip.
         */
        MoveEvent onPendingMove(int pointerId, long eventTimeMs, float x, float y, int toolbarWidthPx) {
            if (mState != State.PENDING || pointerId != mActivePointerId) {
                return MoveEvent.NONE;
            }
            float dx = x - mDownX;
            float dy = y - mDownY;
            recordHorizontalDirection(dx);

            float absDx = Math.abs(dx);
            float absDy = Math.abs(dy);
            if (absDx >= mMinInterceptPx && absDx > absDy * mHorizontalAxisRatio) {
                if (eventTimeMs - mDownTimeMs >= mLongPressTimeoutMs) {
                    mState = State.BLOCKED;
                    return MoveEvent.NONE;
                }
                mState = State.STRETCHING;
                return updateCapturedPosition(dx, dy, toolbarWidthPx);
            }
            if (absDy >= mVerticalLockoutPx && absDx <= absDy * mHorizontalAxisRatio) {
                mState = State.BLOCKED;
            }
            return MoveEvent.NONE;
        }

        MoveEvent onCapturedMove(float x, float y, int toolbarWidthPx) {
            if (!isCaptured()) {
                return MoveEvent.NONE;
            }
            float dx = x - mDownX;
            float dy = y - mDownY;
            recordHorizontalDirection(dx);
            return updateCapturedPosition(dx, dy, toolbarWidthPx);
        }

        private void recordHorizontalDirection(float dx) {
            if (dx < -mTouchSlop) {
                mDraggedLeft = true;
            } else if (dx > mTouchSlop) {
                mDraggedRight = true;
            }
        }

        private MoveEvent updateCapturedPosition(float dx, float dy, int toolbarWidthPx) {
            mCurrentDx = dx;
            mCurrentDy = dy;
            mLastWidthPx = toolbarWidthPx;

            float width = effectiveWidth(toolbarWidthPx);
            float breakawayPx = breakawayThreshold(width);
            float reattachPx = reattachThreshold(width, breakawayPx);
            float leftPull = -mCurrentDx;

            if (mState == State.STRETCHING) {
                if (leftPull >= breakawayPx) {
                    mState = State.DETACHED_LEFT;
                    mHasEverDetachedLeft = true;
                    mSessionArmed = false;
                    return MoveEvent.JUST_DETACHED_LEFT;
                }
                float absDx = Math.abs(mCurrentDx);
                float absDy = Math.abs(mCurrentDy);
                boolean eligibleDirection = !mHasEverDetachedLeft
                    && absDx > absDy * 1.5f
                    && ((mCurrentDx > 0f && !mDraggedLeft) || (mCurrentDx < 0f && !mDraggedRight));
                if (!mSessionArmed) {
                    if (eligibleDirection && absDx >= mMinSessionDragDistance) {
                        mSessionArmed = true;
                        return MoveEvent.JUST_ARMED_SESSION_SWITCH;
                    }
                } else if (!eligibleDirection || absDx < sessionDisarmThreshold()) {
                    mSessionArmed = false;
                }
                return MoveEvent.NONE;
            }

            if (mState == State.DETACHED_LEFT && leftPull <= reattachPx) {
                mState = State.STRETCHING;
                mSessionArmed = false;
                return MoveEvent.JUST_REATTACHED;
            }
            return MoveEvent.NONE;
        }

        /**
         * Signed normalized pull distance ({@code [-1, 1]}) for native {@link EdgeEffect}:
         * positive pulls the start (left) edge when dragging right; negative pulls the end (right)
         * edge symmetrically when dragging left before breakaway; {@code 0} once detached.
         */
        float computeEdgePullFraction() {
            if (mState != State.STRETCHING) {
                return 0f;
            }
            float width = effectiveWidth(mLastWidthPx);
            float absDx = Math.abs(mCurrentDx);
            float eff = Math.max(0f, absDx - mMinInterceptPx);
            if (eff <= 0f) {
                return 0f;
            }
            float shaped = applyStretchCurve(eff, width);
            return mCurrentDx > 0f ? shaped : -shaped;
        }

        /**
         * Shape positive post-capture drag distance {@code effectivePullPx} into a smooth S-curve
         * {@code [0, 1]} stretch magnitude: flat initial toe ({@code f'(0) = 0}), steep mid-ramp
         * across the session-switch range, and a C1-continuous soft plateau on deep pulls.
         */
        static float applyStretchCurve(float effectivePullPx, float toolbarWidthPx) {
            if (!Float.isFinite(effectivePullPx) || !Float.isFinite(toolbarWidthPx)
                || effectivePullPx <= 0f || toolbarWidthPx <= 0f) {
                return 0f;
            }
            float rampSpan = toolbarWidthPx * STRETCH_RAMP_WIDTH_FRACTION;
            float t = clamp(effectivePullPx / rampSpan, 0f, 1f);
            float sCurve = t * t * t * (t * (t * 6f - 15f) + 10f);
            float pull = STRETCH_PLATEAU_PULL * sCurve;
            if (effectivePullPx > rampSpan) {
                float over = (effectivePullPx - rampSpan) / (toolbarWidthPx * STRETCH_OVER_SCALE_FRACTION);
                float overSq = over * over;
                pull += STRETCH_OVER_TAIL_PULL * (overSq / (1f + overSq));
            }
            return clamp(pull, 0f, 1f);
        }

        /**
         * Compute {@code scrollX} once detached past the 55% breakaway threshold, smoothly
         * bridging from {@code startScrollX} (typically 0) to the live finger displacement.
         */
        int computeDetachedScrollX(int startScrollX, float catchUpFraction) {
            if (mState != State.DETACHED_LEFT) {
                return 0;
            }
            float width = effectiveWidth(mLastWidthPx);
            float targetScrollX = clamp(-mCurrentDx, 0f, width);
            float t = clamp(catchUpFraction, 0f, 1f);
            return Math.round(startScrollX + (targetScrollX - startScrollX) * t);
        }

        ReleaseAction onUp(int pointerId, float x, float y, float velocityX, int toolbarWidthPx) {
            boolean valid = isCaptured() && pointerId == mActivePointerId;
            if (valid) updateCapturedPosition(x - mDownX, y - mDownY, toolbarWidthPx);
            boolean detachedLeft = mState == State.DETACHED_LEFT;
            boolean wasSessionArmed = mSessionArmed;
            boolean hasEverDetachedLeft = mHasEverDetachedLeft;
            boolean draggedLeft = mDraggedLeft;
            boolean draggedRight = mDraggedRight;
            float downX = mDownX;
            float downY = mDownY;
            reset();

            if (!valid) {
                return ReleaseAction.SPRING_BACK;
            }

            float dx = x - downX;
            float dy = y - downY;
            if (detachedLeft) {
                // Committed past the 55% breakaway point; open text input unless sharply flung right.
                if (velocityX > mMinFlingVelocity) {
                    return ReleaseAction.SPRING_BACK;
                }
                return ReleaseAction.OPEN_TEXT_INPUT;
            }

            if (!hasEverDetachedLeft && !draggedRight && dx < 0f && -dx > Math.abs(dy) * 1.5f) {
                if (isSessionSwipeTriggered(-dx, -velocityX, wasSessionArmed)) {
                    return ReleaseAction.SWITCH_NEXT_SESSION;
                }
            }

            if (!draggedLeft && dx > 0f && dx > Math.abs(dy) * 1.5f) {
                if (isSessionSwipeTriggered(dx, velocityX, wasSessionArmed)) {
                    return ReleaseAction.SWITCH_PREV_SESSION;
                }
            }

            return ReleaseAction.SPRING_BACK;
        }

        private boolean isSessionSwipeTriggered(float absDx, float directedVelocity, boolean wasSessionArmed) {
            if (directedVelocity < -mMinFlingVelocity) {
                return false;
            }
            boolean isFling = absDx >= mMinFlingDistance && directedVelocity >= mMinFlingVelocity;
            boolean isDrag = absDx >= mMinSessionDragDistance
                || (wasSessionArmed && absDx >= sessionDisarmThreshold());
            return isFling || isDrag;
        }

        void reset() {
            mState = State.IDLE;
            mActivePointerId = INVALID_POINTER;
            mDraggedLeft = false;
            mDraggedRight = false;
            mSessionArmed = false;
            mHasEverDetachedLeft = false;
            mCurrentDx = 0f;
            mCurrentDy = 0f;
        }

        State getState() {
            return mState;
        }

        /** {@code true} for any gesture that started on resting page 0 (including blocked). */
        boolean isTrackingPageZero() {
            return mState != State.IDLE;
        }

        /** {@code true} while tracking velocity/movement on an unblocked page-0 gesture. */
        boolean isActive() {
            return mState == State.PENDING || mState == State.STRETCHING || mState == State.DETACHED_LEFT;
        }

        boolean isPending() {
            return mState == State.PENDING;
        }

        boolean isBlocked() {
            return mState == State.BLOCKED;
        }

        boolean isCaptured() {
            return mState == State.STRETCHING || mState == State.DETACHED_LEFT;
        }

        boolean isDetachedLeft() {
            return mState == State.DETACHED_LEFT;
        }

        boolean isSessionArmed() {
            return mSessionArmed;
        }

        int getActivePointerId() {
            return mActivePointerId;
        }

        private float effectiveWidth(int toolbarWidthPx) {
            return toolbarWidthPx > 0 ? toolbarWidthPx : mFallbackWidthPx;
        }

        private float sessionDisarmThreshold() {
            return mMinSessionDragDistance * SESSION_DISARM_FRACTION;
        }

        private float breakawayThreshold(float width) {
            return Math.max(mMinSessionDragDistance, LEFT_BREAKAWAY_FRACTION * width);
        }

        private float reattachThreshold(float width, float breakawayPx) {
            return Math.min(breakawayPx * 0.72f, Math.max(mMinInterceptPx, LEFT_REATTACH_FRACTION * width));
        }

        private static float clamp(float val, float min, float max) {
            return Math.max(min, Math.min(max, val));
        }
    }

    public static class PageAdapter extends PagerAdapter {

        final TermuxActivity mActivity;
        String mSavedTextInput;

        public PageAdapter(TermuxActivity activity, String savedTextInput) {
            this.mActivity = activity;
            this.mSavedTextInput = savedTextInput;
        }

        @Override
        public int getCount() {
            return 2;
        }

        @Override
        public boolean isViewFromObject(@NonNull View view, @NonNull Object object) {
            return view == object;
        }

        @NonNull
        @Override
        public Object instantiateItem(@NonNull ViewGroup collection, int position) {
            LayoutInflater inflater = LayoutInflater.from(mActivity);
            View layout;
            if (position == 0) {
                layout = inflater.inflate(R.layout.view_terminal_toolbar_extra_keys, collection, false);
                ExtraKeysView extraKeysView = (ExtraKeysView) layout;
                extraKeysView.setExtraKeysViewClient(mActivity.getTermuxTerminalExtraKeys());
                mActivity.setExtraKeysView(extraKeysView);
                mActivity.configureAndReloadExtraKeysView(extraKeysView);

                // apply extra keys fix if enabled in prefs
                if (mActivity.getProperties().isUsingFullScreen() && mActivity.getProperties().isUsingFullScreenWorkAround()) {
                    FullScreenWorkAround.apply(mActivity);
                }

            } else {
                layout = inflater.inflate(R.layout.view_terminal_toolbar_text_input, collection, false);
                final EditText editText = layout.findViewById(R.id.terminal_toolbar_text_input);
                if (mActivity.getTerminalToolbarTextColor() != 0)
                    editText.setTextColor(mActivity.getTerminalToolbarTextColor());

                if (mSavedTextInput != null) {
                    editText.setText(mSavedTextInput);
                    mSavedTextInput = null;
                }

                editText.setOnEditorActionListener((v, actionId, event) -> {
                    if (event != null) {
                        // Enter's UP and auto-repeat DOWNs follow the initial DOWN after the draft
                        // has been cleared. Reject them so holding Enter cannot execute an empty \r.
                        if (event.getAction() != KeyEvent.ACTION_DOWN || event.getRepeatCount() != 0) return true;
                    } else if (actionId != EditorInfo.IME_ACTION_SEND && actionId != EditorInfo.IME_ACTION_DONE
                        && actionId != EditorInfo.IME_ACTION_GO && actionId != EditorInfo.IME_ACTION_UNSPECIFIED
                        && actionId != EditorInfo.IME_NULL) {
                        return true;
                    }
                    TerminalSession session = mActivity.getCurrentSession();
                    if (session != null) {
                        if (session.hasChildProcess()) {
                            String textToSend = editText.getText().toString();
                            if (textToSend.length() == 0) {
                                // The empty input is the enter key.
                                session.write("\r");
                            } else {
                                // Send the text as a paste like the other paste paths do, so that
                                // programs that enabled bracketed paste mode receive it in one go.
                                TerminalEmulator emulator = session.getEmulator();
                                if (emulator != null) {
                                    emulator.paste(textToSend);
                                } else {
                                    session.write(textToSend);
                                }
                            }
                        } else if (session.hasExited()) {
                            mActivity.getTermuxTerminalSessionClient().removeFinishedSession(session);
                        } else {
                            return true; // Keep the draft while the session waits for its first layout.
                        }
                        editText.setText("");
                    }
                    return true;
                });
            }
            collection.addView(layout);
            return layout;
        }

        @Override
        public void destroyItem(@NonNull ViewGroup collection, int position, @NonNull Object view) {
            collection.removeView((View) view);
        }

    }

    public static class OnPageChangeListener extends ViewPager.SimpleOnPageChangeListener {

        final TermuxActivity mActivity;
        final ViewPager mTerminalToolbarViewPager;

        public OnPageChangeListener(TermuxActivity activity, ViewPager viewPager) {
            this.mActivity = activity;
            this.mTerminalToolbarViewPager = viewPager;
        }

        @Override
        public void onPageSelected(int position) {
            if (position == 0) {
                TermuxTerminalViewClient client = mActivity.getTermuxTerminalViewClient();
                if (client != null) {
                    client.onTerminalViewSelected();
                } else if (mActivity.getTerminalView() != null) {
                    mActivity.getTerminalView().requestFocus();
                }
            } else {
                ExtraKeysView extraKeysView = mActivity.getExtraKeysView();
                if (extraKeysView != null) extraKeysView.cancelActiveTouches();
                TermuxTerminalViewClient client = mActivity.getTermuxTerminalViewClient();
                if (client != null) client.cancelPendingShowSoftKeyboard();
                // The flags that disable the soft keyboard may be set for the terminal view, but the
                // text input view can only be typed into if the window is IME focusable.
                KeyboardUtils.clearDisableSoftKeyboardFlags(mActivity);
                final EditText editText = mTerminalToolbarViewPager.findViewById(R.id.terminal_toolbar_text_input);
                if (editText != null) editText.requestFocus();
            }
        }

    }

}
