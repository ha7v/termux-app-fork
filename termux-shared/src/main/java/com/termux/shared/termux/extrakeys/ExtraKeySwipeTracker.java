package com.termux.shared.termux.extrakeys;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Collection;

/**
 * Pure-Java gesture state machine for a single extra-key button supporting tap + 5 directional
 * swipes (NW, UP, NE, SW, SE) with Manhattan-distance deadzone, return-to-center hysteresis,
 * nearest-direction snapping, and an optional pure-horizontal corridor that yields cleanly to a
 * hosting toolbar pager without flashing sub-key popups or misfiring primary clicks.
 */
public final class ExtraKeySwipeTracker {

    /** Explicit single-finger gesture state for an extra-key button. */
    public enum State {
        IDLE,
        CENTER,
        HORIZONTAL_YIELD,
        KEY_SWIPE,
        LOCKED_CENTER,
        LOCKED_DIRECTION
    }

    /** Result of processing a pointer movement. */
    public static final class MoveResult {
        /** Currently active swipe direction, or {@code null} when not aiming at a sub-key. */
        @Nullable
        public final ExtraKeyDirection activeDirection;
        /** {@code true} if {@link #activeDirection} changed on this move event. */
        public final boolean directionChanged;
        /** {@code true} if the finger is outside the center tap zone (cancels center long-press). */
        public final boolean leftCenter;
        /** {@code true} once the touch belongs to key territory and parent intercept should lock. */
        public final boolean lockParentIntercept;
        /** {@code true} while inside the center tap zone (primary button stays pressed). */
        public final boolean inCenter;

        MoveResult(@Nullable ExtraKeyDirection activeDirection,
                   boolean directionChanged,
                   boolean leftCenter,
                   boolean lockParentIntercept,
                   boolean inCenter) {
            this.activeDirection = activeDirection;
            this.directionChanged = directionChanged;
            this.leftCenter = leftCenter;
            this.lockParentIntercept = lockParentIntercept;
            this.inCenter = inCenter;
        }
    }

    /** Final release decision returned by {@link #finish()}. */
    public static final class ReleaseResult {
        /** {@code true} if lifting here should click the primary key. */
        public final boolean firePrimaryClick;
        /** Aimed directional sub-key to trigger on release, or {@code null}. */
        @Nullable
        public final ExtraKeyDirection swipeDirection;

        ReleaseResult(boolean firePrimaryClick, @Nullable ExtraKeyDirection swipeDirection) {
            this.firePrimaryClick = firePrimaryClick;
            this.swipeDirection = swipeDirection;
        }
    }

    private final float mEnterDistPx;
    private final float mExitDistPx;
    private float mHorizontalCorridorRatio;

    private State mState = State.IDLE;
    private float mDownX;
    private float mDownY;
    private boolean mCommittedToKey;
    @Nullable
    private ExtraKeyDirection mActiveDirection;

    /**
     * @param enterDistPx Manhattan distance ({@code |dx| + |dy|}) required to leave the center zone.
     * @param exitDistPx  Manhattan distance below which a gesture returns to center (hysteresis).
     */
    public ExtraKeySwipeTracker(float enterDistPx, float exitDistPx) {
        this(enterDistPx, exitDistPx, 0f);
    }

    /**
     * @param enterDistPx             Manhattan distance ({@code |dx| + |dy|}) required to leave center.
     * @param exitDistPx              Manhattan distance below which a gesture returns to center.
     * @param horizontalCorridorRatio {@code |dx| / |dy|} threshold above which leaving center yields
     *                                to a horizontal toolbar swipe (e.g. {@code 3.0f} = ±18.4°);
     *                                {@code <= 0} disables the corridor.
     */
    public ExtraKeySwipeTracker(float enterDistPx, float exitDistPx, float horizontalCorridorRatio) {
        mEnterDistPx = Math.max(1f, enterDistPx);
        mExitDistPx = Math.max(0f, Math.min(exitDistPx, mEnterDistPx));
        mHorizontalCorridorRatio = sanitizeCorridorRatio(horizontalCorridorRatio);
    }

    /** Update the horizontal yield corridor ratio ({@code <= 0} disables yielding). */
    public void setHorizontalCorridorRatio(float horizontalCorridorRatio) {
        mHorizontalCorridorRatio = sanitizeCorridorRatio(horizontalCorridorRatio);
    }

    public float getHorizontalCorridorRatio() {
        return mHorizontalCorridorRatio;
    }

    private static float sanitizeCorridorRatio(float ratio) {
        return (Float.isFinite(ratio) && ratio > 0f) ? ratio : 0f;
    }

    /** Begin tracking a press at button-local coordinates {@code (x, y)}. */
    public void onDown(float x, float y) {
        if (!Float.isFinite(x) || !Float.isFinite(y)) {
            reset();
            return;
        }
        mState = State.CENTER;
        mDownX = x;
        mDownY = y;
        mCommittedToKey = false;
        mActiveDirection = null;
    }

    /**
     * Lock the current gesture to the center key once a center long-press action (auto-repeat or
     * modifier lock) has fired, preventing thumb drift on release from triggering a swipe sub-key.
     */
    public void lockToCenter() {
        if (mState == State.IDLE) return;
        mState = State.LOCKED_CENTER;
        mCommittedToKey = true;
        mActiveDirection = null;
    }

    public boolean isLockedToCenter() {
        return mState == State.LOCKED_CENTER;
    }

