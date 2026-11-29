package com.termux.app.terminal.io;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.termux.app.terminal.io.TerminalToolbarViewPager.HorizontalPagerSwipeGate;
import com.termux.app.terminal.io.TerminalToolbarViewPager.PageZeroSwipeController;
import com.termux.app.terminal.io.TerminalToolbarViewPager.PageZeroSwipeController.MoveEvent;
import com.termux.app.terminal.io.TerminalToolbarViewPager.PageZeroSwipeController.ReleaseAction;

import org.junit.Test;

/** Unit tests for {@link PageZeroSwipeController} and {@link HorizontalPagerSwipeGate}. */
public class TerminalToolbarViewPagerTest {

    private static final float TOUCH_SLOP = 8f;
    private static final float MIN_INTERCEPT = 28f;
    private static final float MIN_FLING_DIST = 25f;
    private static final float MIN_FLING_VEL = 400f;
    private static final float MIN_SESSION_DRAG_DIST = 56f;
    private static final long LONG_PRESS_TIMEOUT_MS = 400L;
    private static final int TOOLBAR_WIDTH = 400; // 55% = 220px, 38% = 152px

    private static PageZeroSwipeController controller() {
        return new PageZeroSwipeController(
            TOUCH_SLOP,
            MIN_INTERCEPT,
            MIN_FLING_DIST,
            MIN_FLING_VEL,
            MIN_SESSION_DRAG_DIST,
            LONG_PRESS_TIMEOUT_MS,
            TOOLBAR_WIDTH
        );
    }

    @Test
    public void quickRightFlingOnFirstPageSwitchesNextSession() {
        PageZeroSwipeController c = controller();
        c.onDown(true, 0, 100L, 40f, 20f);
        assertTrue(c.onCapture(130L, 30f));
        c.onCapturedMove(72f, 22f, TOOLBAR_WIDTH);
        assertEquals(ReleaseAction.SWITCH_NEXT_SESSION,
            c.onUp(0, 40f + MIN_FLING_DIST + 5f, 22f, MIN_FLING_VEL + 100f, TOOLBAR_WIDTH));
    }

    @Test
    public void slowDeliberateRightDragOnFirstPageSwitchesWithoutFlingVelocity() {
        PageZeroSwipeController c = controller();
        c.onDown(true, 0, 100L, 40f, 20f);
        assertTrue(c.onCapture(150L, 30f));
        c.onCapturedMove(40f + MIN_SESSION_DRAG_DIST + 4f, 24f, TOOLBAR_WIDTH);
        assertEquals(ReleaseAction.SWITCH_NEXT_SESSION,
            c.onUp(0, 40f + MIN_SESSION_DRAG_DIST + 4f, 24f, 0f, TOOLBAR_WIDTH));
    }

    @Test
    public void quickLeftFlingBeforeBreakawaySwitchesPreviousSession() {
        PageZeroSwipeController c = controller();
        c.onDown(true, 0, 100L, 300f, 20f);
        assertTrue(c.onCapture(125L, 30f));
        c.onCapturedMove(240f, 22f, TOOLBAR_WIDTH); // -60px (< 55% = 220px)
        assertFalse(c.isDetachedLeft());
        assertTrue(c.computeEdgePullFraction() < 0f);
        assertEquals(ReleaseAction.SWITCH_PREV_SESSION,
            c.onUp(0, 240f, 22f, -(MIN_FLING_VEL + 400f), TOOLBAR_WIDTH));
    }

    @Test
    public void slowDeliberateLeftDragBeforeBreakawaySwitchesPreviousSession() {
        PageZeroSwipeController c = controller();
        c.onDown(true, 0, 100L, 300f, 20f);
        assertTrue(c.onCapture(140L, 30f));
        // Pull left 140px (35% of 400px, well below 55% = 220px) and release at zero velocity
        assertEquals(MoveEvent.NONE, c.onCapturedMove(160f, 23f, TOOLBAR_WIDTH));
        assertFalse(c.isDetachedLeft());
        assertEquals(ReleaseAction.SWITCH_PREV_SESSION,
            c.onUp(0, 160f, 23f, 0f, TOOLBAR_WIDTH));
    }

