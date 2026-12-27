package com.termux.view;

/**
 * Arbitrates a single touch between vertical scrolling, holding and horizontal session switching.
 * Once captured, the entire stream belongs to the swipe, even if a second finger or a retreat
 * cancels the switch. All inputs are primitives so the detector needs no Android runtime.
 */
final class SingleFingerSessionSwipeDetector {

    static final float LEFT_DRAWER_EDGE_GUTTER_DP = 24f;
    private static final float MIN_HORIZONTAL_INTERCEPT_DP = 16f;
    private static final float VERTICAL_LOCKOUT_SLOP_DP = 10f;
    private static final float HORIZONTAL_AXIS_RATIO = 2.0f;
    private static final float RELEASE_AXIS_RATIO = 1.5f;
    private static final float MIN_FLING_DISTANCE_DP = 48f;
    private static final float MIN_FLING_VELOCITY_DP_PER_SEC = 400f;
    private static final float MIN_SESSION_DRAG_DISTANCE_DP = 56f;
    static final float SESSION_DISARM_FRACTION = 0.78f;
    private static final float FALLBACK_VIEW_WIDTH_DP = 360f;

    private static final float STRETCH_RAMP_WIDTH_FRACTION = 0.35f;
    static final float STRETCH_PLATEAU_PULL = 0.44f;
    static final float STRETCH_OVER_TAIL_PULL = 0.08f;
    private static final float STRETCH_OVER_SCALE_FRACTION = 0.35f;

    private static final int INVALID_POINTER = -1;

    private enum State { IDLE, PENDING, BLOCKED, STRETCHING }

    enum MoveEvent { NONE, JUST_ARMED_SESSION_SWITCH }

    enum ReleaseAction { SPRING_BACK, SWITCH_NEXT_SESSION, SWITCH_PREV_SESSION }

    private final float mTouchSlop;
    private final float mMinInterceptPx;
    private final float mVerticalLockoutPx;
    private final float mMinFlingDistancePx;
    private final float mMinFlingVelocity;
    private final float mMinSessionDragPx;
    private final long mHoldTimeoutMs;
    private final float mFallbackWidthPx;

    private State mState = State.IDLE;
    private int mActivePointerId = INVALID_POINTER;
    private long mDownTimeMs;
    private float mDownX, mDownY;
    private float mCurrentDx, mCurrentDy;
    private int mLastWidthPx;
    private boolean mDraggedLeft, mDraggedRight;
    private boolean mSessionArmed;
    private boolean mPreCaptureHorizontalCone;
    private boolean mConsumedCurrentGesture;

    static SingleFingerSessionSwipeDetector fromDisplayMetrics(float density, float touchSlop, long holdTimeoutMs) {
        return new SingleFingerSessionSwipeDetector(density, touchSlop, holdTimeoutMs);
    }

    private SingleFingerSessionSwipeDetector(float density, float touchSlop, long holdTimeoutMs) {
        mTouchSlop = touchSlop;
        mHoldTimeoutMs = holdTimeoutMs;
        mMinInterceptPx = Math.max(touchSlop * 1.5f, MIN_HORIZONTAL_INTERCEPT_DP * density);
        mVerticalLockoutPx = Math.max(touchSlop, VERTICAL_LOCKOUT_SLOP_DP * density);
        // Keep capture, fast flick and slow drag distinct even on devices with large touch slop.
        mMinFlingDistancePx = Math.max(mMinInterceptPx + 16f * density, MIN_FLING_DISTANCE_DP * density);
        mMinFlingVelocity = MIN_FLING_VELOCITY_DP_PER_SEC * density;
        mMinSessionDragPx = Math.max(mMinFlingDistancePx + 8f * density, MIN_SESSION_DRAG_DISTANCE_DP * density);
        mFallbackWidthPx = FALLBACK_VIEW_WIDTH_DP * density;
    }

