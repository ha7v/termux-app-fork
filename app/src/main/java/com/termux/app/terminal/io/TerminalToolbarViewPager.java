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
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.animation.DecelerateInterpolator;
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

    /** Matches {@code ViewPager.MIN_DISTANCE_FOR_FLING} (25dp). */
    private static final float MIN_FLING_DISTANCE_DP = 25f;
    /** Matches {@code ViewPager.MIN_FLING_VELOCITY} (400dp/s). */
    private static final float MIN_FLING_VELOCITY_DP_PER_SEC = 400f;
    /** Distance required to trigger a session switch when released without fling velocity. */
    private static final float MIN_SESSION_DRAG_DISTANCE_DP = 56f;
    /**
     * Reduced horizontal sensitivity on page 0 so diagonal corner-swipes on extra keys are not
     * prematurely intercepted as ViewPager page switches or session-switch swipes.
     */
    private static final float MIN_HORIZONTAL_INTERCEPT_DP = 28f;
    private static final float VERTICAL_LOCKOUT_SLOP_DP = 12f;
    private static final float HORIZONTAL_AXIS_RATIO = 2.5f;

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
    private final HorizontalPagerSwipeGate mPagerSwipeGate;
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
    private boolean mPageZeroIntercepted;
    private boolean mPageZeroTouchSuppressed;
    private int mPageOnePointerId = MotionEvent.INVALID_POINTER_ID;
    private float mPageOneDownX;

    @Nullable
    private Runnable mOnSwipeRightAtStartListener;
    @Nullable
    private Runnable mOnSwipeLeftAtStartListener;

    public TerminalToolbarViewPager(@NonNull Context context) {
        this(context, null);
    }

    public TerminalToolbarViewPager(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        ViewConfiguration vc = ViewConfiguration.get(context);
        float density = context.getResources().getDisplayMetrics().density;
        float touchSlop = vc.getScaledTouchSlop();
        float minInterceptPx = Math.max(touchSlop * 3f, MIN_HORIZONTAL_INTERCEPT_DP * density);
        mMaxFlingVelocity = vc.getScaledMaximumFlingVelocity();
        mStartStretchEdge = new EdgeEffect(context);
        mEndStretchEdge = new EdgeEffect(context);

        mPageZeroController = new PageZeroSwipeController(
            touchSlop,
            minInterceptPx,
            MIN_FLING_DISTANCE_DP * density,
            MIN_FLING_VELOCITY_DP_PER_SEC * density,
            Math.max(touchSlop * 4f, MIN_SESSION_DRAG_DISTANCE_DP * density),
            ViewConfiguration.getLongPressTimeout(),
            FALLBACK_TOOLBAR_WIDTH_DP * density
        );
        mPagerSwipeGate = new HorizontalPagerSwipeGate(
            minInterceptPx,
            Math.max(touchSlop * 1.5f, VERTICAL_LOCKOUT_SLOP_DP * density),
            HORIZONTAL_AXIS_RATIO
        );
    }

    /**
     * Listener invoked when the user performs a horizontal right swipe starting on page 0 (the
     * extra keys toolbar), where {@link ViewPager} otherwise hits its left boundary with no effect.
     */
    public void setOnSwipeRightAtStartListener(@Nullable Runnable listener) {
        mOnSwipeRightAtStartListener = listener;
    }

    /**
     * Listener invoked when the user performs a short horizontal left swipe starting on page 0
     * (released before crossing the {@link #LEFT_BREAKAWAY_FRACTION} text-input detent).
     */
    public void setOnSwipeLeftAtStartListener(@Nullable Runnable listener) {
        mOnSwipeLeftAtStartListener = listener;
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

    private void activatePageZeroTracking(boolean onRestingPageZero, @NonNull MotionEvent ev) {
        mPagerSwipeGate.onDown(onRestingPageZero, ev.getPointerId(0), ev.getX(0), ev.getY(0));
        mPageZeroController.onDown(
            onRestingPageZero, ev.getPointerId(0), ev.getEventTime(), ev.getX(0), ev.getY(0));
        if (onRestingPageZero && mVelocityTracker == null) {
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
                mPagerSwipeGate.onSecondaryPointerDown();
                mPageZeroController.onSecondaryPointerDown();
                recycleVelocityTracker();
                return super.dispatchTouchEvent(ev);
            }

            case MotionEvent.ACTION_MOVE: {
                if (mPageZeroController.isEligible()) {
                    if (mVelocityTracker != null) {
                        mVelocityTracker.addMovement(ev);
                    }
                    if (!mPageZeroIntercepted) {
                        int idx = ev.findPointerIndex(mPageZeroController.getActivePointerId());
                        if (idx >= 0) {
                            mPageZeroController.onPreCaptureMove(ev.getX(idx));
                        }
                    }
                }
                return super.dispatchTouchEvent(ev);
            }

            case MotionEvent.ACTION_UP: {
                if (mVelocityTracker != null && mPageZeroController.isEligible()) {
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
                    if (!mPagerSwipeGate.isActive()) {
                        // ViewPager snapped a <= mCloseEnough settle tail to scrollX == 0.
                        activatePageZeroTracking(true, ev);
                    }
                    return false;
                }
                return superIntercepted;
            }

            case MotionEvent.ACTION_POINTER_DOWN: {
                if (mPagerSwipeGate.isActive()) {
                    return false;
                }
                break;
            }

            case MotionEvent.ACTION_MOVE: {
                if (mPagerSwipeGate.isActive()) {
                    // Gestures starting on page 0 are owned exclusively by our gate & controller
                    // and never fall through to raw ViewPager.onInterceptTouchEvent().
                    return tryCapturePageZeroMove(ev);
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

        if (mPageZeroTouchSuppressed) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                mPageZeroTouchSuppressed = false;
                requestParentDisallowIntercept(false);
            }
            return true;
        }

        if (!mPageZeroIntercepted && mPagerSwipeGate.isActive()) {
            // Direct touch on page 0 when no child button consumed ACTION_DOWN (e.g. empty matrix).
            switch (action) {
                case MotionEvent.ACTION_DOWN:
                    return true;

                case MotionEvent.ACTION_POINTER_DOWN:
                    mPageZeroTouchSuppressed = true;
                    return true;

                case MotionEvent.ACTION_MOVE: {
                    if (!tryCapturePageZeroMove(ev)) {
                        if (mPagerSwipeGate.isBlocked()) {
                            mPageZeroTouchSuppressed = true;
                        }
                        return true;
                    }
                    break;
                }

                default:
                    return true;
            }
        }

        if (mPageZeroIntercepted) {
            switch (action) {
                case MotionEvent.ACTION_MOVE: {
                    int idx = ev.findPointerIndex(mPageZeroController.getActivePointerId());
                    if (idx >= 0) {
                        PageZeroSwipeController.MoveEvent moveEvent = mPageZeroController.onCapturedMove(
                            ev.getX(idx), ev.getY(idx), getClientWidthPx());
                        if (moveEvent == PageZeroSwipeController.MoveEvent.JUST_DETACHED_LEFT) {
                            int startScroll = getScrollX();
                            cancelSpringAnimatorOnly();
                            releaseStretchEdges();
                            performDetentHapticFeedback();
                            startBreakawayCatchUpAnimator(startScroll);
                        } else if (moveEvent == PageZeroSwipeController.MoveEvent.JUST_REATTACHED) {
                            cancelCatchUpAnimator();
                            mCatchUpFraction = 1f;
                            animateScrollToZero();
                        }
                        applyPageZeroFeedback();
                    }
                    return true;
                }

                case MotionEvent.ACTION_POINTER_DOWN: {
                    mPageZeroIntercepted = false;
                    mPageZeroTouchSuppressed = true;
                    cancelCatchUpAnimator();
                    releaseStretchEdges();
                    requestParentDisallowIntercept(false);
                    animateScrollToZero();
                    return true;
                }

                case MotionEvent.ACTION_UP: {
                    mPageZeroIntercepted = false;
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
                            animateScrollToZero();
                            if (mOnSwipeRightAtStartListener != null) {
                                mOnSwipeRightAtStartListener.run();
                            }
                            break;
                        case SWITCH_PREV_SESSION:
                            animateScrollToZero();
                            if (mOnSwipeLeftAtStartListener != null) {
                                mOnSwipeLeftAtStartListener.run();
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
                    mPageZeroIntercepted = false;
                    cancelCatchUpAnimator();
                    releaseStretchEdges();
                    requestParentDisallowIntercept(false);
                    animateScrollToZero();
                    return true;
                }

                default:
                    return true;
            }
        }

        return superOnTouchEventSafe(ev);
    }

    /** Evaluate {@link #mPagerSwipeGate} and attempt to capture a horizontal page-0 drag. */
    private boolean tryCapturePageZeroMove(@NonNull MotionEvent ev) {
        int idx = ev.findPointerIndex(mPagerSwipeGate.getActivePointerId());
        if (idx < 0) {
            return false;
        }
        HorizontalPagerSwipeGate.Decision decision =
            mPagerSwipeGate.onMove(ev.getPointerId(idx), ev.getX(idx), ev.getY(idx));
        if (decision != HorizontalPagerSwipeGate.Decision.ALLOW) {
            return false;
        }
        if (mPageZeroController.isEligible()) {
            float absDx = Math.abs(ev.getX(idx) - mPageZeroController.getDownX());
            if (mPageZeroController.onCapture(ev.getEventTime(), absDx)) {
                mPageZeroIntercepted = true;
                requestParentDisallowIntercept(true);
                return true;
            }
        }
        mPagerSwipeGate.block();
        return false;
    }

    private void resetPageZeroTouchTracking() {
        mPageZeroIntercepted = false;
        mPageZeroTouchSuppressed = false;
        mPageOnePointerId = MotionEvent.INVALID_POINTER_ID;
        mPageZeroController.reset();
        mPagerSwipeGate.reset();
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

    boolean isPageZeroIntercepted() {
        return mPageZeroIntercepted;
    }

    boolean isPageZeroDetachedLeft() {
        return mPageZeroController.isDetachedLeft();
    }

    boolean isCatchUpAnimatorRunning() {
        return mCatchUpAnimator != null && mCatchUpAnimator.isRunning();
    }

    boolean isSpringAnimatorRunning() {
        return mSpringAnimator != null && mSpringAnimator.isRunning();
    }

    /**
     * Pure-Java gate that lowers horizontal {@link ViewPager} interception sensitivity on page 0
     * (the extra-keys toolbar) so 5-way directional corner swipes (NW, UP, NE, SW, SE) are not
     * hijacked by page switches or start-edge session switches, while deliberate horizontal swipes
     * continue to work smoothly.
     */
    static final class HorizontalPagerSwipeGate {

        enum Decision {
            DEFER,
            ALLOW,
            BLOCK
        }

        private static final int INVALID_POINTER = -1;

        private final float mMinHorizontalPx;
        private final float mVerticalLockoutPx;
        private final float mHorizontalAxisRatio;

        private boolean mActive;
        private boolean mAllowed;
        private boolean mBlocked;
        private int mActivePointerId = INVALID_POINTER;
        private float mDownX;
        private float mDownY;

        HorizontalPagerSwipeGate(float minHorizontalPx, float verticalLockoutPx, float horizontalAxisRatio) {
            mMinHorizontalPx = minHorizontalPx;
            mVerticalLockoutPx = verticalLockoutPx;
            mHorizontalAxisRatio = horizontalAxisRatio;
        }

        void onDown(boolean onExtraKeysPage, int pointerId, float x, float y) {
            mActive = onExtraKeysPage;
            mAllowed = !onExtraKeysPage;
            mBlocked = false;
            mActivePointerId = onExtraKeysPage ? pointerId : INVALID_POINTER;
            mDownX = x;
            mDownY = y;
        }

        void onSecondaryPointerDown() {
            if (mActive) {
                block();
            }
        }

        void block() {
            mBlocked = true;
            mAllowed = false;
        }

        Decision onMove(int pointerId, float x, float y) {
            if (!mActive) {
                return Decision.ALLOW;
            }
            if (mBlocked || pointerId != mActivePointerId) {
                return Decision.BLOCK;
            }
            if (mAllowed) {
                return Decision.ALLOW;
            }
            float absDx = Math.abs(x - mDownX);
            float absDy = Math.abs(y - mDownY);
            if (absDx >= mMinHorizontalPx && absDx > absDy * mHorizontalAxisRatio) {
                mAllowed = true;
                return Decision.ALLOW;
            }
            if (absDy >= mVerticalLockoutPx && absDx <= absDy * mHorizontalAxisRatio) {
                mBlocked = true;
                return Decision.BLOCK;
            }
            return Decision.DEFER;
        }

        void reset() {
            mActive = false;
            mAllowed = false;
            mBlocked = false;
            mActivePointerId = INVALID_POINTER;
        }

        boolean isActive() {
            return mActive;
        }

        boolean isBlocked() {
            return mBlocked;
        }

        int getActivePointerId() {
            return mActivePointerId;
        }
    }

    /**
     * Pure-Java physics and gesture state machine for horizontal drags starting on page 0:
     * <ul>
     *   <li><b>Symmetric S-curve native edge stretch</b>: pulling either left (before 55% width)
     *       or right drives Android's native {@link EdgeEffect} stretch symmetrically via
     *       {@link #computeEdgePullFraction()} using a quintic {@code smootherstep} S-curve with
     *       a soft C1 over-travel tail, keeping {@code scrollX == 0}. Its flat initial toe
     *       cancels Android 12+ {@link EdgeEffect}'s steep initial slope to protect 4-corner key
     *       swipes, ramps briskly through the session-switch band, and plateaus cleanly on deep
     *       pulls.</li>
     *   <li><b>Symmetric session switching</b>: releasing a short right swipe switches to the
     *       next session; releasing a short left swipe (before breakaway) switches to the previous
     *       session unless the gesture previously crossed breakaway or reversed direction.</li>
     *   <li><b>55% left breakaway detent</b>: pulling left past {@code 55%} of the toolbar width
     *       releases the edge stretch ({@link MoveEvent#JUST_DETACHED_LEFT}), smoothly catches up
     *       {@code scrollX} to the live finger position, and commits to opening page 1 unless
     *       dragged back right within the {@code 38%} hysteresis zone (which cancels cleanly back
     *       to page 0 without firing a session switch).</li>
     * </ul>
     */
    static final class PageZeroSwipeController {

        enum MoveEvent {
            NONE,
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
        private final float mMinFlingDistance;
        private final float mMinFlingVelocity;
        private final float mMinSessionDragDistance;
        private final long mLongPressTimeoutMs;
        private final float mFallbackWidthPx;

        private boolean mEligible;
        private boolean mCaptured;
        private int mActivePointerId = INVALID_POINTER;
        private long mDownTimeMs;
        private float mDownX;
        private float mDownY;
        private float mCaptureOriginAbsDx;

        private boolean mDraggedLeft;
        private boolean mDraggedRight;
        private boolean mDetachedLeft;
        private boolean mHasEverDetachedLeft;
        private float mCurrentDx;
        private int mLastWidthPx;

        PageZeroSwipeController(float touchSlop,
                                float minInterceptPx,
                                float minFlingDistance,
                                float minFlingVelocity,
                                float minSessionDragDistance,
                                long longPressTimeoutMs,
                                float fallbackWidthPx) {
            mTouchSlop = touchSlop;
            mMinInterceptPx = minInterceptPx;
            mMinFlingDistance = minFlingDistance;
            mMinFlingVelocity = minFlingVelocity;
            mMinSessionDragDistance = minSessionDragDistance;
            mLongPressTimeoutMs = longPressTimeoutMs;
            mFallbackWidthPx = fallbackWidthPx;
        }

        void onDown(boolean onRestingPageZero, int pointerId, long eventTimeMs, float x, float y) {
            mEligible = onRestingPageZero;
            mCaptured = false;
            mActivePointerId = onRestingPageZero ? pointerId : INVALID_POINTER;
            mDownTimeMs = eventTimeMs;
            mDownX = x;
            mDownY = y;
            mCaptureOriginAbsDx = mMinInterceptPx;
            mDraggedLeft = false;
            mDraggedRight = false;
            mDetachedLeft = false;
            mHasEverDetachedLeft = false;
            mCurrentDx = 0f;
            mLastWidthPx = 0;
        }

        void onSecondaryPointerDown() {
            reset();
        }

        void onPreCaptureMove(float x) {
            if (!mEligible) {
                return;
            }
            float dx = x - mDownX;
            if (dx < -mTouchSlop) {
                mDraggedLeft = true;
            } else if (dx > mTouchSlop) {
                mDraggedRight = true;
            }
        }

        boolean onCapture(long eventTimeMs, float initialAbsDx) {
            if (!mEligible) return false;
            if (mCaptured) return true;
            if (eventTimeMs - mDownTimeMs >= mLongPressTimeoutMs) {
                // Finger stayed on a button long enough to trigger auto-repeat or modifier lock.
                reset();
                return false;
            }
            mCaptured = true;
            mCaptureOriginAbsDx = Math.min(Math.max(0f, initialAbsDx), mMinInterceptPx);
            return true;
        }

        MoveEvent onCapturedMove(float x, float y, int toolbarWidthPx) {
            if (!mEligible || !mCaptured) {
                return MoveEvent.NONE;
            }
            mCurrentDx = x - mDownX;
            mLastWidthPx = toolbarWidthPx;
            if (mCurrentDx < -mTouchSlop) {
                mDraggedLeft = true;
            } else if (mCurrentDx > mTouchSlop) {
                mDraggedRight = true;
            }

            float width = effectiveWidth(toolbarWidthPx);
            float breakawayPx = breakawayThreshold(width);
            float reattachPx = reattachThreshold(width, breakawayPx);
            float leftPull = -mCurrentDx;

            if (!mDetachedLeft) {
                if (leftPull >= breakawayPx) {
                    mDetachedLeft = true;
                    mHasEverDetachedLeft = true;
                    return MoveEvent.JUST_DETACHED_LEFT;
                }
                return MoveEvent.NONE;
            } else {
                if (leftPull <= reattachPx) {
                    mDetachedLeft = false;
                    return MoveEvent.JUST_REATTACHED;
                }
                return MoveEvent.NONE;
            }
        }

        /**
         * Signed normalized pull distance ({@code [-1, 1]}) for native {@link EdgeEffect}:
         * positive pulls the start (left) edge when dragging right; negative pulls the end (right)
         * edge symmetrically when dragging left before breakaway; {@code 0} once detached.
         */
        float computeEdgePullFraction() {
            if (!mEligible || !mCaptured || mDetachedLeft) {
                return 0f;
            }
            float width = effectiveWidth(mLastWidthPx);
            float absDx = Math.abs(mCurrentDx);
            float eff = Math.max(0f, absDx - mCaptureOriginAbsDx);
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
            if (!mEligible || !mCaptured || !mDetachedLeft) {
                return 0;
            }
            float width = effectiveWidth(mLastWidthPx);
            float targetScrollX = clamp(-mCurrentDx, 0f, width);
            float t = clamp(catchUpFraction, 0f, 1f);
            return Math.round(startScrollX + (targetScrollX - startScrollX) * t);
        }

        ReleaseAction onUp(int pointerId, float x, float y, float velocityX, int toolbarWidthPx) {
            boolean valid = mEligible && mCaptured && pointerId == mActivePointerId;
            boolean detachedLeft = mDetachedLeft;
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
            float width = effectiveWidth(toolbarWidthPx);
            float breakawayPx = breakawayThreshold(width);

            if (detachedLeft || (-dx >= breakawayPx && Math.abs(dx) > Math.abs(dy) * 1.5f)) {
                // Committed past the 55% breakaway point; open text input unless sharply flung right.
                if (velocityX > mMinFlingVelocity) {
                    return ReleaseAction.SPRING_BACK;
                }
                return ReleaseAction.OPEN_TEXT_INPUT;
            }

            if (!draggedLeft && dx > 0f && dx > Math.abs(dy) * 1.5f) {
                if (isSessionSwipeTriggered(dx, velocityX)) {
                    return ReleaseAction.SWITCH_NEXT_SESSION;
                }
            }

            if (!hasEverDetachedLeft && !draggedRight && dx < 0f && -dx > Math.abs(dy) * 1.5f) {
                if (isSessionSwipeTriggered(-dx, -velocityX)) {
                    return ReleaseAction.SWITCH_PREV_SESSION;
                }
            }

            return ReleaseAction.SPRING_BACK;
        }

        private boolean isSessionSwipeTriggered(float absDx, float directedVelocity) {
            if (directedVelocity < -mMinFlingVelocity) {
                return false;
            }
            boolean isFling = absDx >= mMinFlingDistance && directedVelocity >= mMinFlingVelocity;
            boolean isDrag = absDx >= mMinSessionDragDistance;
            return isFling || isDrag;
        }

        void reset() {
            mEligible = false;
            mCaptured = false;
            mActivePointerId = INVALID_POINTER;
            mDraggedLeft = false;
            mDraggedRight = false;
            mDetachedLeft = false;
            mHasEverDetachedLeft = false;
            mCurrentDx = 0f;
        }

        boolean isEligible() {
            return mEligible;
        }

        boolean isCaptured() {
            return mCaptured;
        }

        boolean isDetachedLeft() {
            return mDetachedLeft;
        }

        int getActivePointerId() {
            return mActivePointerId;
        }

        float getDownX() {
            return mDownX;
        }

        private float effectiveWidth(int toolbarWidthPx) {
            return toolbarWidthPx > 0 ? toolbarWidthPx : mFallbackWidthPx;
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
                    TerminalSession session = mActivity.getCurrentSession();
                    if (session != null) {
                        if (session.isRunning()) {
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
                        } else {
                            mActivity.getTermuxTerminalSessionClient().removeFinishedSession(session);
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
                // The flags that disable the soft keyboard may be set for the terminal view, but the
                // text input view can only be typed into if the window is IME focusable.
                KeyboardUtils.clearDisableSoftKeyboardFlags(mActivity);
                final EditText editText = mTerminalToolbarViewPager.findViewById(R.id.terminal_toolbar_text_input);
                if (editText != null) editText.requestFocus();
            }
        }

    }

}