    @Test
    public void tinySlowLeftOrRightPullBelowSessionThresholdSpringsBack() {
        // Left drag of 40px (< 56px) with zero velocity springs back
        PageZeroSwipeController left = controller();
        left.onDown(true, 0, 100L, 300f, 20f);
        assertTrue(left.onCapture(130L, MIN_INTERCEPT));
        left.onCapturedMove(260f, 20f, TOOLBAR_WIDTH);
        assertEquals(ReleaseAction.SPRING_BACK, left.onUp(0, 260f, 20f, 0f, TOOLBAR_WIDTH));

        // Right drag of 40px (< 56px) with zero velocity springs back
        PageZeroSwipeController right = controller();
        right.onDown(true, 0, 100L, 100f, 20f);
        assertTrue(right.onCapture(130L, MIN_INTERCEPT));
        right.onCapturedMove(140f, 20f, TOOLBAR_WIDTH);
        assertEquals(ReleaseAction.SPRING_BACK, right.onUp(0, 140f, 20f, 0f, TOOLBAR_WIDTH));
    }

    @Test
    public void leftAndRightPreBreakawayEdgeStretchPullsAreStrictlySymmetric() {
        for (float delta : new float[]{40f, 65f, 95f, 140f, 210f}) {
            PageZeroSwipeController right = controller();
            right.onDown(true, 0, 100L, 250f, 20f);
            assertTrue(right.onCapture(120L, MIN_INTERCEPT));
            assertEquals(MoveEvent.NONE, right.onCapturedMove(250f + delta, 20f, TOOLBAR_WIDTH));
            float rightPull = right.computeEdgePullFraction();

            PageZeroSwipeController left = controller();
            left.onDown(true, 0, 100L, 250f, 20f);
            assertTrue(left.onCapture(120L, MIN_INTERCEPT));
            assertEquals(MoveEvent.NONE, left.onCapturedMove(250f - delta, 20f, TOOLBAR_WIDTH));
            float leftPull = left.computeEdgePullFraction();

            assertTrue("Right pull must drive start EdgeEffect (> 0)", rightPull > 0f);
            assertTrue("Left pre-detent pull must drive end EdgeEffect (< 0)", leftPull < 0f);
            assertEquals("Left and right native EdgeEffect pulls must match", rightPull, -leftPull, 1e-6f);
            assertEquals("Pre-breakaway must keep scrollX at 0 (pure EdgeEffect stretch)",
                0, left.computeDetachedScrollX(0, 1f));
            assertEquals("Right pull must keep scrollX at 0 (pure EdgeEffect stretch)",
                0, right.computeDetachedScrollX(0, 1f));
        }
    }

