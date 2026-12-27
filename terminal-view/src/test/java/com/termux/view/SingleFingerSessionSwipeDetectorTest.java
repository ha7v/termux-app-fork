package com.termux.view;

import static com.termux.view.SingleFingerSessionSwipeDetector.MoveEvent.JUST_ARMED_SESSION_SWITCH;
import static com.termux.view.SingleFingerSessionSwipeDetector.MoveEvent.NONE;
import static com.termux.view.SingleFingerSessionSwipeDetector.ReleaseAction.SPRING_BACK;
import static com.termux.view.SingleFingerSessionSwipeDetector.ReleaseAction.SWITCH_NEXT_SESSION;
import static com.termux.view.SingleFingerSessionSwipeDetector.ReleaseAction.SWITCH_PREV_SESSION;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class SingleFingerSessionSwipeDetectorTest {

    private static final int POINTER = 3;
    private static final int WIDTH = 400;

    private static SingleFingerSessionSwipeDetector down() {
        SingleFingerSessionSwipeDetector detector = SingleFingerSessionSwipeDetector.fromDisplayMetrics(1f, 8f, 450L);
        detector.onDown(true, POINTER, 100L, 0f, 0f);
        return detector;
    }

    @Test
    public void pendingLiftCanCaptureAndSwitchWithOrWithoutAnEarlierMove() {
        for (int sign : new int[]{-1, 1}) {
            SingleFingerSessionSwipeDetector d = down();
            assertEquals(sign < 0 ? SWITCH_NEXT_SESSION : SWITCH_PREV_SESSION,
                d.onUp(POINTER, 116L, sign * 48f, 2f, sign * 400f, WIDTH));
            assertTrue(d.consumedCurrentGesture());
            assertFalse(d.isActive());

            d = down();
            d.onPendingMove(POINTER, 116L, sign * 12f, 4f, WIDTH);
            assertFalse(d.isCaptured());
            assertEquals(sign < 0 ? SWITCH_NEXT_SESSION : SWITCH_PREV_SESSION,
                d.onUp(POINTER, 300L, sign * 56f, 6f, 0f, WIDTH));
            assertTrue(d.consumedCurrentGesture());

            d = down();
            assertEquals(SPRING_BACK, d.onUp(POINTER, 220L, sign * 48f, 0f, sign * 399f, WIDTH));
            assertTrue(d.consumedCurrentGesture());
        }
    }

    @Test
    public void pendingLiftRespectsTheActivePointerHoldDeadlineAndCaptureCone() {
        SingleFingerSessionSwipeDetector d = down();
        assertEquals(SPRING_BACK, d.onUp(7, 116L, 80f, 0f, 900f, WIDTH));
        assertFalse(d.consumedCurrentGesture());
        d = down();
        assertEquals(SPRING_BACK, d.onUp(POINTER, 550L, 80f, 0f, 900f, WIDTH));
        assertFalse(d.consumedCurrentGesture());
        d = down();
        assertEquals(SPRING_BACK, d.onUp(POINTER, 116L, 80f, 40f, 900f, WIDTH));
        assertFalse(d.consumedCurrentGesture());
    }

    @Test
    public void shortHorizontalLiftConsumesOnlyAtOrBeyondRadialTouchSlop() {
        SingleFingerSessionSwipeDetector d = down();
        assertEquals(SPRING_BACK, d.onUp(POINTER, 116L, 7f, 3f, 600f, WIDTH));
        assertFalse(d.consumedCurrentGesture());
        d = down();
        assertEquals(SPRING_BACK, d.onUp(POINTER, 116L, 8f, 0f, 600f, WIDTH));
        assertTrue(d.consumedCurrentGesture());
        d = down();
        assertEquals(SPRING_BACK, d.onUp(POINTER, 116L, -7.5f, 3f, -600f, WIDTH));
        assertTrue(d.consumedCurrentGesture());
        assertTrue(d.shouldSuppressVerticalScroll());
        d = down();
        d.onPendingMove(POINTER, 116L, 12f, 4f, WIDTH);
        assertEquals(SPRING_BACK, d.onUp(POINTER, 132L, 15f, 5f, 600f, WIDTH));
        assertTrue(d.consumedCurrentGesture());
        d = down();
        d.onPendingMove(POINTER, 116L, 12f, 4f, WIDTH);
        assertEquals(SPRING_BACK, d.onUp(POINTER, 132L, 12f, 6f, 600f, WIDTH));
        assertFalse(d.consumedCurrentGesture());
    }

    @Test
    public void onlyFlicksPastBothDistanceAndVelocityThresholdsSwitch() {
        for (int sign : new int[]{-1, 1}) {
            SingleFingerSessionSwipeDetector d = down();
            assertEquals(NONE, d.onPendingMove(POINTER, 115L, sign * 40f, 2f, WIDTH));
            assertEquals(SPRING_BACK, d.onUp(POINTER, 160L, sign * 47.9f, 2f, sign * 1500f, WIDTH));
            assertTrue(d.consumedCurrentGesture());

            d = down();
            d.onPendingMove(POINTER, 115L, sign * 48f, 0f, WIDTH);
            assertEquals(SPRING_BACK, d.onUp(POINTER, 160L, sign * 55f, 0f, sign * 399f, WIDTH));

            d = down();
            assertEquals(NONE, d.onPendingMove(POINTER, 115L, sign * 20f, 0f, WIDTH));
            assertEquals(sign < 0 ? SWITCH_NEXT_SESSION : SWITCH_PREV_SESSION,
                d.onUp(POINTER, 160L, sign * 48f, 0f, sign * 400f, WIDTH));
        }
    }

    @Test
    public void thumbArcSuppressesJitterBeforeCaptureAndRelaxesAngleAfterCapture() {
        SingleFingerSessionSwipeDetector d = down();
        assertFalse(d.shouldSuppressVerticalScroll());
        assertEquals(NONE, d.onPendingMove(POINTER, 116L, 12f, 4f, WIDTH));
        assertTrue(d.shouldSuppressVerticalScroll());
        assertFalse(d.isCaptured());
        assertFalse(d.consumedCurrentGesture());

        // About 20 degrees at capture, curving past the initial cone towards 31 degrees.
        assertEquals(NONE, d.onPendingMove(POINTER, 132L, 16f, 6f, WIDTH));
        assertTrue(d.isCaptured());
        assertTrue(d.consumedCurrentGesture());
        assertEquals(0f, d.computeEdgePullFraction(), 0f);
        assertEquals(JUST_ARMED_SESSION_SWITCH, d.onCapturedMove(POINTER, 56f, 34f, WIDTH));
        assertEquals(SWITCH_PREV_SESSION, d.onUp(POINTER, 160L, 60f, 38f, 0f, WIDTH));

        d = down();
        d.onPendingMove(POINTER, 116L, 24f, 0f, WIDTH);
        assertEquals(NONE, d.onCapturedMove(POINTER, 60f, 40f, WIDTH)); // Exact release boundary.
        assertEquals(SPRING_BACK, d.onUp(POINTER, 160L, 60f, 40f, 900f, WIDTH));
    }

    @Test
    public void verticalAndDiagonalStartsStayWithScrollDespiteLaterSidewaysDrift() {
        for (float dx : new float[]{0f, 10f, -10f, 20f}) {
            SingleFingerSessionSwipeDetector d = down();
            d.onPendingMove(POINTER, 110L, 0f, 2f, WIDTH);
            assertFalse(d.shouldSuppressVerticalScroll());
            d.onPendingMove(POINTER, 120L, dx, 10f, WIDTH);
            assertFalse(d.isActive());
            assertFalse(d.shouldSuppressVerticalScroll());
            assertEquals(NONE, d.onPendingMove(POINTER, 130L, 180f, 12f, WIDTH));
            assertEquals(SPRING_BACK, d.onUp(POINTER, 160L, 220f, 12f, 1000f, WIDTH));
            assertFalse(d.consumedCurrentGesture());
        }
        SingleFingerSessionSwipeDetector d = down();
        d.onPendingMove(POINTER, 105L, 8f, 1f, WIDTH);
        assertTrue(d.shouldSuppressVerticalScroll());
        d.onPendingMove(POINTER, 110L, 8f, 8f, WIDTH);
        assertFalse(d.shouldSuppressVerticalScroll());
        assertTrue(d.isActive());
    }

    @Test
    public void detentTicksOnceAndRearmsOnlyAfterDeliberateRetreat() {
        SingleFingerSessionSwipeDetector d = down();
        assertEquals(NONE, d.onPendingMove(POINTER, 120L, -55f, 0f, WIDTH));
        assertEquals(JUST_ARMED_SESSION_SWITCH, d.onCapturedMove(POINTER, -56f, 0f, WIDTH));
        assertEquals(NONE, d.onCapturedMove(POINTER, -80f, 0f, WIDTH));
        assertEquals(NONE, d.onCapturedMove(POINTER, -44f, 0f, WIDTH));
        assertEquals(NONE, d.onCapturedMove(POINTER, -56f, 0f, WIDTH));
        assertEquals(SWITCH_NEXT_SESSION, d.onUp(POINTER, 160L, -56f * 0.78f, 0f, 0f, WIDTH));

        d = down();
        assertEquals(JUST_ARMED_SESSION_SWITCH, d.onPendingMove(POINTER, 120L, 80f, 0f, WIDTH));
        assertEquals(SPRING_BACK, d.onUp(POINTER, 160L, 43.6f, 0f, 0f, WIDTH));

        d = down();
        assertEquals(JUST_ARMED_SESSION_SWITCH, d.onPendingMove(POINTER, 120L, 56f, 0f, WIDTH));
        assertEquals(NONE, d.onCapturedMove(POINTER, 43f, 0f, WIDTH));
        assertEquals(NONE, d.onCapturedMove(POINTER, 50f, 0f, WIDTH));
        assertEquals(JUST_ARMED_SESSION_SWITCH, d.onCapturedMove(POINTER, 56f, 0f, WIDTH));
        assertEquals(SWITCH_PREV_SESSION, d.onUp(POINTER, 160L, 52f, 0f, 0f, WIDTH));
    }

    @Test
    public void reversalAcrossOriginOrOppositeFlingCancelsInEitherDirection() {
        for (int sign : new int[]{-1, 1}) {
            SingleFingerSessionSwipeDetector d = down();
            d.onPendingMove(POINTER, 110L, sign * 12f, 0f, WIDTH);
            assertEquals(NONE, d.onPendingMove(POINTER, 120L, -sign * 90f, 0f, WIDTH));
            assertEquals(SPRING_BACK, d.onUp(POINTER, 160L, -sign * 90f, 0f, -sign * 800f, WIDTH));

            d = down();
            d.onPendingMove(POINTER, 120L, sign * 90f, 0f, WIDTH);
            assertEquals(NONE, d.onCapturedMove(POINTER, -sign * 70f, 0f, WIDTH));
            assertEquals(SPRING_BACK, d.onUp(POINTER, 160L, sign * 70f, 0f, sign * 800f, WIDTH));

            d = down();
            d.onPendingMove(POINTER, 120L, sign * 90f, 0f, WIDTH);
            assertEquals(SPRING_BACK, d.onUp(POINTER, 160L, sign * 70f, 0f, -sign * 401f, WIDTH));
        }
    }

    @Test
    public void drawerSelectionAndInvalidDownNeverClaimOrSuppress() {
        SingleFingerSessionSwipeDetector d = down();
        d.onDown(false, POINTER, 100L, 23f, 10f);
        assertFalse(d.isActive());
        assertEquals(NONE, d.onPendingMove(POINTER, 110L, 120f, 10f, WIDTH));
        assertEquals(SPRING_BACK, d.onUp(POINTER, 160L, 120f, 10f, 800f, WIDTH));
        for (float x : new float[]{Float.NaN, Float.POSITIVE_INFINITY}) {
            d.onDown(true, POINTER, 100L, x, 10f);
            assertFalse(d.isActive());
            assertEquals(NONE, d.onPendingMove(POINTER, 110L, 120f, 10f, WIDTH));
            assertFalse(d.shouldSuppressVerticalScroll());
            assertEquals(SPRING_BACK, d.onUp(POINTER, 160L, 120f, 10f, 800f, WIDTH));
        }
        d.onDown(false, POINTER, 100L, 200f, 10f);
        assertFalse(d.isActive());
        d.onDown(true, POINTER, 100L, 200f, Float.NaN);
        assertFalse(d.isActive());
    }

    @Test
    public void holdTimeoutOrSecondFingerBlocksPendingAndReleasesCapturedStretch() {
        SingleFingerSessionSwipeDetector d = down();
        d.onPendingMove(POINTER, 549L, 12f, 0f, WIDTH);
        assertTrue(d.shouldSuppressVerticalScroll());
        assertEquals(NONE, d.onPendingMove(POINTER, 550L, 100f, 0f, WIDTH));
        assertFalse(d.isActive());
        assertFalse(d.shouldSuppressVerticalScroll());
        assertEquals(SPRING_BACK, d.onUp(POINTER, 560L, 100f, 0f, 500f, WIDTH));

        for (boolean hold : new boolean[]{false, true}) {
            for (boolean captured : new boolean[]{false, true}) {
                d = down();
                d.onPendingMove(POINTER, 120L, captured ? 70f : 12f, 0f, WIDTH);
                if (hold) d.onHoldTriggered();
                else d.onSecondaryPointerDown();
                assertFalse(d.isActive());
                assertEquals(0f, d.computeEdgePullFraction(), 0f);
                assertEquals(captured, d.shouldSuppressVerticalScroll());
                assertEquals(SPRING_BACK, d.onUp(POINTER, 160L, 100f, 0f, 800f, WIDTH));
                assertEquals(captured, d.consumedCurrentGesture());
            }
        }
    }

    @Test
    public void ownershipSurvivesUpUntilDownOrExplicitReset() {
        SingleFingerSessionSwipeDetector d = down();
        assertEquals(POINTER, d.getActivePointerId());
        assertEquals(NONE, d.onPendingMove(7, 110L, 100f, 0f, WIDTH));
        assertFalse(d.isCaptured());
        d.onPendingMove(POINTER, 115L, 20f, 0f, WIDTH);
        assertEquals(NONE, d.onCapturedMove(7, 100f, 0f, WIDTH));
        assertEquals(SWITCH_PREV_SESSION, d.onUp(POINTER, 160L, 56f, 0f, 0f, WIDTH));
        assertFalse(d.isActive());
        assertEquals(-1, d.getActivePointerId());
        assertEquals(0f, d.computeEdgePullFraction(), 0f);
        assertTrue(d.consumedCurrentGesture());
        assertTrue(d.shouldSuppressVerticalScroll());
        d.onDown(true, POINTER, 200L, 10f, 10f);
        assertFalse(d.consumedCurrentGesture());
        assertFalse(d.shouldSuppressVerticalScroll());
        d.onPendingMove(POINTER, 220L, -60f, 10f, WIDTH);
        assertEquals(SPRING_BACK, d.onUp(7, 240L, -60f, 10f, -800f, WIDTH));
        assertTrue(d.consumedCurrentGesture());
        d.reset();
        assertFalse(d.consumedCurrentGesture());
        assertFalse(d.shouldSuppressVerticalScroll());
    }

    @Test
    public void densityAndLargeTouchSlopPreserveOrderedThresholds() {
        SingleFingerSessionSwipeDetector d = SingleFingerSessionSwipeDetector.fromDisplayMetrics(2f, 16f, 450L);
        d.onDown(true, POINTER, 100L, 0f, 0f);
        d.onPendingMove(POINTER, 110L, 31f, 0f, WIDTH);
        assertFalse(d.isCaptured());
        d.onPendingMove(POINTER, 120L, 32f, 0f, WIDTH);
        assertTrue(d.isCaptured());
        assertEquals(SWITCH_PREV_SESSION, d.onUp(POINTER, 160L, 96f, 0f, 800f, WIDTH));

        d = SingleFingerSessionSwipeDetector.fromDisplayMetrics(1f, 30f, 450L);
        d.onDown(true, POINTER, 100L, 0f, 0f);
        d.onPendingMove(POINTER, 110L, 44f, 0f, WIDTH);
        assertFalse(d.isCaptured());
        d.onPendingMove(POINTER, 120L, 45f, 0f, WIDTH);
        assertTrue(d.isCaptured());
        assertEquals(SPRING_BACK, d.onUp(POINTER, 160L, 60f, 0f, 900f, WIDTH));
        d.onDown(true, POINTER, 200L, 0f, 0f);
        assertEquals(NONE, d.onPendingMove(POINTER, 210L, 68f, 0f, WIDTH));
        assertEquals(JUST_ARMED_SESSION_SWITCH, d.onCapturedMove(POINTER, 69f, 0f, WIDTH));
    }

    @Test
    public void stretchIsSymmetricAndMonotoneThroughTheShoulderAndOvertravel() {
        SingleFingerSessionSwipeDetector right = down(), left = down();
        right.onPendingMove(POINTER, 116L, 16f, 0f, WIDTH);
        left.onPendingMove(POINTER, 116L, -16f, 0f, WIDTH);
        float previous = 0f;
        for (int i = 1; i <= 3200; i++) {
            float dx = 16f + i * 0.25f;
            right.onCapturedMove(POINTER, dx, 0f, WIDTH);
            left.onCapturedMove(POINTER, -dx, 0f, WIDTH);
            float pull = right.computeEdgePullFraction();
            assertTrue(pull >= previous && pull < 0.52f);
            assertEquals(pull, -left.computeEdgePullFraction(), 0f);
            previous = pull;
        }
        assertEquals(SWITCH_NEXT_SESSION, left.onUp(POINTER, 160L, -816f, 0f, 0f, WIDTH));
        assertEquals(0f, SingleFingerSessionSwipeDetector.applyStretchCurve(0f, WIDTH), 0f);
        assertEquals(0f, SingleFingerSessionSwipeDetector.applyStretchCurve(Float.NaN, WIDTH), 0f);
        assertEquals(0f, SingleFingerSessionSwipeDetector.applyStretchCurve(50f, 0f), 0f);
        assertTrue(SingleFingerSessionSwipeDetector.applyStretchCurve(10f, WIDTH) < 0.006f);
        assertEquals(0.22f, SingleFingerSessionSwipeDetector.applyStretchCurve(70f, WIDTH), 1e-6f);
        assertEquals(0.44f, SingleFingerSessionSwipeDetector.applyStretchCurve(140f, WIDTH), 1e-6f);
        assertEquals(0.48f, SingleFingerSessionSwipeDetector.applyStretchCurve(280f, WIDTH), 1e-6f);
        right.onCapturedMove(POINTER, 79f, 0f, 0);
        assertEquals(0.22f, right.computeEdgePullFraction(), 1e-6f); // Half-ramp at fallback width 360.
    }
}
