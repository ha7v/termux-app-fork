package com.termux.shared.termux.extrakeys;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Pure-Java layout solver for the 5 directional sub-labels ({@code NW}, {@code UP}, {@code NE},
 * {@code SW}, {@code SE}) rendered on an {@link ExtraKeyButtonView}.
 *
 * <p>Kept strictly free of Android framework dependencies and zero-allocation per {@code compute()}
 * call so typography geometry, Gestalt proximity spacing, optical symmetry, and anti-collision
 * invariants can be unit-tested and previewed directly on the JVM.
 */
public final class ExtraKeySubLabelLayout {

    private static final ExtraKeyDirection[] DIRECTIONS = ExtraKeyDirection.values();

    public static final float SUB_LABEL_HEIGHT_RATIO = 0.22f;
    public static final float SUB_LABEL_MAX_SP = 9.5f;
    public static final float SUB_LABEL_MIN_SP = 6.0f;
    public static final float ACTIVE_SUB_LABEL_SCALE = 1.15f;

    /** Horizontal alignment for a placed sub-label anchor {@code x}. */
    public enum HorizontalAlign {
        LEFT,
        CENTER,
        RIGHT
    }

    /**
     * Font measurement callback using positive magnitudes for ascent (above baseline) and descent
     * (below baseline) so Android {@code Paint.FontMetrics} and JVM {@code FontMetrics} adapt
     * identically without sign inversion bugs.
     */
    public interface TextMetrics {
        float measureText(@NonNull String text, float textSizePx, boolean bold);

        /** Positive distance above the text baseline. */
        float getAscentAboveBaseline(float textSizePx, boolean bold);

        /** Positive distance below the text baseline. */
        float getDescentBelowBaseline(float textSizePx, boolean bold);
    }

    /** Tunable layout parameters for horizontal corner convergence and margins. */
    public static final class Spec {

        /** Minimum corner spread ({@code 0.0}: maximum inward convergence, {@code 24% / 76%}). */
        public static final float MIN_CORNER_SPREAD = 0.0f;
        /** Maximum corner spread ({@code 1.0}: original edge-hugging alignment). */
        public static final float MAX_CORNER_SPREAD = 1.0f;
        /** Default corner spread ({@code 0.75}: gentle inward convergence, {@code 14.25% / 85.75%}). */
        public static final float DEFAULT_CORNER_SPREAD = 0.75f;

        private static final float COMPACT_CORNER_CENTER_RATIO_X = 0.24f;
        private static final float EDGE_CORNER_CENTER_RATIO_X = 0.11f;

        /** Historical edge-hugging layout prior to corner convergence ({@code spread = 1.0}). */
        public static final Spec LEGACY = new Spec(0.06f, 0.05f, 0f, false, false);

        /**
         * Balanced default ({@code spread = 0.75}): keys without an {@code UP} label (e.g.
         * 4-corner symbol clusters like {@code ~}, {@code *}, {@code -}, {@code =}) and keys with
         * {@code UP} + bottom corners (no top corners, like {@code /}, {@code .}, {@code "}) gently
         * pull narrow corner symbols inward while keeping every row on one unified {@code 5%}
         * vertical baseline. Wide multi-character corner labels automatically relax outward to
         * avoid clipping or crowding the center.
         */
        public static final Spec DEFAULT = fromSpread(DEFAULT_CORNER_SPREAD);