    @Test
    public void stretchCurveHasGentleInitialToeSteepMidRampAndFlatShoulder() {
        float w = TOOLBAR_WIDTH;
        // Effective post-capture pulls across [0 .. 220px]
        float p0 = PageZeroSwipeController.applyStretchCurve(0f, w);
        float pToe1 = PageZeroSwipeController.applyStretchCurve(10f, w);
        float pToe2 = PageZeroSwipeController.applyStretchCurve(20f, w);
        float pMid1 = PageZeroSwipeController.applyStretchCurve(60f, w);
        float pMid2 = PageZeroSwipeController.applyStretchCurve(80f, w);
        float pShoulder1 = PageZeroSwipeController.applyStretchCurve(130f, w);
        float pShoulder2 = PageZeroSwipeController.applyStretchCurve(150f, w);
        float pDeep = PageZeroSwipeController.applyStretchCurve(240f, w);

        assertEquals(0f, p0, 0f);
        assertEquals(0f, PageZeroSwipeController.applyStretchCurve(Float.NaN, w), 0f);
        assertEquals(0f, PageZeroSwipeController.applyStretchCurve(50f, Float.NaN), 0f);
        assertEquals(0f, PageZeroSwipeController.applyStretchCurve(Float.POSITIVE_INFINITY, w), 0f);
        // Strictly monotonically increasing across the full domain
        assertTrue(pToe1 > p0);
        assertTrue(pToe2 > pToe1);
        assertTrue(pMid1 > pToe2);
        assertTrue(pMid2 > pMid1);
        assertTrue(pShoulder1 > pMid2);
        assertTrue(pShoulder2 > pShoulder1);
        assertTrue(pDeep > pShoulder2);

        // Initial toe must be drastically flatter than the old linear eff / width
        assertTrue("Initial 10px pull (" + pToe1 + ") must be far gentler than linear (" + (10f / w) + ")",
            pToe1 < (10f / w) * 0.25f);
        assertTrue("Initial 20px pull (" + pToe2 + ") must be far gentler than linear (" + (20f / w) + ")",
            pToe2 < (20f / w) * 0.35f);

        // S-curve slope comparison: mid-ramp slope >> toe slope AND mid-ramp slope >> shoulder slope
        float toeSlope = (pToe2 - pToe1) / 10f;
        float midSlope = (pMid2 - pMid1) / 20f;
        float shoulderSlope = (pShoulder2 - pShoulder1) / 20f;
        assertTrue("Mid-ramp slope (" + midSlope + ") must be much steeper than initial toe (" + toeSlope + ")",
            midSlope > toeSlope * 3.0f);
        assertTrue("Mid-ramp slope (" + midSlope + ") must be much steeper than upper shoulder (" + shoulderSlope + ")",
            midSlope > shoulderSlope * 3.0f);

        // Deep pull stays softly capped below the plateau + asymptotic tail ceiling
        float maxCeiling = TerminalToolbarViewPager.STRETCH_PLATEAU_PULL
            + TerminalToolbarViewPager.STRETCH_OVER_TAIL_PULL;
        assertTrue(pDeep < maxCeiling);
    }

    @Test
    public void fastLeftFlickAtFortyFivePercentDoesNotOpenTextInputAndSwitchesPrevSession() {
        PageZeroSwipeController c = controller();
        c.onDown(true, 0, 100L, 350f, 20f);
        assertTrue(c.onCapture(120L, MIN_INTERCEPT));
        // Pull left by 180px (45% of 400px, < 55% breakaway = 220px) with fast velocity (-1800px/s)
        assertEquals(MoveEvent.NONE, c.onCapturedMove(170f, 20f, TOOLBAR_WIDTH));
        assertFalse(c.isDetachedLeft());
        assertTrue(c.computeEdgePullFraction() < 0f);
        assertEquals(ReleaseAction.SWITCH_PREV_SESSION, c.onUp(0, 170f, 20f, -1800f, TOOLBAR_WIDTH));
    }

    @Test
    public void leftPullPastFiftyFivePercentReleasesStretchDetachesAndOpensTextInput() {
        PageZeroSwipeController c = controller();
        c.onDown(true, 0, 100L, 360f, 20f);
        assertTrue(c.onCapture(120L, MIN_INTERCEPT));

        // Pre-breakaway at -210px (52.5% < 55% = 220px): pure native EdgeEffect stretch, scrollX stays 0
        assertEquals(MoveEvent.NONE, c.onCapturedMove(150f, 20f, TOOLBAR_WIDTH));
        assertTrue(c.computeEdgePullFraction() < 0f);
        assertEquals(0, c.computeDetachedScrollX(0, 1f));

        // Cross 55% threshold at -225px (>= 220px)
        assertEquals(MoveEvent.JUST_DETACHED_LEFT, c.onCapturedMove(135f, 20f, TOOLBAR_WIDTH));
        assertTrue(c.isDetachedLeft());
        assertEquals("Edge pull zeroes on detach so native EdgeEffect springs back",
            0f, c.computeEdgePullFraction(), 0f);

        // At catchUpFraction = 0f, scrollX starts cleanly at 0 (no jump!)
        assertEquals(0, c.computeDetachedScrollX(0, 0f));

        // Halfway through catch-up animation, scrollX is strictly between 0 and 225px
        int midCatchUp = c.computeDetachedScrollX(0, 0.5f);
        assertTrue(midCatchUp > 0 && midCatchUp < 225);

        // At catchUpFraction = 1f, scrollX matches live 1:1 finger displacement (225px)
        assertEquals(225, c.computeDetachedScrollX(0, 1f));

        // Releasing opens page 1 (text input) even with zero velocity
        assertEquals(ReleaseAction.OPEN_TEXT_INPUT, c.onUp(0, 135f, 20f, 0f, TOOLBAR_WIDTH));
    }

