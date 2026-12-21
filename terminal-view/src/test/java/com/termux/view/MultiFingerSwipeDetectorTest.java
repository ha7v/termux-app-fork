package com.termux.view;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Unit tests for {@link MultiFingerSwipeDetector} and two-finger swipe vs pinch arbitration. */
public class MultiFingerSwipeDetectorTest {

    private static final int FINGERS = 2;
    private static final float MIN_H = 30f;
    private static final float MAX_V = 18f;
    private static final float BASE_SPAN = 200f;

    private static MultiFingerSwipeDetector detector() {
        return new MultiFingerSwipeDetector(FINGERS, MIN_H, MAX_V);
    }

    /** Simulates two fingers going down with centroid (x, y) and inter-finger span {@link #BASE_SPAN}. */
    private static MultiFingerSwipeDetector ready(float x, float y) {
        MultiFingerSwipeDetector d = detector();
        d.onDown();
        d.onPointerCount(2, x, y, BASE_SPAN);
        return d;
    }

    @Test
    public void leftSwipeIsDetected() {
        MultiFingerSwipeDetector d = ready(100f, 100f);
        assertEquals(MultiFingerSwipeDetector.SWIPE_LEFT, d.onMove(2, 100f - MIN_H, 100f, BASE_SPAN));
        assertTrue(d.isSwipeLocked());
        assertFalse(d.isScaleLocked());
    }

    @Test
    public void rightSwipeIsDetected() {
        MultiFingerSwipeDetector d = ready(100f, 100f);
        assertEquals(MultiFingerSwipeDetector.SWIPE_RIGHT, d.onMove(2, 100f + MIN_H, 100f, BASE_SPAN));
        assertTrue(d.isSwipeLocked());
    }

    @Test
    public void swipeFiresOnlyOnceAndStaysSwipeLocked() {
        MultiFingerSwipeDetector d = ready(100f, 100f);
        assertEquals(MultiFingerSwipeDetector.SWIPE_LEFT, d.onMove(2, 40f, 100f, BASE_SPAN));
        assertEquals(MultiFingerSwipeDetector.SWIPE_NONE, d.onMove(2, 20f, 100f, BASE_SPAN * 1.4f));
        assertTrue(d.isSwipeLocked());
        assertFalse(d.isScaleLocked());
    }

    @Test
    public void naturalSpanDriftWithinToleranceAllowsHorizontalSwipe() {
        MultiFingerSwipeDetector d = ready(100f, 100f);
        // +20% span drift is within ±23% tolerance, so a horizontal translation still swipes.
        float driftedSpan = BASE_SPAN * 1.20f;
        assertEquals(MultiFingerSwipeDetector.SWIPE_RIGHT, d.onMove(2, 100f + MIN_H, 100f, driftedSpan));
        assertTrue(d.isSwipeLocked());
        assertFalse(d.isScaleLocked());
    }

    @Test
    public void symmetricPinchLocksBeforeRelativeThresholdAndStaysScaleDuringTranslation() {
        for (int sign : new int[]{-1, 1}) {
            MultiFingerSwipeDetector d = ready(100f, 100f);
            assertEquals(MultiFingerSwipeDetector.SWIPE_NONE, d.onMove(2, 102f, 99f, BASE_SPAN + sign * 20f));
            assertTrue(d.isScaleLocked());
            assertEquals(MultiFingerSwipeDetector.SWIPE_NONE, d.onMove(2, 170f, 100f, BASE_SPAN));
            assertFalse(d.isSwipeLocked());
        }
    }

    @Test
    public void anchoredSpreadFromWideBaselineIsNotASwipeAndOffAxisDriftStillRejectsTap() {
        MultiFingerSwipeDetector d = detector();
        d.onDown();
        d.onPointerCount(2, 300, 100, 500);
        assertFalse(d.exceedsSpanSlop(510));
        assertTrue(d.exceedsSpanSlop(511));
        assertEquals(MultiFingerSwipeDetector.SWIPE_NONE, d.onMove(2, 310, 112, 511));
        assertFalse(d.isScaleLocked());
        assertEquals(MultiFingerSwipeDetector.SWIPE_NONE, d.onMove(2, 340, 100, 580));
        assertTrue(d.isScaleLocked());
        d.onDown();
        assertFalse(d.exceedsSpanSlop(580));
    }