    /**
     * Lock the current gesture to {@link #mActiveDirection} once a swipe sub-key's auto-repeat or
     * modifier lock has fired, preventing angular drift on finger lift from switching to an
     * adjacent sector and firing a second unintended key.
     */
    public void lockActiveDirection() {
        if (mState == State.IDLE || mActiveDirection == null) return;
        mState = State.LOCKED_DIRECTION;
        mCommittedToKey = true;
    }

    public boolean isDirectionLocked() {
        return mState == State.LOCKED_DIRECTION;
    }

    /** After a chord, repeat or modifier lock, lifting with thumb drift cannot pick a new key. */
    void lockCurrentTarget() {
        if (mState == State.CENTER) lockToCenter();
        else if (mState == State.KEY_SWIPE) lockActiveDirection();
    }

    /** Process a move event at button-local coordinates {@code (x, y)}. */
    @NonNull
    public MoveResult onMove(float x, float y, @NonNull ExtraKeyButton buttonInfo) {
        return onMove(x, y, buttonInfo, true);
    }

    /**
     * Process a move event at button-local coordinates {@code (x, y)}.
     *
     * @param allowHorizontalYield {@code true} for single-finger touches when horizontal bar swipes
     *                             are permitted; {@code false} during multi-touch chording.
     */
    @NonNull
    public MoveResult onMove(float x, float y, @NonNull ExtraKeyButton buttonInfo, boolean allowHorizontalYield) {
        if (mState == State.IDLE || mState == State.LOCKED_CENTER) {
            return new MoveResult(null, false, false, mCommittedToKey, mState == State.LOCKED_CENTER);
        }
        if (mState == State.LOCKED_DIRECTION) {
            return new MoveResult(mActiveDirection, false, true, true, false);
        }
        if (!Float.isFinite(x) || !Float.isFinite(y)) {
            return new MoveResult(mActiveDirection, false, mState != State.CENTER,
                mCommittedToKey, mState == State.CENTER);
        }

        float dx = x - mDownX;
        float dy = y - mDownY;
        float absDx = Math.abs(dx);
        float absDy = Math.abs(dy);
        float dist = absDx + absDy;

        boolean inHorizontalCorridor = allowHorizontalYield
            && !mCommittedToKey
            && mHorizontalCorridorRatio > 0f
            && absDx > absDy * mHorizontalCorridorRatio;

        ExtraKeyDirection previous = mActiveDirection;

        switch (mState) {
            case CENTER:
                if (dist >= mEnterDistPx) {
                    if (inHorizontalCorridor) {
                        mState = State.HORIZONTAL_YIELD;
                        mActiveDirection = null;
                    } else {
                        mState = State.KEY_SWIPE;
                        mCommittedToKey = true;
                        mActiveDirection = resolveDirection(dx, dy, buttonInfo);
                    }
                }
                break;

            case HORIZONTAL_YIELD:
                if (!(dist >= mExitDistPx)) {
                    mState = State.CENTER;
                    mActiveDirection = null;
                } else if (!inHorizontalCorridor) {
                    mState = State.KEY_SWIPE;
                    mCommittedToKey = true;
                    mActiveDirection = resolveDirection(dx, dy, buttonInfo);
                }
                break;

            case KEY_SWIPE:
                if (!(dist >= mExitDistPx)) {
                    mState = State.CENTER;
                    mActiveDirection = null;
                } else {
                    mActiveDirection = resolveDirection(dx, dy, buttonInfo);
                }
                break;

            default:
                break;
        }

        boolean inCenter = mState == State.CENTER;
        return new MoveResult(
            mActiveDirection,
            mActiveDirection != previous,
            !inCenter,
            mCommittedToKey,
            inCenter
        );
    }

    @Nullable
    private static ExtraKeyDirection resolveDirection(float dx, float dy, @NonNull ExtraKeyButton buttonInfo) {
        if (!buttonInfo.hasAnySwipeKey()) {
            return null;
        }
        return ExtraKeyDirection.resolveNearest(dx, dy, dir -> buttonInfo.getSwipeKey(dir) != null);
    }

    /**
     * Finish tracking on pointer up and return the release outcome (primary click, directional
     * swipe, or silent cancel if released in the horizontal corridor or an unmapped direction).
     */
    @NonNull
    public ReleaseResult finish() {
        ReleaseResult result;
        switch (mState) {
            case CENTER:
                result = new ReleaseResult(true, null);
                break;
            case KEY_SWIPE:
            case LOCKED_DIRECTION:
                result = new ReleaseResult(false, mActiveDirection);
                break;
            case IDLE:
            case HORIZONTAL_YIELD:
            case LOCKED_CENTER:
            default:
                result = new ReleaseResult(false, null);
                break;
        }
        reset();
        return result;
    }

    /** Finish tracking on pointer up and return the final swipe direction ({@code null} if none). */
    @Nullable
    public ExtraKeyDirection onUp() {
        return finish().swipeDirection;
    }

    /** Abort tracking on cancel. */
    public void reset() {
        mState = State.IDLE;
        mCommittedToKey = false;
        mActiveDirection = null;
    }

    @NonNull
    public State getState() {
        return mState;
    }

    @Nullable
    public ExtraKeyDirection getActiveDirection() {
        return mActiveDirection;
    }

    public boolean hasLeftCenter() {
        return mState != State.IDLE && mState != State.CENTER && mState != State.LOCKED_CENTER;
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