    @Test
    public void reattachingAfterBreakawayCancelsCleanlyWithoutSwitchingPrevSession() {
        // 1) Drag past 55% (>= 220px), then retreat back within 38% hysteresis (<= 152px)
        PageZeroSwipeController c = controller();
        c.onDown(true, 0, 100L, 360f, 20f);
        assertTrue(c.onCapture(120L, MIN_INTERCEPT));
        assertEquals(MoveEvent.JUST_DETACHED_LEFT, c.onCapturedMove(130f, 20f, TOOLBAR_WIDTH)); // -230px
        // Retreating slightly to -170px (> 152px) stays detached
        assertEquals(MoveEvent.NONE, c.onCapturedMove(190f, 20f, TOOLBAR_WIDTH));
        assertTrue(c.isDetachedLeft());
        // Retreating back to -120px (<= 152px, still > 56px session drag dist!) re-attaches
        assertEquals(MoveEvent.JUST_REATTACHED, c.onCapturedMove(240f, 20f, TOOLBAR_WIDTH));
        assertFalse(c.isDetachedLeft());
        // Must cancel cleanly with SPRING_BACK — must NOT surprise-fire SWITCH_PREV_SESSION
        assertEquals(ReleaseAction.SPRING_BACK, c.onUp(0, 240f, 20f, 0f, TOOLBAR_WIDTH));

        // 2) Sharp rightward abort fling after detaching springs back instead of opening page 1
        PageZeroSwipeController abortFling = controller();
        abortFling.onDown(true, 0, 100L, 360f, 20f);
        assertTrue(abortFling.onCapture(120L, MIN_INTERCEPT));
        assertEquals(MoveEvent.JUST_DETACHED_LEFT, abortFling.onCapturedMove(125f, 20f, TOOLBAR_WIDTH));
        assertEquals(ReleaseAction.SPRING_BACK,
            abortFling.onUp(0, 130f, 20f, MIN_FLING_VEL + 200f, TOOLBAR_WIDTH));
    }

    @Test
    public void reattachingThenPullingLeftAgainPastBreakawayStillOpensTextInput() {
        PageZeroSwipeController c = controller();
        c.onDown(true, 0, 100L, 360f, 20f);
        assertTrue(c.onCapture(120L, MIN_INTERCEPT));
        assertEquals(MoveEvent.JUST_DETACHED_LEFT, c.onCapturedMove(130f, 20f, TOOLBAR_WIDTH));
        assertEquals(MoveEvent.JUST_REATTACHED, c.onCapturedMove(240f, 20f, TOOLBAR_WIDTH));
        assertEquals(MoveEvent.JUST_DETACHED_LEFT, c.onCapturedMove(125f, 20f, TOOLBAR_WIDTH));
        assertEquals(ReleaseAction.OPEN_TEXT_INPUT, c.onUp(0, 125f, 20f, 0f, TOOLBAR_WIDTH));
    }

    @Test
    public void rightSwipeStartingFromTextInputPageDoesNotTriggerSessionSwitch() {
        PageZeroSwipeController c = controller();
        c.onDown(false, 0, 100L, 200f, 20f);
        assertFalse(c.onCapture(130L, 30f));
        assertEquals(ReleaseAction.SPRING_BACK, c.onUp(0, 300f, 20f, 800f, TOOLBAR_WIDTH));
    }

