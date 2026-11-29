package com.termux.shared.termux.extrakeys;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.termux.shared.termux.extrakeys.ExtraKeySubLabelLayout.HorizontalAlign;
import com.termux.shared.termux.extrakeys.ExtraKeySubLabelLayout.Result;
import com.termux.shared.termux.extrakeys.ExtraKeySubLabelLayout.Spec;
import com.termux.shared.termux.extrakeys.ExtraKeySubLabelLayout.TextMetrics;

import org.junit.Test;

/**
 * Pure-JVM white-box geometry tests for {@link ExtraKeySubLabelLayout}: verifies corner
 * convergence, Gestalt proximity ratios, optical symmetry, anti-collision, and vertical clamping
 * without any Android framework dependency.
 */
public class ExtraKeySubLabelLayoutTest {

    private static final float DENSITY = 3.0f;
    private static final float MIN_SP_PX = ExtraKeySubLabelLayout.SUB_LABEL_MIN_SP * DENSITY;
    private static final float MAX_SP_PX = ExtraKeySubLabelLayout.SUB_LABEL_MAX_SP * DENSITY;

    /** Realistic proportional monospace-ish metrics (0.58em per char, 0.90em ascent, 0.25em descent). */
    private static final TextMetrics PROPORTIONAL_METRICS = new TextMetrics() {
        @Override
        public float measureText(String text, float textSizePx, boolean bold) {
            float factor = bold ? 1.05f : 1.0f;
            float width = 0f;
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (c == '!' || c == '|' || c == ':' || c == ',' || c == ';' || c == '\'' || c == '`') {
                    width += textSizePx * 0.32f;
                } else if (c == '@' || c == '%' || c == '#' || c == 'W' || c == 'M') {
                    width += textSizePx * 0.85f;
                } else {
                    width += textSizePx * 0.58f;
                }
            }
            return width * factor;
        }

        @Override
        public float getAscentAboveBaseline(float textSizePx, boolean bold) {
            return textSizePx * 0.90f;
        }

