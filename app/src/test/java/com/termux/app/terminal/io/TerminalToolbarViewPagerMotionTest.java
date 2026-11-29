package com.termux.app.terminal.io;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.app.Application;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.viewpager.widget.PagerAdapter;

import com.termux.R;
import com.termux.shared.termux.settings.properties.TermuxPropertyConstants;
import com.termux.shared.termux.settings.properties.TermuxSharedProperties;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.shadows.ShadowLooper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * L2 Robolectric white-box interaction & 60Hz motion-timeline tests for {@link TerminalToolbarViewPager}.
 *
 * <p>Runs the real {@link TerminalToolbarViewPager} widget completely decoupled from
 * {@code TermuxActivity} (using a minimal 2-page harness), feeding real {@link MotionEvent}
 * streams and stepping 16ms VSync frames via {@link ShadowChoreographer} + {@link ShadowLooper}
 * to verify S-curve {@code EdgeEffect} pull progression, 4-corner swipe isolation, symmetric
 * session-switch callbacks, and smooth breakaway catch-up / spring-back {@code ValueAnimator}
 * trajectories.
 */
@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class)
public class TerminalToolbarViewPagerMotionTest {

    private static final int TOOLBAR_WIDTH = 400; // 1dp = 1px in default Robolectric mdpi
    private static final int TOOLBAR_HEIGHT = 132;

    private TerminalToolbarViewPager mPager;
    private float mMinInterceptPx;
    private float mVerticalLockoutPx;
    private AtomicInteger mNextSessionCount;
    private AtomicInteger mPrevSessionCount;
    private AtomicInteger mChildTouchMoveCount;

