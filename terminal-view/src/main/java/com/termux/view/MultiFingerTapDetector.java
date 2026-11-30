package com.termux.view;

/**
 * Detects two- and three-finger taps, which the platform {@code GestureDetector} does not report
 * because it cancels taps as soon as a second pointer goes down.
 *
 * <p>A tap is a gesture whose maximum pointer count is exactly 2 or 3, where every participating
 * pointer stays within the touch slop from its own down position, no new pointer goes down after
 * another pointer has lifted, and the gesture ends before the tap timeout. This keeps it disjoint
 * from single-finger taps/holds/scrolls, two-finger drags, swipes and pinch-to-zoom.
 *
 * <p>The input is primitive (pointer ID, count, position, time) rather than {@code MotionEvent},
 * so the whole state machine can be unit tested on the JVM without allocations.
 */
public final class MultiFingerTapDetector {

    public static final int TAP_NONE = 0;
    public static final int TAP_TWO_FINGERS = 2;
    public static final int TAP_THREE_FINGERS = 3;

    private static final int MAX_TRACKED_POINTERS = TAP_THREE_FINGERS;

    private final float mTouchSlop;
    private final long mLongPressTimeout;

    private boolean mTracking;
    private long mDownTime;
    private int mMaxPointerCount;
    private float mMaxDisplacement;
    private boolean mAnyPointerUp;

    private final int[] mPointerIds = new int[MAX_TRACKED_POINTERS];
    private final float[] mPointerDownX = new float[MAX_TRACKED_POINTERS];
    private final float[] mPointerDownY = new float[MAX_TRACKED_POINTERS];
    private int mTrackedPointerCount;

    public MultiFingerTapDetector(float touchSlop, long longPressTimeout) {
        mTouchSlop = touchSlop;
        mLongPressTimeout = longPressTimeout;
    }

    /** Start tracking a gesture, from {@code ACTION_DOWN}. */
    public void onDown(long eventTime, float x, float y) {
        onDown(eventTime, 0, x, y);
    }

    /** Start tracking a gesture with explicit primary {@code pointerId}, from {@code ACTION_DOWN}. */
    public void onDown(long eventTime, int pointerId, float x, float y) {
        mTracking = true;
        mDownTime = eventTime;
        mMaxPointerCount = 1;
        mMaxDisplacement = 0f;
        mAnyPointerUp = false;
        mTrackedPointerCount = 1;
        mPointerIds[0] = pointerId;
        mPointerDownX[0] = x;
        mPointerDownY[0] = y;
    }

    /**
     * Record a secondary pointer going down, from {@code ACTION_POINTER_DOWN}.
     * Always updates {@link #getMaxPointerCount()} even if tap eligibility has already been
     * cancelled so callers still know the touch stream became multi-touch.
     */
    public void onPointerDown(int pointerId, float x, float y, int pointerCount) {
        if (pointerCount > mMaxPointerCount) mMaxPointerCount = pointerCount;
        if (!mTracking) return;
        if (mAnyPointerUp || pointerCount > MAX_TRACKED_POINTERS) {
            mTracking = false;
            return;
        }
        for (int i = 0; i < mTrackedPointerCount; i++) {
            if (mPointerIds[i] == pointerId) {
                mPointerDownX[i] = x;
                mPointerDownY[i] = y;
                return;
            }
        }
        if (mTrackedPointerCount >= MAX_TRACKED_POINTERS) {
            mTracking = false;
            return;
        }
        mPointerIds[mTrackedPointerCount] = pointerId;
        mPointerDownX[mTrackedPointerCount] = x;
        mPointerDownY[mTrackedPointerCount] = y;
        mTrackedPointerCount++;
    }

    /** Record the pointer count after an {@code ACTION_POINTER_DOWN} (for callers without per-pointer coords). */
    public void onPointerCount(int pointerCount) {
        if (pointerCount > mMaxPointerCount) mMaxPointerCount = pointerCount;
        if (!mTracking) return;
        if (mAnyPointerUp || pointerCount > MAX_TRACKED_POINTERS) {
            mTracking = false;
        }
    }

    /** Track movement for a specific active {@code pointerId}, from {@code ACTION_MOVE} or up events. */
    public void onPointerMove(int pointerId, float x, float y) {
        if (!mTracking) return;
        for (int i = 0; i < mTrackedPointerCount; i++) {
            if (mPointerIds[i] == pointerId) {
                float dx = x - mPointerDownX[i];
                float dy = y - mPointerDownY[i];
                float displacement = (float) Math.sqrt(dx * dx + dy * dy);
                if (displacement > mMaxDisplacement) {
                    mMaxDisplacement = displacement;
                    if (mMaxDisplacement >= mTouchSlop) {
                        mTracking = false;
                    }
                }
                return;
            }
        }
    }

    /** Track the first pointer's movement, from {@code ACTION_MOVE}. */
    public void onMove(float x, float y) {
        if (mTrackedPointerCount > 0) {
            onPointerMove(mPointerIds[0], x, y);
        }
    }

    /** Record that a non-last pointer lifted, from {@code ACTION_POINTER_UP}. */
    public void onPointerUp(int pointerId) {
        mAnyPointerUp = true;
    }

    /**
     * Finish the gesture, from {@code ACTION_UP} of the last pointer.
     *
     * @return {@link #TAP_TWO_FINGERS}, {@link #TAP_THREE_FINGERS} or {@link #TAP_NONE}.
     */
    public int onUp(long eventTime) {
        if (!mTracking) return TAP_NONE;
        int result = classifyTap(mMaxPointerCount, mMaxDisplacement, mTouchSlop, eventTime - mDownTime, mLongPressTimeout);
        mTracking = false;
        return result;
    }

    public void onCancel() {
        mTracking = false;
    }

    public boolean isTracking() {
        return mTracking;
    }

    /** The maximum pointer count seen in the current or last gesture, reset by {@link #onDown}. */
    public int getMaxPointerCount() {
        return mMaxPointerCount;
    }

    /** Pure classification, exposed for tests. */
    public static int classifyTap(int maxPointerCount, float maxDisplacement, float touchSlop,
                                  long duration, long longPressTimeout) {
        if (maxPointerCount < 2 || maxPointerCount > 3) return TAP_NONE;
        if (maxDisplacement >= touchSlop) return TAP_NONE;
        if (duration >= longPressTimeout) return TAP_NONE;
        return maxPointerCount;
    }
}
