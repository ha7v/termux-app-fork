package com.termux.shared.termux.extrakeys;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.function.Predicate;

/**
 * Supported swipe directions for an {@link ExtraKeyButton}, modeled after Unexpected Keyboard's
 * corner-swipe and swipe-up gestures.
 *
 * <p>The circle around the initial touch point is quantized into 16 sectors (22.5° each),
 * clockwise starting from straight up (sector 0 is 0°..22.5° right of up, sector 15 is
 * 0°..22.5° left of up). When a button defines only a subset of directions, {@link #resolveNearest}
 * snaps to the nearest populated direction within ±2 sectors (±45°), giving seamless 360° coverage
 * when all 5 directions are assigned and a generous 135° upper arc for legacy single-popup keys,
 * without misfiring across an empty perpendicular corner.
 */
public enum ExtraKeyDirection {

    /** Top-left corner swipe. */
    NORTH_WEST("nw", new String[]{"nw", "top_left", "ul"}),

    /** Straight-up swipe (also aliased by legacy {@code popup}). */
    UP("up", new String[]{"up", ExtraKeyButton.KEY_POPUP, "n"}),

    /** Top-right corner swipe. */
    NORTH_EAST("ne", new String[]{"ne", "top_right", "ur"}),

    /** Bottom-left corner swipe. */
    SOUTH_WEST("sw", new String[]{"sw", "bottom_left", "dl"}),

    /** Bottom-right corner swipe. */
    SOUTH_EAST("se", new String[]{"se", "bottom_right", "dr"});

    /**
     * Maps each of the 16 angular sectors (clockwise from top) to its primary direction,
     * or {@code null} for unmapped cardinal axes (East, South, West) which smoothly split
     * to their nearest adjacent corner via {@link #NEAREST_SECTOR_OFFSETS}.
     */
    private static final ExtraKeyDirection[] SECTOR_TO_DIRECTION = new ExtraKeyDirection[]{
        UP,          //  0: -90°   .. -67.5° (top, right half)
        NORTH_EAST,  //  1: -67.5° .. -45°
        NORTH_EAST,  //  2: -45°   .. -22.5°
        null,        //  3: -22.5° ..  0°    (east, upper half -> snaps to NE)
        null,        //  4:  0°    .. +22.5° (east, lower half -> snaps to SE)
        SOUTH_EAST,  //  5: +22.5° .. +45°
        SOUTH_EAST,  //  6: +45°   .. +67.5°
        null,        //  7: +67.5° .. +90°   (south, right half -> snaps to SE)
        null,        //  8: +90°   .. +112.5°(south, left half -> snaps to SW)
        SOUTH_WEST,  //  9: +112.5°.. +135°
        SOUTH_WEST,  // 10: +135°  .. +157.5°
        null,        // 11: +157.5°.. +180°  (west, lower half -> snaps to SW)
        null,        // 12: -180°  .. -157.5°(west, upper half -> snaps to NW)
        NORTH_WEST,  // 13: -157.5°.. -135°
        NORTH_WEST,  // 14: -135°  .. -112.5°
        UP           // 15: -112.5°.. -90°   (top, left half)
    };

    /** Scan order around target sector: 0, -1, +1, -2, +2 (±45°). */
    private static final int[] NEAREST_SECTOR_OFFSETS = new int[]{0, -1, 1, -2, 2};

    private final String mPrimaryKey;
    private final String[] mJsonKeys;

    ExtraKeyDirection(@NonNull String primaryKey, @NonNull String[] jsonKeys) {
        mPrimaryKey = primaryKey;
        mJsonKeys = jsonKeys;
    }

    /** Canonical JSON property name for this direction (e.g. {@code "nw"}, {@code "up"}). */
    @NonNull
    public String getPrimaryKey() {
        return mPrimaryKey;
    }

    /** Accepted JSON property names (canonical + aliases) for this direction. */
    @NonNull
    public String[] getJsonKeys() {
        return mJsonKeys.clone();
    }

    @NonNull
    String[] jsonKeys() {
        return mJsonKeys;
    }

    /** Whether this direction has a diagonal (horizontal + vertical) component. */
    public boolean isDiagonal() {
        return this != UP;
    }

    /** Whether this direction sits along the top edge of the key. */
    public boolean isTop() {
        return this == NORTH_WEST || this == UP || this == NORTH_EAST;
    }

    /**
     * Quantize a non-zero touch delta {@code (dx, dy)} (screen coordinates: +x right, +y down)
     * into one of 16 clockwise sectors starting from straight up.
     */
    public static int sectorFromDelta(float dx, float dy) {
        if (!Float.isFinite(dx) || !Float.isFinite(dy)) {
            return 0;
        }
        double angle = Math.atan2(dy, dx) + Math.PI; // [0, 2*PI], 0 = left, PI/2 = up
        int raw = (int) Math.floor(angle * 8.0 / Math.PI);
        return (raw + 12) & 15;
    }

    /**
     * Resolve the nearest available direction for delta {@code (dx, dy)} using the given
     * availability predicate, scanning up to ±2 sectors (±45°).
     */
    @Nullable
    public static ExtraKeyDirection resolveNearest(float dx, float dy,
                                                   @NonNull Predicate<ExtraKeyDirection> isAvailable) {
        int sector = sectorFromDelta(dx, dy);
        for (int offset : NEAREST_SECTOR_OFFSETS) {
            int candidateSector = (sector + offset) & 15;
            ExtraKeyDirection dir = SECTOR_TO_DIRECTION[candidateSector];
            if (dir != null && isAvailable.test(dir)) {
                return dir;
            }
        }
        return null;
    }
}