    void onDown(boolean allowHorizontalSwipe, int pointerId, long eventTimeMs, float x, float y) {
        reset();
        if (!allowHorizontalSwipe || !Float.isFinite(x) || !Float.isFinite(y)) {
            mState = State.BLOCKED;
            return;
        }
        mState = State.PENDING;
        mActivePointerId = pointerId;
        mDownTimeMs = eventTimeMs;
        mDownX = x;
        mDownY = y;
    }

    MoveEvent onPendingMove(int pointerId, long eventTimeMs, float x, float y, int viewWidthPx) {
        if (mState != State.PENDING || pointerId != mActivePointerId) return MoveEvent.NONE;
        float dx = x - mDownX;
        float dy = y - mDownY;
        recordHorizontalDirection(dx);
        float absDx = Math.abs(dx);
        float absDy = Math.abs(dy);
        mPreCaptureHorizontalCone = absDx > absDy * HORIZONTAL_AXIS_RATIO;

        if (eventTimeMs - mDownTimeMs >= mHoldTimeoutMs || !Float.isFinite(dx) || !Float.isFinite(dy)) {
            endTracking(State.BLOCKED);
        } else if (absDx >= mMinInterceptPx && mPreCaptureHorizontalCone) {
            mState = State.STRETCHING;
            mConsumedCurrentGesture = true;
            mPreCaptureHorizontalCone = false;
            return updateCapturedPosition(dx, dy, viewWidthPx);
        } else if (absDy >= mVerticalLockoutPx && !mPreCaptureHorizontalCone) {
            // Once scrolling wins, even a large sideways drift cannot steal the gesture later.
            endTracking(State.BLOCKED);
        }
        return MoveEvent.NONE;
    }

    MoveEvent onCapturedMove(int pointerId, float x, float y, int viewWidthPx) {
        if (!isCaptured() || pointerId != mActivePointerId) return MoveEvent.NONE;
        float dx = x - mDownX;
        float dy = y - mDownY;
        if (!Float.isFinite(dx) || !Float.isFinite(dy)) {
            endTracking(State.BLOCKED);
            return MoveEvent.NONE;
        }
        recordHorizontalDirection(dx);
        return updateCapturedPosition(dx, dy, viewWidthPx);
    }

    private void recordHorizontalDirection(float dx) {
        if (dx < -mTouchSlop) mDraggedLeft = true;
        if (dx > mTouchSlop) mDraggedRight = true;
    }

    private boolean isEligibleDirection() {
        return Math.abs(mCurrentDx) > Math.abs(mCurrentDy) * RELEASE_AXIS_RATIO
            && (mCurrentDx < 0f ? !mDraggedRight : !mDraggedLeft);
    }

    private MoveEvent updateCapturedPosition(float dx, float dy, int viewWidthPx) {
        mCurrentDx = dx;
        mCurrentDy = dy;
        mLastWidthPx = viewWidthPx;
        boolean wasArmed = mSessionArmed;
        float threshold = wasArmed ? mMinSessionDragPx * SESSION_DISARM_FRACTION : mMinSessionDragPx;
        mSessionArmed = isEligibleDirection() && Math.abs(dx) >= threshold;
        return mSessionArmed && !wasArmed ? MoveEvent.JUST_ARMED_SESSION_SWITCH : MoveEvent.NONE;
    }

    void onSecondaryPointerDown() {
        endTracking(State.BLOCKED);
    }

    void onHoldTriggered() {
        endTracking(State.BLOCKED);
    }

    private void endTracking(State state) {
        mState = state;
        mActivePointerId = INVALID_POINTER;
        mPreCaptureHorizontalCone = false;
        mSessionArmed = false;
        mDraggedLeft = mDraggedRight = false;
        mCurrentDx = mCurrentDy = 0f;
    }