    @Test
    public void buttonTapOrUninterceptedSwipeDoesNotTrigger() {
        PageZeroSwipeController c = controller();
        c.onDown(true, 0, 100L, 40f, 20f);
        assertEquals(ReleaseAction.SPRING_BACK, c.onUp(0, 110f, -30f, 600f, TOOLBAR_WIDTH));
    }

    @Test
    public void slipAfterLongPressRepeatOrLockDoesNotCapture() {
        PageZeroSwipeController c = controller();
        c.onDown(true, 0, 100L, 40f, 20f);
        assertFalse(c.onCapture(100L + LONG_PRESS_TIMEOUT_MS, 30f));
        assertFalse(c.isEligible());
        assertEquals(ReleaseAction.SPRING_BACK, c.onUp(0, 120f, 20f, 800f, TOOLBAR_WIDTH));
    }

    @Test
    public void directionReversalOrOppositeAbortFlingCancelsSessionSwitchSymmetrically() {
        // Drag left then reverse right -> no next-session switch
        PageZeroSwipeController leftThenRight = controller();
        leftThenRight.onDown(true, 0, 100L, 150f, 20f);
        leftThenRight.onPreCaptureMove(135f); // dx = -15 < -TOUCH_SLOP
        assertTrue(leftThenRight.onCapture(130L, 30f));
        assertEquals(ReleaseAction.SPRING_BACK, leftThenRight.onUp(0, 230f, 20f, 900f, TOOLBAR_WIDTH));

        // Drag right then reverse left -> no prev-session switch
        PageZeroSwipeController rightThenLeft = controller();
        rightThenLeft.onDown(true, 0, 100L, 250f, 20f);
        rightThenLeft.onPreCaptureMove(265f); // dx = +15 > TOUCH_SLOP
        assertTrue(rightThenLeft.onCapture(130L, 30f));
        assertEquals(ReleaseAction.SPRING_BACK, rightThenLeft.onUp(0, 170f, 20f, -900f, TOOLBAR_WIDTH));

        // Drag left 90px then abort-fling sharply right -> spring back
        PageZeroSwipeController abortLeft = controller();
        abortLeft.onDown(true, 0, 100L, 250f, 20f);
        assertTrue(abortLeft.onCapture(125L, 30f));
        abortLeft.onCapturedMove(160f, 20f, TOOLBAR_WIDTH);
        assertEquals(ReleaseAction.SPRING_BACK,
            abortLeft.onUp(0, 175f, 20f, MIN_FLING_VEL + 200f, TOOLBAR_WIDTH));

        // Drag right 90px then abort-fling sharply left -> spring back
        PageZeroSwipeController abortRight = controller();
        abortRight.onDown(true, 0, 100L, 150f, 20f);
        assertTrue(abortRight.onCapture(125L, 30f));
        abortRight.onCapturedMove(240f, 20f, TOOLBAR_WIDTH);
        assertEquals(ReleaseAction.SPRING_BACK,
            abortRight.onUp(0, 225f, 20f, -(MIN_FLING_VEL + 200f), TOOLBAR_WIDTH));
    }

    @Test
    public void secondaryPointerOrResetSuppressesTriggerAndRecoversCleanly() {
        PageZeroSwipeController c = controller();
        c.onDown(true, 0, 100L, 40f, 20f);
        assertTrue(c.onCapture(120L, 30f));
        c.onSecondaryPointerDown();
        assertEquals(ReleaseAction.SPRING_BACK, c.onUp(0, 120f, 20f, 800f, TOOLBAR_WIDTH));

        c.onDown(true, 0, 500L, 40f, 20f);
        assertTrue(c.onCapture(530L, 30f));
        c.reset();
        assertEquals(ReleaseAction.SPRING_BACK, c.onUp(0, 120f, 20f, 800f, TOOLBAR_WIDTH));

        c.onDown(true, 0, 800L, 40f, 20f);
        assertTrue(c.onCapture(830L, 30f));
        assertEquals(ReleaseAction.SWITCH_NEXT_SESSION, c.onUp(0, 110f, 20f, 600f, TOOLBAR_WIDTH));
    }

