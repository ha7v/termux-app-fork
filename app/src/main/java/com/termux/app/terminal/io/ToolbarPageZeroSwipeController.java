package com.termux.app.terminal.io;

/**
 * Unified pure-Java state machine and physics controller for page-0 horizontal drags on
 * {@link TerminalToolbarViewPager}:
 * <ul>
 *   <li><b>Single explicit lifecycle</b> ({@link State#IDLE} → {@link State#PENDING} →
 *       {@link State#BLOCKED} or {@link State#STRETCHING} ↔ {@link State#DETACHED_LEFT}):
 *       decides horizontal capture within the uniform ±18.4° ({@code |dx| > 3 * |dy|}) window
 *       while rejecting diagonal/vertical key gestures, multi-touch, and post-long-press slips.</li>
 *   <li><b>Symmetric S-curve native edge stretch &amp; detent ladder</b>: pulling left or right
 *       past intercept drives Android's native {@code EdgeEffect} symmetrically via a quintic
 *       {@code smootherstep} S-curve ({@code scrollX == 0}). Crossing the session-drag detent
 *       emits {@link MoveEvent#JUST_ARMED_SESSION_SWITCH} for light haptic confirmation with
 *       retraction hysteresis so lifting reliably matches what the thumb felt.</li>
 *   <li><b>55% left breakaway detent</b>: pulling left past {@code 55%} of toolbar width emits
 *       {@link MoveEvent#JUST_DETACHED_LEFT}, smoothly catches up {@code scrollX} to live finger
 *       displacement, and commits to opening page 1 unless retreated within the {@code 38%}
 *       hysteresis zone (which cancels cleanly without firing a session switch).</li>
 * </ul>
 */
final class ToolbarPageZeroSwipeController {

    /** Minimum horizontal drag distance required for a fast flick to switch sessions (~1 key width). */
    private static final float MIN_FLING_DISTANCE_DP = 48f;
    /** Matches {@code ViewPager.MIN_FLING_VELOCITY} (400dp/s). */
    private static final float MIN_FLING_VELOCITY_DP_PER_SEC = 400f;
    /** Distance required to arm and trigger a session switch when released without fling velocity. */
    private static final float MIN_SESSION_DRAG_DISTANCE_DP = 56f;
    /** Hysteresis ratio below {@link #MIN_SESSION_DRAG_DISTANCE_DP} where an armed drag disarms. */
    static final float SESSION_DISARM_FRACTION = 0.78f;

    /**
     * Horizontal interception geometry on page 0, shared with {@code ExtraKeysView}'s horizontal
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
    /** Main S-curve plateau pull fed into native {@code EdgeEffect}. */
    static final float STRETCH_PLATEAU_PULL = 0.44f;
    /** Soft C1 asymptotic tail added beyond the ramp span so deep pulls never feel hard-stopped. */
    static final float STRETCH_OVER_TAIL_PULL = 0.08f;
    /** Horizontal scale factor (as toolbar width fraction) for the asymptotic over-travel tail. */
    static final float STRETCH_OVER_SCALE_FRACTION = 0.35f;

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

    static ToolbarPageZeroSwipeController fromDisplayMetrics(float density, float touchSlop, long longPressTimeoutMs) {
        float minInterceptPx = Math.max(touchSlop * 2f, MIN_HORIZONTAL_INTERCEPT_DP * density);
        float verticalLockoutPx = Math.max(touchSlop * 1.5f, VERTICAL_LOCKOUT_SLOP_DP * density);
        // Guarantee strict monotonic ordering: intercept < fast-flick < slow-drag detent.
        float minFlingDistancePx = Math.max(minInterceptPx + 16f * density, MIN_FLING_DISTANCE_DP * density);
        float minSessionDragPx = Math.max(minFlingDistancePx + 8f * density, MIN_SESSION_DRAG_DISTANCE_DP * density);
        return new ToolbarPageZeroSwipeController(
            touchSlop,
            minInterceptPx,
            verticalLockoutPx,
            HORIZONTAL_AXIS_RATIO,
            minFlingDistancePx,
            MIN_FLING_VELOCITY_DP_PER_SEC * density,
            minSessionDragPx,
            longPressTimeoutMs,
            FALLBACK_TOOLBAR_WIDTH_DP * density
        );
    }

    ToolbarPageZeroSwipeController(float touchSlop,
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
     * Signed normalized pull distance ({@code [-1, 1]}) for native {@code EdgeEffect}:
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