    @Before
    public void setUp() {
        Activity activity = Robolectric.buildActivity(Activity.class).create().start().resume().visible().get();
        float density = activity.getResources().getDisplayMetrics().density;
        float touchSlop = ViewConfiguration.get(activity).getScaledTouchSlop();
        mMinInterceptPx = Math.max(touchSlop * 3f, 28f * density);
        mVerticalLockoutPx = Math.max(touchSlop * 1.5f, 12f * density);

        mPager = new TerminalToolbarViewPager(activity);
        mNextSessionCount = new AtomicInteger();
        mPrevSessionCount = new AtomicInteger();
        mChildTouchMoveCount = new AtomicInteger();

        mPager.setAdapter(new PagerAdapter() {
            @Override
            public int getCount() {
                return 2;
            }

            @Override
            public boolean isViewFromObject(@NonNull View view, @NonNull Object object) {
                return view == object;
            }

            @NonNull
            @Override
            public Object instantiateItem(@NonNull ViewGroup container, int position) {
                View page;
                if (position == 0) {
                    FrameLayout page0 = new FrameLayout(activity);
                    page0.setClickable(true);
                    page0.setOnTouchListener((v, ev) -> {
                        if (ev.getActionMasked() == MotionEvent.ACTION_MOVE) {
                            mChildTouchMoveCount.incrementAndGet();
                        }
                        return true;
                    });
                    page = page0;
                } else {
                    EditText editText = new EditText(activity);
                    editText.setId(R.id.terminal_toolbar_text_input);
                    page = editText;
                }
                container.addView(page, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                return page;
            }

            @Override
            public void destroyItem(@NonNull ViewGroup container, int position, @NonNull Object object) {
                container.removeView((View) object);
            }
        });

        activity.setContentView(mPager, new ViewGroup.LayoutParams(TOOLBAR_WIDTH, TOOLBAR_HEIGHT));
        mPager.measure(
            View.MeasureSpec.makeMeasureSpec(TOOLBAR_WIDTH, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(TOOLBAR_HEIGHT, View.MeasureSpec.EXACTLY));
        mPager.layout(0, 0, TOOLBAR_WIDTH, TOOLBAR_HEIGHT);
        assertTrue("Page 0 child view must be populated and laid out", mPager.getChildCount() >= 1);

        mPager.setOnSwipeRightAtStartListener(mNextSessionCount::incrementAndGet);
        mPager.setOnSwipeLeftAtStartListener(mPrevSessionCount::incrementAndGet);
    }

    @After
    public void tearDown() {
        ShadowChoreographer.reset();
    }

    private void dispatchTouch(long downTime, long eventTime, int action, float x, float y) {
        MotionEvent ev = MotionEvent.obtain(downTime, eventTime, action, x, y, 0);
        try {
            mPager.dispatchTouchEvent(ev);
        } finally {
            ev.recycle();
        }
    }

    @Test
    public void diagonalCornerSwipeNeverHijacksChildOrDeformsToolbar() {
        float diag = mVerticalLockoutPx + 4f; // 45-deg corner swipe past vertical lockout slop
        long t0 = SystemClock.uptimeMillis();
        dispatchTouch(t0, t0, MotionEvent.ACTION_DOWN, 200f, 66f);
        dispatchTouch(t0, t0 + 16, MotionEvent.ACTION_MOVE, 200f - diag, 66f - diag); // NW
        dispatchTouch(t0, t0 + 32, MotionEvent.ACTION_MOVE, 200f - diag - 80f, 66f - diag); // later horizontal drift
        assertFalse("Diagonal corner swipe must never be intercepted by pager", mPager.isPageZeroIntercepted());
        assertEquals(0f, mPager.getLastStartPull(), 0f);
        assertEquals(0f, mPager.getLastEndPull(), 0f);
        assertTrue("Child key view must keep receiving move events", mChildTouchMoveCount.get() >= 2);
        dispatchTouch(t0, t0 + 48, MotionEvent.ACTION_UP, 200f - diag - 80f, 66f - diag);

        assertEquals(0, mNextSessionCount.get());
        assertEquals(0, mPrevSessionCount.get());
        assertEquals(0, mPager.getCurrentItem());
    }

    @Test
    public void shortLeftAndRightSwipesDriveSymmetricSCurveStretchAndSwitchSessions() {
        float interceptDx = mMinInterceptPx + 4f;
        float toeDx = mMinInterceptPx + 12f;
        float midDx = mMinInterceptPx + 70f;
        float deepDx = mMinInterceptPx + 110f; // still well below 55% = 220px

        // 1) Short right drag -> symmetric start EdgeEffect S-curve + next session
        long t0 = SystemClock.uptimeMillis();
        float startRight = 100f;
        dispatchTouch(t0, t0, MotionEvent.ACTION_DOWN, startRight, 66f);
        dispatchTouch(t0, t0 + 16, MotionEvent.ACTION_MOVE, startRight + interceptDx, 66f);
        assertTrue("Horizontal drag past intercept threshold must capture", mPager.isPageZeroIntercepted());
        dispatchTouch(t0, t0 + 32, MotionEvent.ACTION_MOVE, startRight + toeDx, 66f);
        float rightToe = mPager.getLastStartPull();
        dispatchTouch(t0, t0 + 48, MotionEvent.ACTION_MOVE, startRight + midDx, 66f);
        float rightMid = mPager.getLastStartPull();
        dispatchTouch(t0, t0 + 64, MotionEvent.ACTION_MOVE, startRight + deepDx, 66f);
        float rightDeep = mPager.getLastStartPull();
        assertEquals("Pre-breakaway stretch keeps scrollX == 0", 0, mPager.getScrollX());
        dispatchTouch(t0, t0 + 80, MotionEvent.ACTION_UP, startRight + deepDx, 66f);

        assertEquals(1, mNextSessionCount.get());
        assertEquals(0, mPrevSessionCount.get());
        assertEquals(0, mPager.getCurrentItem());

        // 2) Mirror short left drag (< 55% = 220px) -> identical end EdgeEffect S-curve + prev session
        long t1 = SystemClock.uptimeMillis() + 500;
        float startLeft = 300f;
        dispatchTouch(t1, t1, MotionEvent.ACTION_DOWN, startLeft, 66f);
        dispatchTouch(t1, t1 + 16, MotionEvent.ACTION_MOVE, startLeft - interceptDx, 66f);
        assertTrue(mPager.isPageZeroIntercepted());
        dispatchTouch(t1, t1 + 32, MotionEvent.ACTION_MOVE, startLeft - toeDx, 66f);
        float leftToe = mPager.getLastEndPull();
        dispatchTouch(t1, t1 + 48, MotionEvent.ACTION_MOVE, startLeft - midDx, 66f);
        float leftMid = mPager.getLastEndPull();
        dispatchTouch(t1, t1 + 64, MotionEvent.ACTION_MOVE, startLeft - deepDx, 66f);
        float leftDeep = mPager.getLastEndPull();
        assertEquals("Pre-breakaway left stretch keeps scrollX == 0", 0, mPager.getScrollX());
        dispatchTouch(t1, t1 + 80, MotionEvent.ACTION_UP, startLeft - deepDx, 66f);

        assertEquals(1, mNextSessionCount.get());
        assertEquals(1, mPrevSessionCount.get());
        assertEquals(0, mPager.getCurrentItem());

        // Verify strict symmetry and S-curve progression through the real View pipeline
        assertTrue("S-curve toe must be tiny and mid-ramp steeply higher (toe=" + rightToe
            + ", mid=" + rightMid + ", deep=" + rightDeep + ")",
            rightToe > 0f && rightToe < 0.01f && rightMid > rightToe * 20f && rightDeep > rightMid);
        assertEquals(rightToe, leftToe, 1e-5f);
        assertEquals(rightMid, leftMid, 1e-5f);
        assertEquals(rightDeep, leftDeep, 1e-5f);
    }

    @Test
    public void deepLeftPullPastFiftyFivePercentAnimatesCatchUpSmoothlyAndOpensTextInput() {
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));

        float interceptDx = mMinInterceptPx + 4f;
        long t0 = SystemClock.uptimeMillis();
        dispatchTouch(t0, t0, MotionEvent.ACTION_DOWN, 360f, 66f);
        dispatchTouch(t0, t0 + 16, MotionEvent.ACTION_MOVE, 360f - interceptDx, 66f);
        assertTrue(mPager.isPageZeroIntercepted());
        dispatchTouch(t0, t0 + 32, MotionEvent.ACTION_MOVE, 160f, 66f); // -200px (50% < 55%)
        assertFalse(mPager.isPageZeroDetachedLeft());
        assertTrue(mPager.getLastEndPull() > 0.35f);
        assertEquals(0, mPager.getScrollX());

        // Cross 55% breakaway (220px): drag to x = 120 (-240px)
        dispatchTouch(t0, t0 + 48, MotionEvent.ACTION_MOVE, 120f, 66f);
        assertTrue(mPager.isPageZeroDetachedLeft());
        assertEquals("Edge stretch must release on breakaway", 0f, mPager.getLastEndPull(), 0f);
        assertTrue("Breakaway catch-up animator must start", mPager.isCatchUpAnimatorRunning());

        // Step the 140ms catch-up ValueAnimator at 60Hz (16ms/frame) and verify smooth monotonic progression
        List<Integer> scrollSamples = new ArrayList<>();
        scrollSamples.add(mPager.getScrollX());
        for (int frame = 0; frame < 12; frame++) {
            ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS);
            scrollSamples.add(mPager.getScrollX());
        }