        /**
         * Build a layout spec from a normalized {@code spread} in {@code [0.0, 1.0]}:
         * {@code 1.0} matches {@link #LEGACY} edge-hugging placement, {@code 0.0} pulls corners
         * tightly inward ({@code 24% / 76%}), and intermediate values (such as the {@code 0.75}
         * default or {@code 0.50}) interpolate linearly while keeping a unified {@code 5%}
         * vertical row baseline.
         */
        @NonNull
        public static Spec fromSpread(float spread) {
            float safeSpread = Float.isFinite(spread) ? spread : DEFAULT_CORNER_SPREAD;
            float clamped = clamp(safeSpread, MIN_CORNER_SPREAD, MAX_CORNER_SPREAD);
            if (clamped >= MAX_CORNER_SPREAD) {
                return LEGACY;
            }
            float ratioX = COMPACT_CORNER_CENTER_RATIO_X
                - clamped * (COMPACT_CORNER_CENTER_RATIO_X - EDGE_CORNER_CENTER_RATIO_X);
            return new Spec(0.06f, 0.05f, ratioX, true, true);
        }

        public final float basePadXRatio;
        public final float basePadYRatio;
        /** Desired center-X ratio from the outer edge for pulled-in corners (e.g. {@code 0.24f} => 24% / 76%). */
        public final float cornerCenterRatioX;
        /** Pull diagonal corners inward on keys without an {@code UP} label. */
        public final boolean insetCornerOnlyKeys;
        /** Also pull bottom corners inward on keys that have {@code UP} but no top corners ({@code NW}/{@code NE}). */
        public final boolean insetBottomWhenNoTopCorners;