        @Override
        public float getDescentBelowBaseline(float textSizePx, boolean bold) {
            return textSizePx * 0.25f;
        }
    };

    private static String[] labels(String nw, String up, String ne, String sw, String se) {
        String[] arr = new String[ExtraKeyDirection.values().length];
        arr[ExtraKeyDirection.NORTH_WEST.ordinal()] = nw;
        arr[ExtraKeyDirection.UP.ordinal()] = up;
        arr[ExtraKeyDirection.NORTH_EAST.ordinal()] = ne;
        arr[ExtraKeyDirection.SOUTH_WEST.ordinal()] = sw;
        arr[ExtraKeyDirection.SOUTH_EAST.ordinal()] = se;
        return arr;
    }

    @Test
    public void fourCornerSymbolKeyIsOpticallySymmetricAndBeatsNeighborProximity() {
        // Typical 7-column key at ~1.2x height: 58dp x 44dp at 3x density
        float keyW = 58f * DENSITY;
        float keyH = 44f * DENSITY;
        String[] tilde = labels("!", null, "@", "?", "%");
        String[] star = labels("$", null, "`", "^", "#");

        Result legacyTilde = new Result();
        Result legacyStar = new Result();
        ExtraKeySubLabelLayout.compute(keyW, keyH, DENSITY, MIN_SP_PX, MAX_SP_PX,
            tilde, null, null, PROPORTIONAL_METRICS, Spec.LEGACY, legacyTilde);
        ExtraKeySubLabelLayout.compute(keyW, keyH, DENSITY, MIN_SP_PX, MAX_SP_PX,
            star, null, null, PROPORTIONAL_METRICS, Spec.LEGACY, legacyStar);

        Result newTilde = new Result();
        Result newStar = new Result();
        ExtraKeySubLabelLayout.compute(keyW, keyH, DENSITY, MIN_SP_PX, MAX_SP_PX,
            tilde, null, null, PROPORTIONAL_METRICS, Spec.DEFAULT, newTilde);
        ExtraKeySubLabelLayout.compute(keyW, keyH, DENSITY, MIN_SP_PX, MAX_SP_PX,
            star, null, null, PROPORTIONAL_METRICS, Spec.DEFAULT, newStar);

        int nw = ExtraKeyDirection.NORTH_WEST.ordinal();
        int ne = ExtraKeyDirection.NORTH_EAST.ordinal();
        int sw = ExtraKeyDirection.SOUTH_WEST.ordinal();
        int se = ExtraKeyDirection.SOUTH_EAST.ordinal();

        // Optical center alignment forms a strict symmetric rectangle around center (width / 2)
        assertEquals(HorizontalAlign.CENTER, newTilde.align[nw]);
        assertEquals(HorizontalAlign.CENTER, newTilde.align[ne]);
        assertEquals(HorizontalAlign.CENTER, newTilde.align[sw]);
        assertEquals(HorizontalAlign.CENTER, newTilde.align[se]);
        assertEquals(keyW, newTilde.x[nw] + newTilde.x[ne], 1e-3f);
        assertEquals(keyW, newTilde.x[sw] + newTilde.x[se], 1e-3f);
        assertEquals(newTilde.x[nw], newTilde.x[sw], 1e-3f);
        assertEquals(newTilde.x[ne], newTilde.x[se], 1e-3f);

        // Corners pull inward horizontally while preserving one unified row-wide vertical baseline
        assertTrue(newTilde.leftEdge[nw] > legacyTilde.leftEdge[nw]);
        assertTrue(newTilde.rightEdge[ne] < legacyTilde.rightEdge[ne]);
        assertEquals("Top sub-labels must remain aligned on the shared row baseline",
            legacyTilde.topEdge[nw], newTilde.topEdge[nw], 1e-3f);
        assertEquals("Bottom sub-labels must remain aligned on the shared row baseline",
            legacyTilde.bottomEdge[sw], newTilde.bottomEdge[sw], 1e-3f);

        // Inter-key visual edge gap between '@' and '$' widens cleanly at default spread (0.75)
        float legacyNeighborGap = (keyW + legacyStar.leftEdge[nw]) - legacyTilde.rightEdge[ne];
        float defaultNeighborGap = (keyW + newStar.leftEdge[nw]) - newTilde.rightEdge[ne];
        assertTrue("Default spread (0.75) must widen neighbor edge gap vs legacy (legacy="
            + legacyNeighborGap + ", default=" + defaultNeighborGap + ")",
            defaultNeighborGap > legacyNeighborGap * 1.3f);

        // Configurable spread continuum: 1.0 == LEGACY, 0.75 < 0.50 < 0.0 monotonically pulls inward
        assertEquals(Spec.LEGACY, Spec.fromSpread(1.0f));
        assertEquals(Spec.LEGACY, Spec.fromSpread(1.5f)); // clamped above 1.0
        assertEquals(Spec.DEFAULT, Spec.fromSpread(Float.NaN)); // non-finite falls back safely
        assertEquals(Spec.DEFAULT, Spec.fromSpread(Float.POSITIVE_INFINITY));
        assertEquals(Spec.fromSpread(0.75f), Spec.DEFAULT);
        Result halfTilde = new Result();
        Result halfStar = new Result();
        ExtraKeySubLabelLayout.compute(keyW, keyH, DENSITY, MIN_SP_PX, MAX_SP_PX,
            tilde, null, null, PROPORTIONAL_METRICS, Spec.fromSpread(0.5f), halfTilde);
        ExtraKeySubLabelLayout.compute(keyW, keyH, DENSITY, MIN_SP_PX, MAX_SP_PX,
            star, null, null, PROPORTIONAL_METRICS, Spec.fromSpread(0.5f), halfStar);

        Result compactTilde = new Result();
        Result compactStar = new Result();
        ExtraKeySubLabelLayout.compute(keyW, keyH, DENSITY, MIN_SP_PX, MAX_SP_PX,
            tilde, null, null, PROPORTIONAL_METRICS, Spec.fromSpread(-0.5f), compactTilde); // clamped to 0.0
        ExtraKeySubLabelLayout.compute(keyW, keyH, DENSITY, MIN_SP_PX, MAX_SP_PX,
            star, null, null, PROPORTIONAL_METRICS, Spec.fromSpread(0.0f), compactStar);

        float halfNeighborGap = (keyW + halfStar.leftEdge[nw]) - halfTilde.rightEdge[ne];
        float compactNeighborGap = (keyW + compactStar.leftEdge[nw]) - compactTilde.rightEdge[ne];
        assertTrue("Spread continuum must widen neighbor gap monotonically",
            legacyNeighborGap < defaultNeighborGap
                && defaultNeighborGap < halfNeighborGap
                && halfNeighborGap < compactNeighborGap);

        // At spread <= 0.50, intra-key center distance strictly beats inter-key neighbor center distance
        float halfIntraDist = Math.abs(keyW * 0.5f - halfTilde.x[ne]);
        float halfInterDist = (keyW + halfStar.x[nw]) - halfTilde.x[ne];
        assertTrue("At spread=0.50, own-key distance (" + halfIntraDist
            + ") must be smaller than neighbor corner distance (" + halfInterDist + ")",
            halfIntraDist < halfInterDist);
        assertEquals("Even spread=0.0 must keep the unified row baseline",
            legacyTilde.topEdge[nw], compactTilde.topEdge[nw], 1e-3f);
    }

    @Test
    public void crowdedFiveWayKeyKeepsTopAndBottomEdgeAlignedWithoutCollision() {
        float keyW = 58f * DENSITY;
        float keyH = 44f * DENSITY;
        // Backspace key from real layout: NW=C-W, UP=DEL, NE=A-D, SW=C-U, SE=C-K
        String[] bksp = labels("C-W", "⌦", "A-D", "C-U", "C-K");

        Result res = new Result();
        ExtraKeySubLabelLayout.compute(keyW, keyH, DENSITY, MIN_SP_PX, MAX_SP_PX,
            bksp, null, null, PROPORTIONAL_METRICS, Spec.DEFAULT, res);

        int nw = ExtraKeyDirection.NORTH_WEST.ordinal();
        int up = ExtraKeyDirection.UP.ordinal();
        int ne = ExtraKeyDirection.NORTH_EAST.ordinal();
        int sw = ExtraKeyDirection.SOUTH_WEST.ordinal();
        int se = ExtraKeyDirection.SOUTH_EAST.ordinal();

        // Crowded 5-way keys stay flush on basePadX so NW/SW and NE/SE stay razor-aligned
        assertEquals(HorizontalAlign.LEFT, res.align[nw]);
        assertEquals(HorizontalAlign.LEFT, res.align[sw]);
        assertEquals(HorizontalAlign.RIGHT, res.align[ne]);
        assertEquals(HorizontalAlign.RIGHT, res.align[se]);
        assertEquals(res.leftEdge[nw], res.leftEdge[sw], 1e-3f);
        assertEquals(res.rightEdge[ne], res.rightEdge[se], 1e-3f);

        // No overlap among NW, UP, NE and SW, SE
        assertTrue("NW must clear UP", res.rightEdge[nw] < res.leftEdge[up]);
        assertTrue("UP must clear NE", res.rightEdge[up] < res.leftEdge[ne]);
        assertTrue("SW must clear SE", res.rightEdge[sw] < res.leftEdge[se]);
        assertTrue("Top row must clear bottom row", res.bottomEdge[nw] < res.topEdge[sw]);
    }

    @Test
    public void threeWideTopLabelsDoNotOverlap() {
        float keyW = 52f * DENSITY;
        float keyH = 40f * DENSITY;
        String[] wideTop = labels("HOME", "PGUP", "END", "C-←", "C-→");

        Result res = new Result();
        ExtraKeySubLabelLayout.compute(keyW, keyH, DENSITY, MIN_SP_PX, MAX_SP_PX,
            wideTop, null, null, PROPORTIONAL_METRICS, Spec.DEFAULT, res);

        int nw = ExtraKeyDirection.NORTH_WEST.ordinal();
        int up = ExtraKeyDirection.UP.ordinal();
        int ne = ExtraKeyDirection.NORTH_EAST.ordinal();
        assertTrue("Wide NW must clear UP (nw.right=" + res.rightEdge[nw] + ", up.left=" + res.leftEdge[up] + ")",
            res.rightEdge[nw] < res.leftEdge[up]);
        assertTrue("Wide UP must clear NE (up.right=" + res.rightEdge[up] + ", ne.left=" + res.leftEdge[ne] + ")",
            res.rightEdge[up] < res.leftEdge[ne]);
    }

    @Test
    public void wideLabelsOnCornerOnlyKeyRelaxOutwardWithoutClippingOrOverlap() {
        float keyW = 58f * DENSITY;
        float keyH = 44f * DENSITY;
        float basePadX = Math.max(3f * DENSITY, keyW * Spec.DEFAULT.basePadXRatio);
        // Arrow-style key with wide labels and no UP
        String[] leftKey = labels("HOME", null, "PGUP", "C-←", "END");

        Result res = new Result();
        ExtraKeySubLabelLayout.compute(keyW, keyH, DENSITY, MIN_SP_PX, MAX_SP_PX,
            leftKey, null, null, PROPORTIONAL_METRICS, Spec.DEFAULT, res);

        int nw = ExtraKeyDirection.NORTH_WEST.ordinal();
        int ne = ExtraKeyDirection.NORTH_EAST.ordinal();
        int sw = ExtraKeyDirection.SOUTH_WEST.ordinal();
        int se = ExtraKeyDirection.SOUTH_EAST.ordinal();

        assertTrue("NW must not clip left margin", res.leftEdge[nw] >= basePadX - 1e-3f);
        assertTrue("NE must not clip right margin", res.rightEdge[ne] <= keyW - basePadX + 1e-3f);
        assertTrue("NW must clear NE", res.rightEdge[nw] < res.leftEdge[ne]);
        assertTrue("SW must not clip left margin", res.leftEdge[sw] >= basePadX - 1e-3f);
        assertTrue("SE must not clip right margin", res.rightEdge[se] <= keyW - basePadX + 1e-3f);
        assertTrue("SW must clear SE", res.rightEdge[sw] < res.leftEdge[se]);
    }

    @Test
    public void triangleKeyPullsNarrowBottomCornersInWhileKeepingUpBaselineStable() {
        float keyW = 58f * DENSITY;
        float keyH = 44f * DENSITY;
        String[] slash = labels(null, "|", null, "&", "\\");
        String[] quote = labels(null, "'", null, "_", "+");
        String[] esc = labels(null, "C-C", null, "C-Z", "C-L");

        Result rSlash = new Result();
        Result rQuote = new Result();
        Result rEsc = new Result();
        ExtraKeySubLabelLayout.compute(keyW, keyH, DENSITY, MIN_SP_PX, MAX_SP_PX,
            slash, null, null, PROPORTIONAL_METRICS, Spec.DEFAULT, rSlash);
        ExtraKeySubLabelLayout.compute(keyW, keyH, DENSITY, MIN_SP_PX, MAX_SP_PX,
            quote, null, null, PROPORTIONAL_METRICS, Spec.DEFAULT, rQuote);
        ExtraKeySubLabelLayout.compute(keyW, keyH, DENSITY, MIN_SP_PX, MAX_SP_PX,
            esc, null, null, PROPORTIONAL_METRICS, Spec.DEFAULT, rEsc);

        int up = ExtraKeyDirection.UP.ordinal();
        int sw = ExtraKeyDirection.SOUTH_WEST.ordinal();
        int se = ExtraKeyDirection.SOUTH_EAST.ordinal();

        // All UP labels share the exact same top baseline across the row
        assertEquals(rSlash.y[up], rQuote.y[up], 1e-3f);
        assertEquals(rSlash.y[up], rEsc.y[up], 1e-3f);

        // Narrow bottom corners pull symmetrically toward center
        assertEquals(keyW, rSlash.x[sw] + rSlash.x[se], 1e-3f);
        assertEquals(keyW, rQuote.x[sw] + rQuote.x[se], 1e-3f);
        assertTrue(rSlash.rightEdge[sw] < rSlash.leftEdge[se]);
        assertTrue(rEsc.rightEdge[sw] < rEsc.leftEdge[se]);

        // Disabling insetTriangleBottomCorners keeps bottom corners flush on UP keys
        Spec cornerOnlySpec = new Spec(0.06f, 0.05f, 0.1425f, true, false);
        Result rSlashCornerOnly = new Result();
        ExtraKeySubLabelLayout.compute(keyW, keyH, DENSITY, MIN_SP_PX, MAX_SP_PX,
            slash, null, null, PROPORTIONAL_METRICS, cornerOnlySpec, rSlashCornerOnly);
        assertEquals(HorizontalAlign.LEFT, rSlashCornerOnly.align[sw]);
        assertEquals(HorizontalAlign.RIGHT, rSlashCornerOnly.align[se]);
    }

    @Test
    public void verticalInsetClampsSafelyAcrossCompactAndTallToolbarHeights() {
        float keyW = 52f * DENSITY;
        String[] fourCorners = labels("!", null, "@", "?", "%");
        int nw = ExtraKeyDirection.NORTH_WEST.ordinal();
        int sw = ExtraKeyDirection.SOUTH_WEST.ordinal();

        for (float heightDp : new float[]{28f, 34f, 37.5f, 44f, 54f}) {
            float keyH = heightDp * DENSITY;
            Result res = new Result();
            ExtraKeySubLabelLayout.compute(keyW, keyH, DENSITY, MIN_SP_PX, MAX_SP_PX,
                fourCorners, null, null, PROPORTIONAL_METRICS, Spec.DEFAULT, res);

            assertTrue("NW must stay inside top bound at height " + heightDp, res.topEdge[nw] >= 0f);
            assertTrue("SW must stay inside bottom bound at height " + heightDp, res.bottomEdge[sw] <= keyH);
            float middleGap = res.topEdge[sw] - res.bottomEdge[nw];
            assertTrue("Middle band must remain open for center label at height " + heightDp
                + " (gap=" + middleGap + ")", middleGap >= 4f * DENSITY);
        }
    }

    @Test
    public void enlargedTargetedDirectionScalesUpWithoutBreakingBounds() {
        float keyW = 58f * DENSITY;
        float keyH = 44f * DENSITY;
        String[] fourCorners = labels("!", null, "@", "?", "%");
        boolean[] enlarged = new boolean[ExtraKeyDirection.values().length];
        int ne = ExtraKeyDirection.NORTH_EAST.ordinal();
        enlarged[ne] = true;

        Result normal = new Result();
        Result targeted = new Result();
        ExtraKeySubLabelLayout.compute(keyW, keyH, DENSITY, MIN_SP_PX, MAX_SP_PX,
            fourCorners, null, null, PROPORTIONAL_METRICS, Spec.DEFAULT, normal);
        ExtraKeySubLabelLayout.compute(keyW, keyH, DENSITY, MIN_SP_PX, MAX_SP_PX,
            fourCorners, enlarged, enlarged, PROPORTIONAL_METRICS, Spec.DEFAULT, targeted);

        assertTrue(targeted.textSizePx[ne] > normal.textSizePx[ne]);
        assertTrue(targeted.rightEdge[ne] <= keyW);
        assertFalse(targeted.visible[ExtraKeyDirection.UP.ordinal()]);
    }
}