        assertEquals(0, (int) scrollSamples.get(0));
        int finalScroll = scrollSamples.get(scrollSamples.size() - 1);
        assertEquals("Catch-up must land cleanly at 1:1 finger displacement (240px)", 240, finalScroll);
        int intermediateFrames = 0;
        for (int i = 1; i < scrollSamples.size(); i++) {
            assertTrue("Catch-up scrollX must be monotonically non-decreasing: " + scrollSamples,
                scrollSamples.get(i) >= scrollSamples.get(i - 1));
            int s = scrollSamples.get(i);
            if (s > 10 && s < 230) {
                intermediateFrames++;
            }
        }
        assertTrue("Expected multiple smooth 60Hz catch-up frames, got: " + scrollSamples,
            intermediateFrames >= 4);

        // Release commits to page 1 (text input) without firing session listeners
        dispatchTouch(t0, t0 + 260, MotionEvent.ACTION_UP, 120f, 66f);
        ShadowChoreographer.setPaused(false);
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS);
        assertEquals(1, mPager.getCurrentItem());
        assertEquals(0, mNextSessionCount.get());
        assertEquals(0, mPrevSessionCount.get());
    }

    @Test
    public void breakawayThenRetreatAnimatesSpringBackSmoothlyAndNeverFiresPrevSession() {
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));

        float interceptDx = mMinInterceptPx + 4f;
        long t0 = SystemClock.uptimeMillis();
        dispatchTouch(t0, t0, MotionEvent.ACTION_DOWN, 360f, 66f);
        dispatchTouch(t0, t0 + 16, MotionEvent.ACTION_MOVE, 360f - interceptDx, 66f);
        dispatchTouch(t0, t0 + 32, MotionEvent.ACTION_MOVE, 120f, 66f); // -240px -> detached
        for (int frame = 0; frame < 12; frame++) {
            ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS);
        }
        assertEquals(240, mPager.getScrollX());

        // Retreat back right to -120px (30% <= 38% hysteresis -> re-attach!)
        dispatchTouch(t0, t0 + 220, MotionEvent.ACTION_MOVE, 240f, 66f);
        assertFalse(mPager.isPageZeroDetachedLeft());
        assertTrue("Spring-back animator must run on re-attach", mPager.isSpringAnimatorRunning());
        assertEquals("Re-attach must not snap end EdgeEffect while spring-back runs", 0f, mPager.getLastEndPull(), 0f);

        // Step the 180ms spring-back ValueAnimator at 60Hz back to 0, verifying mid-spring MOVE keeps EdgeEffect off
        List<Integer> springSamples = new ArrayList<>();
        springSamples.add(mPager.getScrollX());
        for (int frame = 0; frame < 14; frame++) {
            ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS);
            if (frame == 2 && mPager.isSpringAnimatorRunning()) {
                dispatchTouch(t0, t0 + 268, MotionEvent.ACTION_MOVE, 242f, 66f);
                assertEquals("Mid-spring MOVE must not re-engage EdgeEffect stretch", 0f, mPager.getLastEndPull(), 0f);
            }
            springSamples.add(mPager.getScrollX());
        }

        assertEquals(240, (int) springSamples.get(0));
        assertEquals(0, (int) springSamples.get(springSamples.size() - 1));
        int intermediateFrames = 0;
        for (int i = 1; i < springSamples.size(); i++) {
            assertTrue("Spring-back must decrease monotonically: " + springSamples,
                springSamples.get(i) <= springSamples.get(i - 1));
            int s = springSamples.get(i);
            if (s > 10 && s < 230) {
                intermediateFrames++;
            }
        }
        assertTrue("Expected multiple smooth 60Hz spring-back frames, got: " + springSamples,
            intermediateFrames >= 5);

        // Lift finger while still at -120px (> session drag distance): must stay on page 0 and NOT fire prev session
        dispatchTouch(t0, t0 + 460, MotionEvent.ACTION_UP, 240f, 66f);
        assertEquals(0, mPager.getCurrentItem());
        assertEquals(0, mPrevSessionCount.get());
        assertEquals(0, mNextSessionCount.get());
    }

    @Test
    public void extraKeysCornerSpreadPropertyParsesValidRangeAndFallsBackToDefault() {
        assertTrue(TermuxPropertyConstants.TERMUX_APP_PROPERTIES_LIST.contains(
            TermuxPropertyConstants.KEY_EXTRA_KEYS_CORNER_SPREAD));
        assertEquals(0.75f, TermuxSharedProperties.getExtraKeysCornerSpreadInternalPropertyValueFromValue(null), 1e-6f);
        assertEquals(0.75f, TermuxSharedProperties.getExtraKeysCornerSpreadInternalPropertyValueFromValue(""), 1e-6f);
        assertEquals(0.75f, TermuxSharedProperties.getExtraKeysCornerSpreadInternalPropertyValueFromValue("invalid"), 1e-6f);
        assertEquals(0.75f, TermuxSharedProperties.getExtraKeysCornerSpreadInternalPropertyValueFromValue("-0.1"), 1e-6f);
        assertEquals(0.75f, TermuxSharedProperties.getExtraKeysCornerSpreadInternalPropertyValueFromValue("1.5"), 1e-6f);
        assertEquals(0.75f, TermuxSharedProperties.getExtraKeysCornerSpreadInternalPropertyValueFromValue("NaN"), 1e-6f);
        assertEquals(0.75f, TermuxSharedProperties.getExtraKeysCornerSpreadInternalPropertyValueFromValue("Infinity"), 1e-6f);
        assertEquals(0.75f, TermuxSharedProperties.getExtraKeysCornerSpreadInternalPropertyValueFromValue("-Infinity"), 1e-6f);
        assertEquals(1.0f, TermuxSharedProperties.getTerminalToolbarHeightScaleFactorInternalPropertyValueFromValue("NaN"), 1e-6f);
        assertEquals(1.0f, TermuxSharedProperties.getTerminalToolbarHeightScaleFactorInternalPropertyValueFromValue("Infinity"), 1e-6f);

        assertEquals(0.0f, TermuxSharedProperties.getExtraKeysCornerSpreadInternalPropertyValueFromValue("0"), 1e-6f);
        assertEquals(0.5f, TermuxSharedProperties.getExtraKeysCornerSpreadInternalPropertyValueFromValue("0.5"), 1e-6f);
        assertEquals(0.6f, TermuxSharedProperties.getExtraKeysCornerSpreadInternalPropertyValueFromValue("0.6"), 1e-6f);
        assertEquals(0.75f, TermuxSharedProperties.getExtraKeysCornerSpreadInternalPropertyValueFromValue("0.75"), 1e-6f);
        assertEquals(1.0f, TermuxSharedProperties.getExtraKeysCornerSpreadInternalPropertyValueFromValue("1.0"), 1e-6f);
    }
}