    ReleaseAction onUp(int pointerId, long eventTimeMs, float x, float y, float velocityX, int viewWidthPx) {
        if (mState == State.PENDING && pointerId == mActivePointerId) {
            // UP can be the first sample outside the tap region, even the first past capture.
            onPendingMove(pointerId, eventTimeMs, x, y, viewWidthPx);
            if (mState == State.PENDING && mPreCaptureHorizontalCone) {
                float dx = x - mDownX;
                float dy = y - mDownY;
                mConsumedCurrentGesture = dx * dx + dy * dy >= mTouchSlop * mTouchSlop;
            }
        } else if (isCaptured()) {
            // Lift can be the first sample past the detent, or the first sample back inside it.
            onCapturedMove(pointerId, x, y, viewWidthPx);
        }

        ReleaseAction action = ReleaseAction.SPRING_BACK;
        if (isCaptured() && pointerId == mActivePointerId) {
            float directedVelocity = mCurrentDx < 0f ? -velocityX : velocityX;
            boolean fling = Math.abs(mCurrentDx) >= mMinFlingDistancePx && directedVelocity >= mMinFlingVelocity;
            if (isEligibleDirection() && directedVelocity >= -mMinFlingVelocity && (mSessionArmed || fling)) {
                action = mCurrentDx < 0f ? ReleaseAction.SWITCH_NEXT_SESSION : ReleaseAction.SWITCH_PREV_SESSION;
            }
        }
        // GestureDetector processes this same UP afterwards. Preserve ownership through its
        // synchronous tap/fling callbacks even if the client did not replace the session.
        endTracking(State.IDLE);
        return action;
    }

    void reset() {
        endTracking(State.IDLE);
        mConsumedCurrentGesture = false;
    }

    boolean consumedCurrentGesture() {
        return mConsumedCurrentGesture;
    }

    /** Suppress pre-capture vertical jitter only while still inside the horizontal cone. */
    boolean shouldSuppressVerticalScroll() {
        return mConsumedCurrentGesture || (mState == State.PENDING && mPreCaptureHorizontalCone);
    }

    boolean isCaptured() {
        return mState == State.STRETCHING;
    }

    boolean isActive() {
        return mState == State.PENDING || isCaptured();
    }

    int getActivePointerId() {
        return mActivePointerId;
    }

    float averageVelocityX(long eventTimeMs, float x) {
        long elapsedMs = eventTimeMs - mDownTimeMs;
        return elapsedMs > 0 ? (x - mDownX) * 1000f / elapsedMs : 0f;
    }

    /** Rightward pulls stretch the start (left) edge; leftward pulls stretch the end (right) edge. */
    float computeEdgePullFraction() {
        if (!isCaptured()) return 0f;
        float width = mLastWidthPx > 0 ? mLastWidthPx : mFallbackWidthPx;
        float pull = applyStretchCurve(Math.abs(mCurrentDx) - mMinInterceptPx, width);
        return mCurrentDx < 0f ? -pull : pull;
    }

    /** Quintic smootherstep followed by a soft asymptotic tail with the same zero slope at the join. */
    static float applyStretchCurve(float effectivePullPx, float viewWidthPx) {
        if (!Float.isFinite(effectivePullPx) || !Float.isFinite(viewWidthPx)
            || effectivePullPx <= 0f || viewWidthPx <= 0f) return 0f;
        // Evaluate in double precision to keep the nearly flat shoulder monotone.
        double ramp = (double) viewWidthPx * STRETCH_RAMP_WIDTH_FRACTION;
        if (effectivePullPx <= ramp) {
            double t = effectivePullPx / ramp;
            return (float) (STRETCH_PLATEAU_PULL * t * t * t * (t * (6 * t - 15) + 10));
        }
        double over = (effectivePullPx - ramp) / ((double) viewWidthPx * STRETCH_OVER_SCALE_FRACTION);
        double overSq = over * over;
        return (float) (STRETCH_PLATEAU_PULL + STRETCH_OVER_TAIL_PULL * overSq / (1 + overSq));
    }
}