    @Test
    public void anchoredHorizontalAndVerticalPinchesWithWobbleLockToScale() {
        // One finger stationary, the other moves +(60, 2) from a 500px horizontal baseline:
        // slight perpendicular wobble means delta < 2 * hypot(dx, dy) yet it is unmistakably a pinch.
        MultiFingerSwipeDetector horizontal = detector();
        horizontal.onDown();
        horizontal.onPointerCount(2, 350f, 100f, 500f);
        assertEquals(MultiFingerSwipeDetector.SWIPE_NONE,
            horizontal.onMove(2, 380f, 101f, (float) Math.hypot(560f, 2f)));
        assertTrue(horizontal.isScaleLocked());
        assertFalse(horizontal.isSwipeLocked());

        // Gradual anchored vertical pinch with small horizontal drift locks early as soon as span
        // passes touch slop, without waiting for the 23% relative threshold.
        MultiFingerSwipeDetector vertical = detector();
        vertical.onDown();
        vertical.onPointerCount(2, 100f, 300f, 400f);
        assertEquals(MultiFingerSwipeDetector.SWIPE_NONE,
            vertical.onMove(2, 101f, 310f, (float) Math.hypot(420f, 2f)));
        assertTrue(vertical.isScaleLocked());
    }

    @Test
    public void pinchBeyondSpanThresholdLocksToScaleAndBlocksSwipe() {
        MultiFingerSwipeDetector d = ready(100f, 100f);
        // +25% span change exceeds ±23% threshold -> locks to pinch zoom.
        assertEquals(MultiFingerSwipeDetector.SWIPE_NONE, d.onMove(2, 105f, 100f, BASE_SPAN * 1.25f));
        assertTrue(d.isScaleLocked());
        assertFalse(d.isSwipeLocked());

        // Subsequent horizontal centroid drift during the pinch must not switch sessions.
        assertEquals(MultiFingerSwipeDetector.SWIPE_NONE, d.onMove(2, 100f + MIN_H * 2f, 100f, BASE_SPAN * 1.30f));
        assertTrue(d.isScaleLocked());
    }

    @Test
    public void pinchInwardBeyondSpanThresholdLocksToScale() {
        MultiFingerSwipeDetector d = ready(100f, 100f);
        // -24% span change exceeds ±23% threshold -> locks to pinch zoom.
        assertEquals(MultiFingerSwipeDetector.SWIPE_NONE, d.onMove(2, 98f, 100f, BASE_SPAN * 0.76f));
        assertTrue(d.isScaleLocked());
    }

    @Test
    public void thirdFingerCancelsTwoFingerSwipeAndScale() {
        MultiFingerSwipeDetector d = ready(100f, 100f);
        d.onPointerCount(3, 100f, 100f, BASE_SPAN);
        assertEquals(MultiFingerSwipeDetector.SWIPE_NONE, d.onMove(2, 100f + MIN_H * 2f, 100f, BASE_SPAN));
        assertFalse(d.isSwipeLocked());
        assertFalse(d.isScaleLocked());
    }

    @Test
    public void diagonalOrVerticalMovementIsNotAHorizontalSwipe() {
        MultiFingerSwipeDetector d = ready(100f, 100f);
        // Exceeds maxVertical:
        assertEquals(MultiFingerSwipeDetector.SWIPE_NONE, d.onMove(2, 20f, 100f + MAX_V + 1f, BASE_SPAN));
        // Diagonal within maxVertical where absDx <= 1.5 * absDy (e.g. dx=24 < MIN_H or dx=25, dy=17):
        MultiFingerSwipeDetector d2 = new MultiFingerSwipeDetector(2, 20f, 30f);
        d2.onDown();
        d2.onPointerCount(2, 100f, 100f, BASE_SPAN);
        assertEquals(MultiFingerSwipeDetector.SWIPE_NONE, d2.onMove(2, 124f, 117f, BASE_SPAN));
    }

    @Test
    public void smallMovementIsNotASwipe() {
        MultiFingerSwipeDetector d = ready(100f, 100f);
        assertEquals(MultiFingerSwipeDetector.SWIPE_NONE, d.onMove(2, 100f - MIN_H + 1f, 100f, BASE_SPAN));
    }

    @Test
    public void stateDoesNotLeakIntoTheNextGesture() {
        MultiFingerSwipeDetector d = ready(100f, 100f);
        assertEquals(MultiFingerSwipeDetector.SWIPE_NONE, d.onMove(2, 100f, 100f, BASE_SPAN * 1.30f));
        assertTrue(d.isScaleLocked());

        d.onDown();
        assertFalse(d.isScaleLocked());
        d.onPointerCount(2, 200f, 200f, BASE_SPAN);
        assertEquals(MultiFingerSwipeDetector.SWIPE_LEFT, d.onMove(2, 200f - MIN_H, 200f, BASE_SPAN));
        assertTrue(d.isSwipeLocked());
    }
}