        public Spec(float basePadXRatio,
                    float basePadYRatio,
                    float cornerCenterRatioX,
                    boolean insetCornerOnlyKeys,
                    boolean insetBottomWhenNoTopCorners) {
            this.basePadXRatio = basePadXRatio;
            this.basePadYRatio = basePadYRatio;
            this.cornerCenterRatioX = cornerCenterRatioX;
            this.insetCornerOnlyKeys = insetCornerOnlyKeys;
            this.insetBottomWhenNoTopCorners = insetBottomWhenNoTopCorners;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof Spec)) return false;
            Spec other = (Spec) o;
            return Float.compare(other.basePadXRatio, basePadXRatio) == 0
                && Float.compare(other.basePadYRatio, basePadYRatio) == 0
                && Float.compare(other.cornerCenterRatioX, cornerCenterRatioX) == 0
                && insetCornerOnlyKeys == other.insetCornerOnlyKeys
                && insetBottomWhenNoTopCorners == other.insetBottomWhenNoTopCorners;
        }

        @Override
        public int hashCode() {
            int result = Float.floatToIntBits(basePadXRatio);
            result = 31 * result + Float.floatToIntBits(basePadYRatio);
            result = 31 * result + Float.floatToIntBits(cornerCenterRatioX);
            result = 31 * result + (insetCornerOnlyKeys ? 1 : 0);
            result = 31 * result + (insetBottomWhenNoTopCorners ? 1 : 0);
            return result;
        }
    }

    /** Reusable output buffer holding computed placement for all 5 directions (zero-allocation in {@code onDraw}). */
    public static final class Result {
        public final boolean[] visible = new boolean[DIRECTIONS.length];
        public final float[] x = new float[DIRECTIONS.length];
        public final float[] y = new float[DIRECTIONS.length];
        public final float[] textSizePx = new float[DIRECTIONS.length];
        public final float[] measuredWidth = new float[DIRECTIONS.length];
        public final float[] leftEdge = new float[DIRECTIONS.length];
        public final float[] rightEdge = new float[DIRECTIONS.length];
        public final float[] topEdge = new float[DIRECTIONS.length];
        public final float[] bottomEdge = new float[DIRECTIONS.length];
        public final HorizontalAlign[] align = new HorizontalAlign[DIRECTIONS.length];

        void clear() {
            for (int i = 0; i < DIRECTIONS.length; i++) {
                visible[i] = false;
                x[i] = 0f;
                y[i] = 0f;
                textSizePx[i] = 0f;
                measuredWidth[i] = 0f;
                leftEdge[i] = 0f;
                rightEdge[i] = 0f;
                topEdge[i] = 0f;
                bottomEdge[i] = 0f;
                align[i] = HorizontalAlign.CENTER;
            }
        }
    }

    private ExtraKeySubLabelLayout() {}

    /** Compute layout using {@link Spec#DEFAULT}. */
    public static void compute(float width,
                               float height,
                               float density,
                               float minSpPx,
                               float maxSpPx,
                               @NonNull String[] labels,
                               @Nullable boolean[] boldFlags,
                               @Nullable boolean[] enlargedFlags,
                               @NonNull TextMetrics metrics,
                               @NonNull Result out) {
        compute(width, height, density, minSpPx, maxSpPx, labels, boldFlags, enlargedFlags,
            metrics, Spec.DEFAULT, out);
    }

    /** Compute sub-label coordinates, text sizes, alignments, and bounding edges into {@code out}. */
    public static void compute(float width,
                               float height,
                               float density,
                               float minSpPx,
                               float maxSpPx,
                               @NonNull String[] labels,
                               @Nullable boolean[] boldFlags,
                               @Nullable boolean[] enlargedFlags,
                               @NonNull TextMetrics metrics,
                               @NonNull Spec spec,
                               @NonNull Result out) {
        out.clear();
        if (!Float.isFinite(width) || !Float.isFinite(height) || width <= 0f || height <= 0f) {
            return;
        }

        boolean hasNW = hasLabel(labels, ExtraKeyDirection.NORTH_WEST);
        boolean hasUP = hasLabel(labels, ExtraKeyDirection.UP);
        boolean hasNE = hasLabel(labels, ExtraKeyDirection.NORTH_EAST);
        boolean hasSW = hasLabel(labels, ExtraKeyDirection.SOUTH_WEST);
        boolean hasSE = hasLabel(labels, ExtraKeyDirection.SOUTH_EAST);
        if (!hasNW && !hasUP && !hasNE && !hasSW && !hasSE) {
            return;
        }

        float basePadX = Math.max(3f * density, width * spec.basePadXRatio);
        float basePadY = Math.max(2f * density, height * spec.basePadYRatio);
        float usableWidth = Math.max(1f, width - 2f * basePadX);

        float baseTextSize = Math.max(minSpPx, Math.min(height * SUB_LABEL_HEIGHT_RATIO, maxSpPx));
        float topSlotMaxWidth = computeTopSlotWidth(usableWidth, hasNW, hasUP, hasNE);
        float bottomSlotMaxWidth = (hasSW && hasSE) ? usableWidth * 0.47f : usableWidth * 0.90f;

        boolean pullTopCornersIn = spec.insetCornerOnlyKeys && !hasUP && (hasNW || hasNE);
        boolean pullBottomCornersIn = (spec.insetCornerOnlyKeys && !hasUP && (hasSW || hasSE))
            || (spec.insetBottomWhenNoTopCorners && hasUP && !hasNW && !hasNE && (hasSW || hasSE));
        float centerGap = Math.max(4f * density, width * 0.08f);

        for (int i = 0; i < DIRECTIONS.length; i++) {
            String label = labels[i];
            if (label == null || label.isEmpty()) continue;

            ExtraKeyDirection dir = DIRECTIONS[i];
            boolean isTop = dir.isTop();
            boolean bold = boldFlags != null && boldFlags[i];
            boolean enlarged = enlargedFlags != null && enlargedFlags[i];

            float targetSize = enlarged
                ? Math.min(baseTextSize * ACTIVE_SUB_LABEL_SCALE, maxSpPx * ACTIVE_SUB_LABEL_SCALE)
                : baseTextSize;
            float maxSlotW = isTop ? topSlotMaxWidth : bottomSlotMaxWidth;

            float measured = metrics.measureText(label, targetSize, bold);
            float finalSize = targetSize;
            if (measured > maxSlotW && measured > 0f) {
                finalSize = Math.max(minSpPx, targetSize * (maxSlotW / measured));
                measured = metrics.measureText(label, finalSize, bold);
            }

            float ascent = Math.max(0f, metrics.getAscentAboveBaseline(finalSize, bold));
            float descent = Math.max(0f, metrics.getDescentBelowBaseline(finalSize, bold));

            out.visible[i] = true;
            out.textSizePx[i] = finalSize;
            out.measuredWidth[i] = measured;

            if (dir == ExtraKeyDirection.UP) {
                float cx = width * 0.5f;
                float halfW = measured * 0.5f;
                out.align[i] = HorizontalAlign.CENTER;
                out.x[i] = cx;
                out.leftEdge[i] = cx - halfW;
                out.rightEdge[i] = cx + halfW;
            } else {
                boolean isWest = (dir == ExtraKeyDirection.NORTH_WEST || dir == ExtraKeyDirection.SOUTH_WEST);
                boolean inset = isTop ? pullTopCornersIn : pullBottomCornersIn;
                boolean hasSibling = isTop ? (isWest ? hasNE : hasNW) : (isWest ? hasSE : hasSW);
                placeCorner(out, i, isWest, inset, hasSibling, width, basePadX, centerGap,
                    measured, spec.cornerCenterRatioX);
            }

            float baselineY = isTop ? (basePadY + ascent) : (height - basePadY - descent);
            out.y[i] = baselineY;
            out.topEdge[i] = baselineY - ascent;
            out.bottomEdge[i] = baselineY + descent;
        }
    }

    private static void placeCorner(@NonNull Result out,
                                    int index,
                                    boolean isWest,
                                    boolean inset,
                                    boolean hasSibling,
                                    float width,
                                    float basePadX,
                                    float centerGap,
                                    float measured,
                                    float cornerCenterRatioX) {
        if (inset && cornerCenterRatioX > 0f) {
            float halfW = measured * 0.5f;
            float desiredCx = isWest ? (width * cornerCenterRatioX) : (width * (1f - cornerCenterRatioX));
            float minCx;
            float maxCx;
            if (isWest) {
                minCx = basePadX + halfW;
                maxCx = hasSibling ? (width * 0.5f - centerGap * 0.5f - halfW) : (width - basePadX - halfW);
            } else {
                maxCx = width - basePadX - halfW;
                minCx = hasSibling ? (width * 0.5f + centerGap * 0.5f + halfW) : (basePadX + halfW);
            }
            float cx = (minCx <= maxCx) ? clamp(desiredCx, minCx, maxCx) : (isWest ? minCx : maxCx);
            out.align[index] = HorizontalAlign.CENTER;
            out.x[index] = cx;
            out.leftEdge[index] = cx - halfW;
            out.rightEdge[index] = cx + halfW;
        } else if (isWest) {
            out.align[index] = HorizontalAlign.LEFT;
            out.x[index] = basePadX;
            out.leftEdge[index] = basePadX;
            out.rightEdge[index] = basePadX + measured;
        } else {
            out.align[index] = HorizontalAlign.RIGHT;
            out.x[index] = width - basePadX;
            out.leftEdge[index] = width - basePadX - measured;
            out.rightEdge[index] = width - basePadX;
        }
    }

    static float computeTopSlotWidth(float usableWidth, boolean hasNW, boolean hasUP, boolean hasNE) {
        if (hasUP && (hasNW || hasNE)) {
            // <= 1/3 with clearance so NW (LEFT), UP (CENTER), and NE (RIGHT) never collide.
            return usableWidth * 0.31f;
        }
        if (hasNW && hasNE) {
            return usableWidth * 0.47f;
        }
        return usableWidth * 0.90f;
    }

    private static boolean hasLabel(@NonNull String[] labels, @NonNull ExtraKeyDirection dir) {
        String s = labels[dir.ordinal()];
        return s != null && !s.isEmpty();
    }

    private static float clamp(float val, float min, float max) {
        return Math.max(min, Math.min(max, val));
    }
}
