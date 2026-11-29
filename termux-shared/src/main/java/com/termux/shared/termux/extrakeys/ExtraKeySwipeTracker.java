package com.termux.shared.termux.extrakeys;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Collection;

/**
 * Pure-Java gesture state machine for a single extra-key button supporting tap + 5 directional
 * swipes (NW, UP, NE, SW, SE) with Manhattan-distance deadzone, hysteresis on return-to-center,
 * and nearest-direction snapping.
 */
public final class ExtraKeySwipeTracker {

    /** Result of processing a pointer movement. */
    public static final class MoveResult {
        /** Currently active swipe direction, or {@code null} when in the center zone. */
        @Nullable
        public final ExtraKeyDirection activeDirection;
        /** {@code true} if {@link #activeDirection} changed on this move event. */
        public final boolean directionChanged;
        /** {@code true} if pointer distance has left the center deadzone (cancels center long-press). */
        public final boolean leftCenter;

        MoveResult(@Nullable ExtraKeyDirection activeDirection, boolean directionChanged, boolean leftCenter) {
            this.activeDirection = activeDirection;
            this.directionChanged = directionChanged;
            this.leftCenter = leftCenter;
        }
    }

    private final float mEnterDistPx;
    private final float mExitDistPx;

    private boolean mTracking;
    private float mDownX;
    private float mDownY;
    private boolean mLeftCenter;
    private boolean mLockedToCenter;
    private boolean mDirectionLocked;
    @Nullable
    private ExtraKeyDirection mActiveDirection;

    /**
     * @param enterDistPx Manhattan distance ({@code |dx| + |dy|}) required to enter a swipe direction.
     * @param exitDistPx  Manhattan distance below which an active swipe returns to center (hysteresis).
     */
    public ExtraKeySwipeTracker(float enterDistPx, float exitDistPx) {
        mEnterDistPx = Math.max(1f, enterDistPx);
        mExitDistPx = Math.max(0f, Math.min(exitDistPx, mEnterDistPx));
    }

    /** Begin tracking a press at button-local coordinates {@code (x, y)}. */
    public void onDown(float x, float y) {
        if (!Float.isFinite(x) || !Float.isFinite(y)) {
            reset();
            return;
        }
        mTracking = true;
        mDownX = x;
        mDownY = y;
        mLeftCenter = false;
        mLockedToCenter = false;
        mDirectionLocked = false;
        mActiveDirection = null;
    }

    /**
     * Lock the current gesture to the center key once a center long-press action (auto-repeat or
     * modifier lock) has fired, preventing thumb drift on release from triggering a swipe sub-key.
     */
    public void lockToCenter() {
        if (!mTracking) return;
        mLockedToCenter = true;
        mDirectionLocked = false;
        mActiveDirection = null;
    }

    public boolean isLockedToCenter() {
        return mLockedToCenter;
    }

    /**
     * Lock the current gesture to {@link #mActiveDirection} once a swipe sub-key's auto-repeat or
     * modifier lock has fired, preventing angular drift on finger lift from switching to an
     * adjacent sector and firing a second unintended key.
     */
    public void lockActiveDirection() {
        if (!mTracking || mActiveDirection == null) return;
        mDirectionLocked = true;
    }

    public boolean isDirectionLocked() {
        return mDirectionLocked;
    }

    /** Process a move event at button-local coordinates {@code (x, y)}. */
    @NonNull
    public MoveResult onMove(float x, float y, @NonNull ExtraKeyButton buttonInfo) {
        if (!mTracking || mLockedToCenter) {
            return new MoveResult(null, false, false);
        }
        if (mDirectionLocked) {
            return new MoveResult(mActiveDirection, false, mLeftCenter);
        }
        if (!Float.isFinite(x) || !Float.isFinite(y)) {
            return new MoveResult(mActiveDirection, false, mLeftCenter);
        }

        float dx = x - mDownX;
        float dy = y - mDownY;
        float dist = Math.abs(dx) + Math.abs(dy);

        ExtraKeyDirection previous = mActiveDirection;

        if (mActiveDirection == null) {
            if (!(dist >= mEnterDistPx)) {
                return new MoveResult(null, false, mLeftCenter);
            }
            mLeftCenter = true;
            if (buttonInfo.hasAnySwipeKey()) {
                mActiveDirection = ExtraKeyDirection.resolveNearest(
                    dx, dy, dir -> buttonInfo.getSwipeKey(dir) != null);
            }
        } else {
            if (!(dist >= mExitDistPx)) {
                mActiveDirection = null;
            } else if (buttonInfo.hasAnySwipeKey()) {
                mActiveDirection = ExtraKeyDirection.resolveNearest(
                    dx, dy, dir -> buttonInfo.getSwipeKey(dir) != null);
            }
        }

        return new MoveResult(mActiveDirection, mActiveDirection != previous, mLeftCenter);
    }

    /** Finish tracking on pointer up and return the final swipe direction ({@code null} = center tap). */
    @Nullable
    public ExtraKeyDirection onUp() {
        ExtraKeyDirection result = (mTracking && !mLockedToCenter) ? mActiveDirection : null;
        reset();
        return result;
    }

    /** Abort tracking on cancel. */
    public void reset() {
        mTracking = false;
        mLeftCenter = false;
        mLockedToCenter = false;
        mDirectionLocked = false;
        mActiveDirection = null;
    }

    @Nullable
    public ExtraKeyDirection getActiveDirection() {
        return mActiveDirection;
    }

    public boolean hasLeftCenter() {
        return mLeftCenter;
    }

    /**
     * Determine whether a primary or swipe {@link ExtraKeyButton} should auto-repeat while held.
     *
     * <p>Plain keys repeat when present in {@code repetitiveKeys}. Macros repeat only when they
     * consist of modifier prefixes ({@code CTRL}, {@code ALT}, {@code SHIFT}, {@code FN}) followed
     * by a single key in {@code repetitiveKeys} (e.g. {@code CTRL LEFT}, {@code SHIFT PGUP}),
     * preventing accidental repeat of destructive or multi-step macros like {@code CTRL C}.
     */
    public static boolean isRepetitiveButton(@Nullable ExtraKeyButton buttonInfo,
                                             @Nullable Collection<String> repetitiveKeys) {
        if (buttonInfo == null || repetitiveKeys == null || repetitiveKeys.isEmpty()) {
            return false;
        }
        String key = buttonInfo.getKey();
        if (key == null || key.isEmpty()) {
            return false;
        }
        if (!buttonInfo.isMacro()) {
            return repetitiveKeys.contains(key);
        }
        String[] parts = key.split(" ");
        String targetKey = null;
        for (String part : parts) {
            if (part.isEmpty()) continue;
            if (isModifierKey(part)) {
                if (targetKey != null) {
                    // Modifier after a non-modifier key means a multi-step sequence, not a combo.
                    return false;
                }
            } else {
                if (targetKey != null) {
                    // More than one non-modifier key in the macro.
                    return false;
                }
                targetKey = part;
            }
        }
        return targetKey != null && repetitiveKeys.contains(targetKey);
    }

    private static boolean isModifierKey(@NonNull String key) {
        return SpecialButton.CTRL.getKey().equals(key)
            || SpecialButton.ALT.getKey().equals(key)
            || SpecialButton.SHIFT.getKey().equals(key)
            || SpecialButton.FN.getKey().equals(key);
    }
}