    @Test
    public void diagonalMovementIsRejected() {
        PageZeroSwipeController c = controller();
        c.onDown(true, 0, 100L, 40f, 20f);
        assertTrue(c.onCapture(130L, 30f));
        // dx = 45, dy = 32 -> dx <= |dy| * 1.5
        assertEquals(ReleaseAction.SPRING_BACK, c.onUp(0, 85f, 52f, 700f, TOOLBAR_WIDTH));
    }

    // --- HorizontalPagerSwipeGate tests ---

    private static HorizontalPagerSwipeGate gate() {
        return new HorizontalPagerSwipeGate(28f, 12f, 2.5f);
    }

    @Test
    public void pagerGateBlocksAllFourDiagonalCornerSwipesEvenOverLongDistance() {
        float[][] diagonals = new float[][]{
            {-14f, -14f}, // NW
            {14f, -14f},  // NE
            {-14f, 14f},  // SW
            {14f, 14f}    // SE
        };
        for (float[] d : diagonals) {
            HorizontalPagerSwipeGate g = gate();
            g.onDown(true, 0, 100f, 100f);
            assertEquals(HorizontalPagerSwipeGate.Decision.BLOCK,
                g.onMove(0, 100f + d[0], 100f + d[1]));
            // Even if the finger keeps dragging horizontally afterwards, gate stays blocked.
            assertEquals(HorizontalPagerSwipeGate.Decision.BLOCK,
                g.onMove(0, 100f + Math.signum(d[0]) * 80f, 100f + d[1]));
        }
    }

    @Test
    public void pagerGateDefersShortHorizontalJitterAndAllowsDeliberateHorizontalSwipe() {
        HorizontalPagerSwipeGate g = gate();
        g.onDown(true, 0, 100f, 50f);
        // Short horizontal move (< 28px) does not prematurely hijack a corner swipe start
        assertEquals(HorizontalPagerSwipeGate.Decision.DEFER, g.onMove(0, 120f, 52f));
        // Deliberate horizontal right swipe (>= 28px and |dx| > 2.5 * |dy|) is allowed
        assertEquals(HorizontalPagerSwipeGate.Decision.ALLOW, g.onMove(0, 132f, 54f));

        // Deliberate horizontal left swipe (towards text-input page) is also allowed
        HorizontalPagerSwipeGate gLeft = gate();
        gLeft.onDown(true, 0, 200f, 50f);
        assertEquals(HorizontalPagerSwipeGate.Decision.DEFER, gLeft.onMove(0, 180f, 52f));
        assertEquals(HorizontalPagerSwipeGate.Decision.ALLOW, gLeft.onMove(0, 168f, 53f));
    }

    @Test
    public void pagerGateLocksOutAfterVerticalSwipeThenHorizontalDrift() {
        HorizontalPagerSwipeGate g = gate();
        g.onDown(true, 0, 100f, 50f);
        // User swipes straight UP first
        assertEquals(HorizontalPagerSwipeGate.Decision.BLOCK, g.onMove(0, 102f, 35f));
        // Later horizontal drift while holding popup must not trigger ViewPager
        assertEquals(HorizontalPagerSwipeGate.Decision.BLOCK, g.onMove(0, 180f, 35f));
    }

    @Test
    public void pagerGateIsTransparentOnTextInputPageAndBlocksOnMultiTouch() {
        HorizontalPagerSwipeGate page1 = gate();
        page1.onDown(false, 0, 100f, 50f);
        assertEquals(HorizontalPagerSwipeGate.Decision.ALLOW, page1.onMove(0, 105f, 50f));

        HorizontalPagerSwipeGate multi = gate();
        multi.onDown(true, 0, 100f, 50f);
        assertEquals(HorizontalPagerSwipeGate.Decision.ALLOW, multi.onMove(0, 140f, 50f));
        // Secondary pointer or long-press capture rejection overrides even an already-allowed gate:
        multi.onSecondaryPointerDown();
        assertTrue(multi.isBlocked());
        assertEquals(HorizontalPagerSwipeGate.Decision.BLOCK, multi.onMove(0, 160f, 50f));
    }
}
