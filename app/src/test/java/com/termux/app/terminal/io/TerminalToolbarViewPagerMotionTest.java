package com.termux.app.terminal.io;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.graphics.Paint;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.HapticFeedbackConstants;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.PopupWindow;

import androidx.annotation.NonNull;
import androidx.viewpager.widget.PagerAdapter;

import com.google.android.material.button.MaterialButton;
import com.termux.R;
import com.termux.shared.termux.extrakeys.ExtraKeyButton;
import com.termux.shared.termux.extrakeys.ExtraKeysConstants;
import com.termux.shared.termux.extrakeys.ExtraKeysInfo;
import com.termux.shared.termux.extrakeys.ExtraKeysView;
import com.termux.shared.termux.extrakeys.SpecialButton;
import com.termux.shared.termux.settings.properties.TermuxPropertyConstants;
import com.termux.shared.termux.settings.properties.TermuxSharedProperties;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.shadows.ShadowLooper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * End-to-end Robolectric behavioral and 60Hz motion tests running the real
 * {@link TerminalToolbarViewPager} hosting a real {@link ExtraKeysView} on page 0 and a real
 * {@link EditText} on page 1.
 *
 * <p>All tests feed fixed physical touch trajectories (without mirroring production threshold
 * formulas) and assert strictly observable outcomes: fired keys, session switches, page switches,
 * real {@link PopupWindow} previews, haptic feedback ticks, and smooth 60Hz motion trajectories.
 */
@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class)
public class TerminalToolbarViewPagerMotionTest {

    // 400x132 mdpi (1dp == 1px) hosting 4 equal 100px-wide keys:
    //   [0..100]:   BKSP (full 5-way: nw=HOME, up=DEL, ne=END, sw=PGUP, se=PGDN)
    //   [100..200]: CTRL (modifier with 220ms lock)
    //   [200..300]: LEFT (up-only: up=C-←)
    //   [300..400]: TAB  (full 5-way: nw=HOME, up=DEL, ne=END, sw=PGUP, se=PGDN)
    private static final int TOOLBAR_WIDTH = 400;
    private static final int TOOLBAR_HEIGHT = 132;
    private static final float BKSP_CENTER_X = 50f;
    private static final float CTRL_CENTER_X = 150f;
    private static final float LEFT_CENTER_X = 250f;
    private static final float TAB_CENTER_X = 350f;
    private static final float BAR_CENTER_Y = 66f;

    /** Recording subclass that observes real View.performHapticFeedback() calls from the pager. */
    private static final class RecordingToolbarViewPager extends TerminalToolbarViewPager {
        final List<Integer> hapticEvents = new ArrayList<>();

        RecordingToolbarViewPager(@NonNull Context context) {
            super(context);
        }

        @Override
        public boolean performHapticFeedback(int feedbackConstant) {
            hapticEvents.add(feedbackConstant);
            return true;
        }
    }

    private RecordingToolbarViewPager mPager;
    private ExtraKeysView mExtraKeysView;
    private AtomicInteger mNextSessionCount;
    private AtomicInteger mPrevSessionCount;
    private List<String> mFiredKeys;
    private final List<Boolean> mCtrlAtClick = new ArrayList<>();
    private AtomicInteger mKeyHapticCount;

    @Before
    public void setUp() throws Exception {
        Activity activity = Robolectric.buildActivity(Activity.class).create().start().resume().visible().get();
        Settings.System.putInt(activity.getContentResolver(), Settings.System.HAPTIC_FEEDBACK_ENABLED, 1);

        mNextSessionCount = new AtomicInteger();
        mPrevSessionCount = new AtomicInteger();
        mFiredKeys = new ArrayList<>();
        mKeyHapticCount = new AtomicInteger();

        // Do NOT manually configure horizontal corridor ratio here: TerminalToolbarViewPager must
        // wire it automatically via onViewAdded() when mounting ExtraKeysView.
        mExtraKeysView = new ExtraKeysView(activity, null);
        mExtraKeysView.setExtraKeysViewClient(new ExtraKeysView.IExtraKeysView() {
            @Override
            public void onExtraKeyButtonClick(View view, ExtraKeyButton buttonInfo, MaterialButton button) {
                mFiredKeys.add(buttonInfo.getKey());
                mCtrlAtClick.add(mExtraKeysView.readSpecialButton(SpecialButton.CTRL, true));
            }

            @Override
            public boolean performExtraKeyButtonHapticFeedback(View view, ExtraKeyButton buttonInfo, MaterialButton button) {
                mKeyHapticCount.incrementAndGet();
                return true;
            }
        });
        ExtraKeysInfo info = new ExtraKeysInfo(
            "[["
                + "{key: 'BKSP', nw: 'HOME', up: 'DEL', ne: 'END', sw: 'PGUP', se: 'PGDN'},"
                + "'CTRL',"
                + "{key: 'LEFT', up: {macro: 'CTRL LEFT', display: 'C-←'}},"
                + "{key: 'TAB',  nw: 'HOME', up: 'DEL', ne: 'END', sw: 'PGUP', se: 'PGDN'}"
                + "]]",
            "default", ExtraKeysConstants.CONTROL_CHARS_ALIASES);
        mExtraKeysView.reload(info, TOOLBAR_HEIGHT);

        mPager = new RecordingToolbarViewPager(activity);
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
                    page = mExtraKeysView;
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

        mPager.setOnSessionSwipeListener(
            forward -> (forward ? mNextSessionCount : mPrevSessionCount).incrementAndGet());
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

    private void dispatchMultiTouch(long downTime, long eventTime, int action,
                                    int[] pointerIds, float[][] positions) {
        MotionEvent.PointerProperties[] props = new MotionEvent.PointerProperties[positions.length];
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[positions.length];
        for (int i = 0; i < positions.length; i++) {
            props[i] = new MotionEvent.PointerProperties();
            props[i].id = pointerIds[i];
            props[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
            coords[i] = new MotionEvent.PointerCoords();
            coords[i].x = positions[i][0];
            coords[i].y = positions[i][1];
            coords[i].pressure = 1f;
            coords[i].size = 1f;
        }
        MotionEvent ev = MotionEvent.obtain(downTime, eventTime, action, positions.length, props, coords,
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
        try {
            mPager.dispatchTouchEvent(ev);
        } finally {
            ev.recycle();
        }
    }

    private boolean isAnyPopupShowing() {
        PopupWindow latest = Shadows.shadowOf((Application) mPager.getContext().getApplicationContext())
            .getLatestPopupWindow();
        return latest != null && latest.isShowing();
    }

    private String getShowingPopupText() {
        PopupWindow latest = Shadows.shadowOf((Application) mPager.getContext().getApplicationContext())
            .getLatestPopupWindow();
        assertNotNull("Expected a PopupWindow to be created", latest);
        assertTrue("Expected PopupWindow to be showing", latest.isShowing());
        View content = latest.getContentView();
        assertTrue("Expected popup content to be a MaterialButton", content instanceof MaterialButton);
        return ((MaterialButton) content).getText().toString();
    }

    @Test
    public void horizontalSessionSwipesOnFiveWayKeysEmitDetentTickWithoutPopupFlashOrKeyMisfire() {
        // 1) Slow deliberate right drag (+64px) starting on 5-way BKSP -> prev session + 1 CLOCK_TICK
        long t0 = SystemClock.uptimeMillis();
        dispatchTouch(t0, t0, MotionEvent.ACTION_DOWN, BKSP_CENTER_X, BAR_CENTER_Y);
        dispatchTouch(t0, t0 + 20, MotionEvent.ACTION_MOVE, BKSP_CENTER_X + 20f, BAR_CENTER_Y + 1f);
        assertFalse("Horizontal start must not flash sub-key PopupWindow", isAnyPopupShowing());
        assertEquals("Horizontal start must not trigger sub-key haptic", 0, mKeyHapticCount.get());
        dispatchTouch(t0, t0 + 40, MotionEvent.ACTION_MOVE, BKSP_CENTER_X + 40f, BAR_CENTER_Y + 1f);
        assertTrue("Pre-detent pull should show rubber stretch without tick yet", mPager.hapticEvents.isEmpty());
        dispatchTouch(t0, t0 + 80, MotionEvent.ACTION_MOVE, BKSP_CENTER_X + 64f, BAR_CENTER_Y + 2f);
        assertEquals(Arrays.asList(HapticFeedbackConstants.CLOCK_TICK), mPager.hapticEvents);
        dispatchTouch(t0, t0 + 160, MotionEvent.ACTION_UP, BKSP_CENTER_X + 64f, BAR_CENTER_Y + 2f);

        assertEquals(0, mNextSessionCount.get());
        assertEquals(1, mPrevSessionCount.get());
        assertEquals(0, mPager.getCurrentItem());
        assertTrue("No key or sub-key may fire: " + mFiredKeys, mFiredKeys.isEmpty());
        assertEquals(0, mKeyHapticCount.get());
        assertFalse(isAnyPopupShowing());

        // 2) Mirror slow deliberate left drag (-64px) starting on 5-way TAB -> next session + 1 CLOCK_TICK
        mPager.hapticEvents.clear();
        long t1 = t0 + 500;
        dispatchTouch(t1, t1, MotionEvent.ACTION_DOWN, TAB_CENTER_X, BAR_CENTER_Y);
        dispatchTouch(t1, t1 + 20, MotionEvent.ACTION_MOVE, TAB_CENTER_X - 20f, BAR_CENTER_Y - 1f);
        assertFalse("Left horizontal start must not flash sub-key PopupWindow", isAnyPopupShowing());
        assertEquals(0, mKeyHapticCount.get());
        dispatchTouch(t1, t1 + 60, MotionEvent.ACTION_MOVE, TAB_CENTER_X - 64f, BAR_CENTER_Y - 1f);
        assertEquals(Arrays.asList(HapticFeedbackConstants.CLOCK_TICK), mPager.hapticEvents);
        dispatchTouch(t1, t1 + 140, MotionEvent.ACTION_UP, TAB_CENTER_X - 64f, BAR_CENTER_Y - 1f);

        assertEquals(1, mNextSessionCount.get());
        assertEquals(1, mPrevSessionCount.get());
        assertEquals(0, mPager.getCurrentItem());
        assertTrue(mFiredKeys.isEmpty());
        assertEquals(0, mKeyHapticCount.get());
    }

    @Test
    public void fastFlickSpringsBackInsideElasticBufferAndSwitchesPastOneKeyWidth() {
        // 1) Brisk short 40px flick (past intercept, below 48px buffer) -> springs back without switching
        long t0 = SystemClock.uptimeMillis();
        dispatchTouch(t0, t0, MotionEvent.ACTION_DOWN, BKSP_CENTER_X, BAR_CENTER_Y);
        dispatchTouch(t0, t0 + 12, MotionEvent.ACTION_MOVE, BKSP_CENTER_X + 40f, BAR_CENTER_Y);
        dispatchTouch(t0, t0 + 24, MotionEvent.ACTION_UP, BKSP_CENTER_X + 40f, BAR_CENTER_Y);
        assertEquals(0, mNextSessionCount.get());
        assertEquals(0, mPrevSessionCount.get());
        assertTrue(mFiredKeys.isEmpty());
        assertTrue(mPager.hapticEvents.isEmpty());

        // 2) Brisk 50px right flick (48px <= 50px < 56px drag threshold) -> switches previous session
        long t1 = t0 + 300;
        dispatchTouch(t1, t1, MotionEvent.ACTION_DOWN, BKSP_CENTER_X, BAR_CENTER_Y);
        dispatchTouch(t1, t1 + 10, MotionEvent.ACTION_MOVE, BKSP_CENTER_X + 36f, BAR_CENTER_Y);
        dispatchTouch(t1, t1 + 20, MotionEvent.ACTION_MOVE, BKSP_CENTER_X + 50f, BAR_CENTER_Y);
        dispatchTouch(t1, t1 + 28, MotionEvent.ACTION_UP, BKSP_CENTER_X + 50f, BAR_CENTER_Y);
        assertEquals(0, mNextSessionCount.get());
        assertEquals(1, mPrevSessionCount.get());
        assertTrue(mFiredKeys.isEmpty());

        // 3) Brisk 50px left flick -> switches next session
        long t2 = t1 + 300;
        dispatchTouch(t2, t2, MotionEvent.ACTION_DOWN, TAB_CENTER_X, BAR_CENTER_Y);
        dispatchTouch(t2, t2 + 10, MotionEvent.ACTION_MOVE, TAB_CENTER_X - 36f, BAR_CENTER_Y);
        dispatchTouch(t2, t2 + 20, MotionEvent.ACTION_MOVE, TAB_CENTER_X - 50f, BAR_CENTER_Y);
        dispatchTouch(t2, t2 + 28, MotionEvent.ACTION_UP, TAB_CENTER_X - 50f, BAR_CENTER_Y);
        assertEquals(1, mNextSessionCount.get());
        assertEquals(1, mPrevSessionCount.get());
        assertTrue(mFiredKeys.isEmpty());
    }

    @Test
    public void abortedShortHorizontalMoveCancelsSilentlyWhileReturningToCenterTapsPrimaryKey() {
        // 1) Move +20px horizontally (past 16px deadzone, shy of bar intercept) and lift -> silent no-op
        long t0 = SystemClock.uptimeMillis();
        dispatchTouch(t0, t0, MotionEvent.ACTION_DOWN, BKSP_CENTER_X, BAR_CENTER_Y);
        dispatchTouch(t0, t0 + 16, MotionEvent.ACTION_MOVE, BKSP_CENTER_X + 20f, BAR_CENTER_Y);
        dispatchTouch(t0, t0 + 32, MotionEvent.ACTION_UP, BKSP_CENTER_X + 20f, BAR_CENTER_Y);
        assertTrue("Aborted horizontal move must not misfire BKSP or any sub-key: " + mFiredKeys, mFiredKeys.isEmpty());
        assertEquals(0, mNextSessionCount.get());
        assertEquals(0, mKeyHapticCount.get());
        assertFalse(isAnyPopupShowing());

        // 2) Move +20px horizontally, then slide back within < 10px of start and lift -> fires BKSP
        long t1 = t0 + 300;
        dispatchTouch(t1, t1, MotionEvent.ACTION_DOWN, BKSP_CENTER_X, BAR_CENTER_Y);
        dispatchTouch(t1, t1 + 16, MotionEvent.ACTION_MOVE, BKSP_CENTER_X + 20f, BAR_CENTER_Y);
        dispatchTouch(t1, t1 + 32, MotionEvent.ACTION_MOVE, BKSP_CENTER_X + 4f, BAR_CENTER_Y);
        dispatchTouch(t1, t1 + 48, MotionEvent.ACTION_UP, BKSP_CENTER_X + 4f, BAR_CENTER_Y);
        assertEquals(Arrays.asList("BKSP"), mFiredKeys);
        assertEquals(0, mNextSessionCount.get());
    }

    @Test
    public void armedDragSurvivesThumbLiftRollbackAndCancelsOnDeliberateRetreat() {
        // 1) Slow drag to +62px (feels CLOCK_TICK), then thumb rolls back 10px to +52px on lift -> commits
        long t0 = SystemClock.uptimeMillis();
        dispatchTouch(t0, t0, MotionEvent.ACTION_DOWN, BKSP_CENTER_X, BAR_CENTER_Y);
        dispatchTouch(t0, t0 + 20, MotionEvent.ACTION_MOVE, BKSP_CENTER_X + 36f, BAR_CENTER_Y);
        dispatchTouch(t0, t0 + 60, MotionEvent.ACTION_MOVE, BKSP_CENTER_X + 62f, BAR_CENTER_Y);
        assertEquals(1, mPager.hapticEvents.size());
        dispatchTouch(t0, t0 + 160, MotionEvent.ACTION_MOVE, BKSP_CENTER_X + 52f, BAR_CENTER_Y);
        dispatchTouch(t0, t0 + 220, MotionEvent.ACTION_UP, BKSP_CENTER_X + 52f, BAR_CENTER_Y);
        assertEquals(1, mPrevSessionCount.get());
        assertEquals(0, mNextSessionCount.get());

        // 2) Slow drag to +62px (feels CLOCK_TICK), then deliberately retreat to +36px and lift -> cancels
        mPager.hapticEvents.clear();
        long t1 = t0 + 500;
        dispatchTouch(t1, t1, MotionEvent.ACTION_DOWN, BKSP_CENTER_X, BAR_CENTER_Y);
        dispatchTouch(t1, t1 + 20, MotionEvent.ACTION_MOVE, BKSP_CENTER_X + 36f, BAR_CENTER_Y);
        dispatchTouch(t1, t1 + 60, MotionEvent.ACTION_MOVE, BKSP_CENTER_X + 62f, BAR_CENTER_Y);
        assertEquals(1, mPager.hapticEvents.size());
        dispatchTouch(t1, t1 + 140, MotionEvent.ACTION_MOVE, BKSP_CENTER_X + 36f, BAR_CENTER_Y);
        dispatchTouch(t1, t1 + 200, MotionEvent.ACTION_UP, BKSP_CENTER_X + 36f, BAR_CENTER_Y);
        assertEquals(1, mPrevSessionCount.get());
        assertEquals(0, mNextSessionCount.get());
        assertTrue(mFiredKeys.isEmpty());
    }

    @Test
    public void flatTwentyDegreeCornerSwipeAndVerticalSlideAcrossEastStayOwnedByKey() {
        // 1) Flat 20-degree NE corner swipe on BKSP shooting past 60px: shows END popup, never switches session
        long t0 = SystemClock.uptimeMillis();
        dispatchTouch(t0, t0, MotionEvent.ACTION_DOWN, BKSP_CENTER_X, BAR_CENTER_Y);
        dispatchTouch(t0, t0 + 16, MotionEvent.ACTION_MOVE, BKSP_CENTER_X + 15f, BAR_CENTER_Y - 5.5f);
        assertEquals("END", getShowingPopupText());
        assertEquals(1, mKeyHapticCount.get());
        dispatchTouch(t0, t0 + 32, MotionEvent.ACTION_MOVE, BKSP_CENTER_X + 65f, BAR_CENTER_Y - 24f);
        assertEquals("END", getShowingPopupText());
        assertEquals("Key gesture must not deform toolbar stretch", 0f, mPager.getLastStartPull(), 0f);
        dispatchTouch(t0, t0 + 48, MotionEvent.ACTION_UP, BKSP_CENTER_X + 65f, BAR_CENTER_Y - 24f);

        assertFalse("PopupWindow must dismiss on release", isAnyPopupShowing());
        assertEquals(Arrays.asList("END"), mFiredKeys);
        assertEquals(0, mNextSessionCount.get());
        assertTrue(mPager.hapticEvents.isEmpty());

        // 2) Aim NE then slide vertically down across East to SE: updates popup cleanly and fires PGDN
        mFiredKeys.clear();
        long t1 = t0 + 300;
        dispatchTouch(t1, t1, MotionEvent.ACTION_DOWN, BKSP_CENTER_X, BAR_CENTER_Y);
        dispatchTouch(t1, t1 + 16, MotionEvent.ACTION_MOVE, BKSP_CENTER_X + 15f, BAR_CENTER_Y - 15f);
        assertEquals("END", getShowingPopupText());
        dispatchTouch(t1, t1 + 32, MotionEvent.ACTION_MOVE, BKSP_CENTER_X + 15f, BAR_CENTER_Y + 2f);
        assertEquals("PGDN", getShowingPopupText());
        dispatchTouch(t1, t1 + 48, MotionEvent.ACTION_MOVE, BKSP_CENTER_X + 15f, BAR_CENTER_Y + 15f);
        dispatchTouch(t1, t1 + 64, MotionEvent.ACTION_UP, BKSP_CENTER_X + 15f, BAR_CENTER_Y + 15f);

        assertFalse(isAnyPopupShowing());
        assertEquals(Arrays.asList("PGDN"), mFiredKeys);
        assertEquals(0, mNextSessionCount.get());
    }

    @Test
    public void finalUpSampleSelectsSwipeKeyOrReturnsToPrimaryWithoutAnExtraMove() {
        long now = SystemClock.uptimeMillis();
        dispatchTouch(now, now, MotionEvent.ACTION_DOWN, BKSP_CENTER_X, BAR_CENTER_Y);
        dispatchTouch(now, now + 15, MotionEvent.ACTION_UP, BKSP_CENTER_X, BAR_CENTER_Y - 30);
        assertEquals(Arrays.asList("DEL"), mFiredKeys);
        assertFalse(isAnyPopupShowing());

        now += 100;
        dispatchTouch(now, now, MotionEvent.ACTION_DOWN, BKSP_CENTER_X, BAR_CENTER_Y);
        dispatchTouch(now, now + 10, MotionEvent.ACTION_MOVE, BKSP_CENTER_X, BAR_CENTER_Y - 32);
        dispatchTouch(now, now + 20, MotionEvent.ACTION_UP, BKSP_CENTER_X, BAR_CENTER_Y);
        assertEquals(Arrays.asList("DEL", "BKSP"), mFiredKeys);
        assertFalse(isAnyPopupShowing());
    }

    @Test
    public void pointerUpOfOwningFingerUsesItsLastPositionEvenWithAnotherFingerOnSameKey() {
        long now = SystemClock.uptimeMillis();
        dispatchMultiTouch(now, now, MotionEvent.ACTION_DOWN, new int[]{3}, new float[][]{{50, 66}});
        dispatchMultiTouch(now, now + 10, MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT),
            new int[]{3, 7}, new float[][]{{50, 66}, {80, 66}});
        dispatchMultiTouch(now, now + 20, MotionEvent.ACTION_POINTER_UP,
            new int[]{3, 7}, new float[][]{{50, 32}, {80, 66}});
        assertEquals(Arrays.asList("DEL"), mFiredKeys);
        dispatchMultiTouch(now, now + 30, MotionEvent.ACTION_UP, new int[]{7}, new float[][]{{80, 66}});
        assertEquals(1, mFiredKeys.size());
    }

    private void tapKey(float x) {
        long now = SystemClock.uptimeMillis();
        dispatchTouch(now, now, MotionEvent.ACTION_DOWN, x, BAR_CENTER_Y);
        dispatchTouch(now, now + 20, MotionEvent.ACTION_UP, x, BAR_CENTER_Y);
    }

    private void tapWithSecondFinger(long down, float firstY, float secondX) {
        int second = 1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT;
        int[] both = {0, 5};
        float[][] positions = {{CTRL_CENTER_X, firstY}, {secondX, BAR_CENTER_Y}};
        long now = SystemClock.uptimeMillis();
        dispatchMultiTouch(down, now + 16, MotionEvent.ACTION_POINTER_DOWN | second, both, positions);
        dispatchMultiTouch(down, now + 32, MotionEvent.ACTION_POINTER_UP | second, both, positions);
    }

    @Test
    public void physicalCtrlModifiesEveryChordButDoesNotLockAfterFiveHundredMs() {
        MaterialButton ctrl = (MaterialButton) mExtraKeysView.getChildAt(1);
        long now = SystemClock.uptimeMillis();
        dispatchTouch(now, now, MotionEvent.ACTION_DOWN, CTRL_CENTER_X, BAR_CENTER_Y);
        assertEquals(mExtraKeysView.getButtonActiveTextColor(), ctrl.getCurrentTextColor());
        assertEquals(Boolean.TRUE, mExtraKeysView.readSpecialButton(SpecialButton.CTRL, false));
        tapWithSecondFinger(now, BAR_CENTER_Y, BKSP_CENTER_X);
        assertEquals(Arrays.asList("BKSP"), mFiredKeys);
        assertEquals(Arrays.asList(true), mCtrlAtClick);
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS);
        assertEquals(0, ctrl.getPaintFlags() & Paint.UNDERLINE_TEXT_FLAG);
        assertEquals(Boolean.TRUE, mExtraKeysView.readSpecialButton(SpecialButton.CTRL, false));
        tapWithSecondFinger(now, BAR_CENTER_Y, LEFT_CENTER_X);
        dispatchTouch(now, now + 560, MotionEvent.ACTION_UP, CTRL_CENTER_X, BAR_CENTER_Y);
        assertEquals(Boolean.FALSE, mExtraKeysView.readSpecialButton(SpecialButton.CTRL, false));
        assertEquals(mExtraKeysView.getButtonTextColor(), ctrl.getCurrentTextColor());
        tapKey(BKSP_CENTER_X);
        assertEquals(Arrays.asList("BKSP", "LEFT", "BKSP"), mFiredKeys);
        assertEquals(Arrays.asList(true, true, false), mCtrlAtClick);
        assertEquals(0, mNextSessionCount.get() + mPrevSessionCount.get());
    }

    @Test
    public void standaloneCtrlTapsLatchForOneKeyAndLongHoldLocksUntilTappedAgain() {
        tapKey(CTRL_CENTER_X);
        assertEquals(Boolean.TRUE, mExtraKeysView.readSpecialButton(SpecialButton.CTRL, false));
        tapKey(BKSP_CENTER_X);
        tapKey(BKSP_CENTER_X);
        assertEquals(Arrays.asList(true, false), mCtrlAtClick);

        long now = SystemClock.uptimeMillis();
        dispatchTouch(now, now, MotionEvent.ACTION_DOWN, CTRL_CENTER_X, BAR_CENTER_Y);
        // A peek is not a chord and must leave the lock timer armed.
        assertEquals(Boolean.TRUE, mExtraKeysView.readSpecialButton(SpecialButton.CTRL, false));
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS);
        dispatchTouch(now, now + 500, MotionEvent.ACTION_UP, CTRL_CENTER_X, BAR_CENTER_Y);
        tapKey(BKSP_CENTER_X);
        tapKey(LEFT_CENTER_X);
        tapKey(CTRL_CENTER_X);
        tapKey(LEFT_CENTER_X);
        assertEquals(Arrays.asList(true, false, true, true, false), mCtrlAtClick);
    }

    @Test
    public void cancelledHoldPreservesOnlyUnconsumedLatchAndClearsChordUsage() {
        tapKey(CTRL_CENTER_X);
        long now = SystemClock.uptimeMillis();
        dispatchTouch(now, now, MotionEvent.ACTION_DOWN, CTRL_CENTER_X, BAR_CENTER_Y);
        dispatchTouch(now, now + 10, MotionEvent.ACTION_CANCEL, CTRL_CENTER_X, BAR_CENTER_Y);
        assertEquals(Boolean.TRUE, mExtraKeysView.readSpecialButton(SpecialButton.CTRL, false));

        dispatchTouch(now, now, MotionEvent.ACTION_DOWN, CTRL_CENTER_X, BAR_CENTER_Y);
        tapWithSecondFinger(now, BAR_CENTER_Y, BKSP_CENTER_X);
        mExtraKeysView.cancelActiveTouches();
        dispatchTouch(now, now + 50, MotionEvent.ACTION_UP, CTRL_CENTER_X, BAR_CENTER_Y);
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS);
        assertEquals(Boolean.FALSE, mExtraKeysView.readSpecialButton(SpecialButton.CTRL, false));
        tapKey(CTRL_CENTER_X);
        assertEquals(Boolean.TRUE, mExtraKeysView.readSpecialButton(SpecialButton.CTRL, true));
        assertEquals(Boolean.FALSE, mExtraKeysView.readSpecialButton(SpecialButton.CTRL, true));
    }

    @Test
    public void swipeModifierSupportsChordsAndReturningToCenterRearmsLockAndRepeat() throws Exception {
        mExtraKeysView.reload(new ExtraKeysInfo(
            "[[{key:'BKSP', up:'DEL'}, {key:'ALT', up:'CTRL'}, 'LEFT', 'TAB']]",
            "default", ExtraKeysConstants.CONTROL_CHARS_ALIASES), TOOLBAR_HEIGHT);
        mPager.measure(View.MeasureSpec.makeMeasureSpec(TOOLBAR_WIDTH, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(TOOLBAR_HEIGHT, View.MeasureSpec.EXACTLY));
        mPager.layout(0, 0, TOOLBAR_WIDTH, TOOLBAR_HEIGHT);

        long now = SystemClock.uptimeMillis();
        dispatchTouch(now, now, MotionEvent.ACTION_DOWN, CTRL_CENTER_X, BAR_CENTER_Y);
        assertEquals(Boolean.TRUE, mExtraKeysView.readSpecialButton(SpecialButton.ALT, false));
        dispatchTouch(now, now + 10, MotionEvent.ACTION_MOVE, CTRL_CENTER_X, BAR_CENTER_Y - 30);
        assertEquals(Boolean.FALSE, mExtraKeysView.readSpecialButton(SpecialButton.ALT, false));
        tapWithSecondFinger(now, BAR_CENTER_Y - 30, BKSP_CENTER_X);
        assertEquals(Arrays.asList(true), mCtrlAtClick);
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS);
        // Once used as a chord, lift drift must not latch the center ALT or the swipe CTRL.
        dispatchTouch(now, now + 500, MotionEvent.ACTION_UP, CTRL_CENTER_X, BAR_CENTER_Y);
        assertEquals(Boolean.FALSE, mExtraKeysView.readSpecialButton(SpecialButton.CTRL, false));
        assertEquals(Boolean.FALSE, mExtraKeysView.readSpecialButton(SpecialButton.ALT, false));

        now = SystemClock.uptimeMillis();
        dispatchTouch(now, now, MotionEvent.ACTION_DOWN, CTRL_CENTER_X, BAR_CENTER_Y);
        dispatchTouch(now, now + 10, MotionEvent.ACTION_MOVE, CTRL_CENTER_X, BAR_CENTER_Y - 30);
        dispatchTouch(now, now + 20, MotionEvent.ACTION_MOVE, CTRL_CENTER_X, BAR_CENTER_Y);
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS);
        dispatchTouch(now, now + 500, MotionEvent.ACTION_UP, CTRL_CENTER_X, BAR_CENTER_Y);
        assertEquals(Boolean.TRUE, mExtraKeysView.readSpecialButton(SpecialButton.ALT, true));
        assertEquals(Boolean.TRUE, mExtraKeysView.readSpecialButton(SpecialButton.ALT, true));
        assertEquals(Boolean.FALSE, mExtraKeysView.readSpecialButton(SpecialButton.CTRL, true));

        mFiredKeys.clear();
        now = SystemClock.uptimeMillis();
        dispatchTouch(now, now, MotionEvent.ACTION_DOWN, BKSP_CENTER_X, BAR_CENTER_Y);
        dispatchTouch(now, now + 10, MotionEvent.ACTION_MOVE, BKSP_CENTER_X, BAR_CENTER_Y - 30);
        dispatchTouch(now, now + 20, MotionEvent.ACTION_MOVE, BKSP_CENTER_X, BAR_CENTER_Y);
        ShadowLooper.idleMainLooper(mExtraKeysView.getLongPressTimeout()
            + mExtraKeysView.getLongPressRepeatDelay() + 1, TimeUnit.MILLISECONDS);
        assertEquals(Arrays.asList("BKSP", "BKSP"), mFiredKeys);
        dispatchTouch(now, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, BKSP_CENTER_X, BAR_CENTER_Y);
        assertEquals(2, mFiredKeys.size());
    }

    @Test
    public void multiTouchChordingNeverSwitchesSessionEvenAfterFirstThumbLifts() {
        // Left thumb holds CTRL, right thumb lands on BKSP, left thumb lifts first,
        // then right thumb swipes shallow 15-deg horizontally on BKSP -> must fire END, never switch session.
        long t0 = SystemClock.uptimeMillis();
        int[] both = {0, 1};
        float[][] downBoth = {{CTRL_CENTER_X, BAR_CENTER_Y}, {BKSP_CENTER_X, BAR_CENTER_Y}};

        dispatchMultiTouch(t0, t0, MotionEvent.ACTION_DOWN,
            new int[]{0}, new float[][]{{CTRL_CENTER_X, BAR_CENTER_Y}});
        dispatchMultiTouch(t0, t0 + 16,
            MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), both, downBoth);
        // Primary pointer (CTRL) lifts first while secondary pointer (BKSP) remains down
        dispatchMultiTouch(t0, t0 + 32, MotionEvent.ACTION_POINTER_UP, both, downBoth);
        // Remaining pointer swipes shallowly right (+55px, -14px = 14.3 deg)
        dispatchMultiTouch(t0, t0 + 48, MotionEvent.ACTION_MOVE,
            new int[]{1}, new float[][]{{BKSP_CENTER_X + 20f, BAR_CENTER_Y - 5f}});
        dispatchMultiTouch(t0, t0 + 64, MotionEvent.ACTION_MOVE,
            new int[]{1}, new float[][]{{BKSP_CENTER_X + 55f, BAR_CENTER_Y - 14f}});
        dispatchMultiTouch(t0, t0 + 80, MotionEvent.ACTION_UP,
            new int[]{1}, new float[][]{{BKSP_CENTER_X + 55f, BAR_CENTER_Y - 14f}});

        assertEquals(0, mNextSessionCount.get());
        assertEquals(0, mPrevSessionCount.get());
        assertEquals(Arrays.asList("END"), mFiredKeys);
    }

    @Test
    public void longPressModifierLockAndAutoRepeatRejectSubsequentHorizontalSlip() {
        // 1) Hold CTRL past 220ms lock timeout, then slip right +85px -> CTRL stays locked, no session switch
        long t0 = SystemClock.uptimeMillis();
        dispatchTouch(t0, t0, MotionEvent.ACTION_DOWN, CTRL_CENTER_X, BAR_CENTER_Y);
        ShadowLooper.idleMainLooper(250, TimeUnit.MILLISECONDS);
        dispatchTouch(t0, t0 + 260, MotionEvent.ACTION_MOVE, CTRL_CENTER_X + 85f, BAR_CENTER_Y);
        dispatchTouch(t0, t0 + 280, MotionEvent.ACTION_UP, CTRL_CENTER_X + 85f, BAR_CENTER_Y);

        assertEquals(0, mNextSessionCount.get());
        assertEquals(Boolean.TRUE, mExtraKeysView.readSpecialButton(SpecialButton.CTRL, false));
        // Clear locked CTRL before next scenario
        assertEquals(Boolean.TRUE, mExtraKeysView.readSpecialButton(SpecialButton.CTRL, true));

        // 2) Hold BKSP past 400ms auto-repeat timeout, then slip right +85px -> repeats BKSP only, no switch
        long t1 = SystemClock.uptimeMillis() + 500;
        dispatchTouch(t1, t1, MotionEvent.ACTION_DOWN, BKSP_CENTER_X, BAR_CENTER_Y);
        ShadowLooper.idleMainLooper(520, TimeUnit.MILLISECONDS);
        dispatchTouch(t1, t1 + 540, MotionEvent.ACTION_MOVE, BKSP_CENTER_X + 85f, BAR_CENTER_Y);
        dispatchTouch(t1, t1 + 560, MotionEvent.ACTION_UP, BKSP_CENTER_X + 85f, BAR_CENTER_Y);

        assertEquals(0, mNextSessionCount.get());
        assertFalse("BKSP auto-repeat should have fired at least once", mFiredKeys.isEmpty());
        for (String key : mFiredKeys) {
            assertEquals("Slip after BKSP repeat must not fire any sub-key", "BKSP", key);
        }
    }

    @Test
    public void cancellationFocusLossAndHideStopRepeatsWithoutUnlockingCtrl() {
        long down = SystemClock.uptimeMillis();
        dispatchTouch(down, down, MotionEvent.ACTION_DOWN, CTRL_CENTER_X, BAR_CENTER_Y);
        ShadowLooper.idleMainLooper(mExtraKeysView.getSpecialButtonLockTimeout() + 1, TimeUnit.MILLISECONDS);
        dispatchTouch(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, CTRL_CENTER_X, BAR_CENTER_Y);

        assertRepeatStopsAt(mExtraKeysView::cancelActiveTouches);
        assertRepeatStopsAt(() -> mExtraKeysView.onWindowFocusChanged(false));
        mExtraKeysView.onWindowFocusChanged(true);
        assertRepeatStopsAt(() -> mPager.setVisibility(View.GONE));
    }

    private void assertRepeatStopsAt(Runnable cancel) {
        mFiredKeys.clear();
        long down = SystemClock.uptimeMillis();
        dispatchTouch(down, down, MotionEvent.ACTION_DOWN, BKSP_CENTER_X, BAR_CENTER_Y);
        ShadowLooper.idleMainLooper(mExtraKeysView.getLongPressTimeout()
            + 2L * mExtraKeysView.getLongPressRepeatDelay(), TimeUnit.MILLISECONDS);
        assertTrue(mFiredKeys.size() >= 2);
        int count = mFiredKeys.size();
        cancel.run();
        ShadowLooper.idleMainLooper(600, TimeUnit.MILLISECONDS);
        dispatchTouch(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, BKSP_CENTER_X, BAR_CENTER_Y);
        assertEquals(count, mFiredKeys.size());
        // Reading with auto-clear twice distinguishes a lock from a one-shot latch.
        assertEquals(Boolean.TRUE, mExtraKeysView.readSpecialButton(SpecialButton.CTRL, true));
        assertEquals(Boolean.TRUE, mExtraKeysView.readSpecialButton(SpecialButton.CTRL, true));
    }

    @Test
    public void cancellationDismissesSwipePopupAndDisarmsPendingModifierHold() {
        long down = SystemClock.uptimeMillis();
        dispatchTouch(down, down, MotionEvent.ACTION_DOWN, BKSP_CENTER_X, BAR_CENTER_Y);
        dispatchTouch(down, down + 16, MotionEvent.ACTION_MOVE, BKSP_CENTER_X, BAR_CENTER_Y - 32);
        assertTrue(isAnyPopupShowing());
        mExtraKeysView.cancelActiveTouches();
        assertFalse(isAnyPopupShowing());
        dispatchTouch(down, down + 32, MotionEvent.ACTION_UP, BKSP_CENTER_X, BAR_CENTER_Y - 32);
        assertTrue(mFiredKeys.isEmpty());

        down = SystemClock.uptimeMillis();
        dispatchTouch(down, down, MotionEvent.ACTION_DOWN, CTRL_CENTER_X, BAR_CENTER_Y);
        mExtraKeysView.cancelActiveTouches();
        ShadowLooper.idleMainLooper(600, TimeUnit.MILLISECONDS);
        dispatchTouch(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, CTRL_CENTER_X, BAR_CENTER_Y);
        assertEquals(Boolean.FALSE, mExtraKeysView.readSpecialButton(SpecialButton.CTRL, false));
    }

    @Test
    public void shortLeftAndRightSwipesDriveSymmetricSCurveStretch() {
        // Fixed physical pulls: 40px (toe), 100px (mid-ramp), 140px (upper ramp), all < 55% (220px)
        long t0 = SystemClock.uptimeMillis();
        dispatchTouch(t0, t0, MotionEvent.ACTION_DOWN, BKSP_CENTER_X, BAR_CENTER_Y);
        dispatchTouch(t0, t0 + 16, MotionEvent.ACTION_MOVE, BKSP_CENTER_X + 40f, BAR_CENTER_Y);
        float rightToe = mPager.getLastStartPull();
        dispatchTouch(t0, t0 + 32, MotionEvent.ACTION_MOVE, BKSP_CENTER_X + 100f, BAR_CENTER_Y);
        float rightMid = mPager.getLastStartPull();
        dispatchTouch(t0, t0 + 48, MotionEvent.ACTION_MOVE, BKSP_CENTER_X + 140f, BAR_CENTER_Y);
        float rightDeep = mPager.getLastStartPull();
        assertEquals(0, mPager.getScrollX());
        dispatchTouch(t0, t0 + 64, MotionEvent.ACTION_UP, BKSP_CENTER_X + 140f, BAR_CENTER_Y);

        long t1 = t0 + 500;
        dispatchTouch(t1, t1, MotionEvent.ACTION_DOWN, TAB_CENTER_X, BAR_CENTER_Y);
        dispatchTouch(t1, t1 + 16, MotionEvent.ACTION_MOVE, TAB_CENTER_X - 40f, BAR_CENTER_Y);
        float leftToe = mPager.getLastEndPull();
        dispatchTouch(t1, t1 + 32, MotionEvent.ACTION_MOVE, TAB_CENTER_X - 100f, BAR_CENTER_Y);
        float leftMid = mPager.getLastEndPull();
        dispatchTouch(t1, t1 + 48, MotionEvent.ACTION_MOVE, TAB_CENTER_X - 140f, BAR_CENTER_Y);
        float leftDeep = mPager.getLastEndPull();
        assertEquals(0, mPager.getScrollX());
        dispatchTouch(t1, t1 + 64, MotionEvent.ACTION_UP, TAB_CENTER_X - 140f, BAR_CENTER_Y);

        assertTrue("S-curve toe must stay gentle and mid-ramp rise steeply (toe=" + rightToe
            + ", mid=" + rightMid + ", deep=" + rightDeep + ")",
            rightToe > 0f && rightToe < 0.01f && rightMid > rightToe * 20f && rightDeep > rightMid);
        assertEquals(rightToe, leftToe, 1e-5f);
        assertEquals(rightMid, leftMid, 1e-5f);
        assertEquals(rightDeep, leftDeep, 1e-5f);
        assertEquals(1, mNextSessionCount.get());
        assertEquals(1, mPrevSessionCount.get());
        assertTrue(mFiredKeys.isEmpty());
    }

    @Test
    public void deepLeftPullPastFiftyFivePercentAnimatesCatchUpOpensPageOneAndRightSwipeReturnsCleanly() {
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));

        long t0 = SystemClock.uptimeMillis();
        dispatchTouch(t0, t0, MotionEvent.ACTION_DOWN, 360f, BAR_CENTER_Y);
        dispatchTouch(t0, t0 + 16, MotionEvent.ACTION_MOVE, 320f, BAR_CENTER_Y); // -40px
        dispatchTouch(t0, t0 + 32, MotionEvent.ACTION_MOVE, 160f, BAR_CENTER_Y); // -200px (50% < 55%, armed)
        assertEquals(1, mPager.hapticEvents.size());
        assertTrue(mPager.getLastEndPull() > 0.35f);
        assertEquals(0, mPager.getScrollX());

        // Cross 55% breakaway (220px): drag to x=120 (-240px) -> 2nd detent tick + 140ms catch-up
        dispatchTouch(t0, t0 + 48, MotionEvent.ACTION_MOVE, 120f, BAR_CENTER_Y);
        assertEquals(2, mPager.hapticEvents.size());
        assertEquals(0f, mPager.getLastEndPull(), 0f);
        assertTrue(mPager.isCatchUpAnimatorRunning());

        List<Integer> scrollSamples = new ArrayList<>();
        scrollSamples.add(mPager.getScrollX());
        for (int frame = 0; frame < 12; frame++) {
            ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS);
            scrollSamples.add(mPager.getScrollX());
        }
        assertEquals(0, (int) scrollSamples.get(0));
        assertEquals(240, (int) scrollSamples.get(scrollSamples.size() - 1));
        int intermediateFrames = 0;
        for (int i = 1; i < scrollSamples.size(); i++) {
            assertTrue(scrollSamples.get(i) >= scrollSamples.get(i - 1));
            if (scrollSamples.get(i) > 10 && scrollSamples.get(i) < 230) {
                intermediateFrames++;
            }
        }
        assertTrue("Expected smooth 60Hz catch-up frames, got: " + scrollSamples, intermediateFrames >= 4);

        // Release opens Page 1 (text input) without firing session switches or keys
        dispatchTouch(t0, t0 + 260, MotionEvent.ACTION_UP, 120f, BAR_CENTER_Y);
        ShadowChoreographer.setPaused(false);
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS);
        assertEquals(1, mPager.getCurrentItem());
        assertEquals(0, mNextSessionCount.get());
        assertEquals(0, mPrevSessionCount.get());
        assertTrue(mFiredKeys.isEmpty());

        // Right-swiping from the right half of Page 1 EditText returns smoothly to Page 0 without switching session
        long t1 = t0 + 1000;
        dispatchTouch(t1, t1, MotionEvent.ACTION_DOWN, 180f, BAR_CENTER_Y);
        dispatchTouch(t1, t1 + 16, MotionEvent.ACTION_MOVE, 240f, BAR_CENTER_Y);
        dispatchTouch(t1, t1 + 32, MotionEvent.ACTION_MOVE, 360f, BAR_CENTER_Y);
        dispatchTouch(t1, t1 + 48, MotionEvent.ACTION_UP, 360f, BAR_CENTER_Y);
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS);

        assertEquals("Right swipe anywhere on Page 1 must return to Page 0", 0, mPager.getCurrentItem());
        assertEquals("Returning from Page 1 must not trigger session switch", 0, mPrevSessionCount.get());
        assertEquals(0, mNextSessionCount.get());
        assertTrue(mFiredKeys.isEmpty());
    }

    @Test
    public void breakawayThenRetreatAnimatesSpringBackSmoothlyWithoutFiringNextSessionOrKey() {
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));

        long t0 = SystemClock.uptimeMillis();
        dispatchTouch(t0, t0, MotionEvent.ACTION_DOWN, 360f, BAR_CENTER_Y);
        dispatchTouch(t0, t0 + 16, MotionEvent.ACTION_MOVE, 320f, BAR_CENTER_Y);
        dispatchTouch(t0, t0 + 32, MotionEvent.ACTION_MOVE, 120f, BAR_CENTER_Y); // -240px -> breakaway
        for (int frame = 0; frame < 12; frame++) {
            ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS);
        }
        assertEquals(240, mPager.getScrollX());

        // Retreat right to -120px (30% <= 38%) -> spring-back to 0 without re-engaging EdgeEffect
        dispatchTouch(t0, t0 + 220, MotionEvent.ACTION_MOVE, 240f, BAR_CENTER_Y);
        assertTrue(mPager.isSpringAnimatorRunning());
        assertEquals(0f, mPager.getLastEndPull(), 0f);

        List<Integer> springSamples = new ArrayList<>();
        springSamples.add(mPager.getScrollX());
        for (int frame = 0; frame < 14; frame++) {
            ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS);
            if (frame == 2 && mPager.isSpringAnimatorRunning()) {
                dispatchTouch(t0, t0 + 268, MotionEvent.ACTION_MOVE, 242f, BAR_CENTER_Y);
                assertEquals(0f, mPager.getLastEndPull(), 0f);
            }
            springSamples.add(mPager.getScrollX());
        }

        assertEquals(240, (int) springSamples.get(0));
        assertEquals(0, (int) springSamples.get(springSamples.size() - 1));
        int intermediateFrames = 0;
        for (int i = 1; i < springSamples.size(); i++) {
            assertTrue(springSamples.get(i) <= springSamples.get(i - 1));
            if (springSamples.get(i) > 10 && springSamples.get(i) < 230) {
                intermediateFrames++;
            }
        }
        assertTrue("Expected smooth 60Hz spring-back frames, got: " + springSamples, intermediateFrames >= 5);

        dispatchTouch(t0, t0 + 460, MotionEvent.ACTION_UP, 240f, BAR_CENTER_Y);
        assertEquals(0, mPager.getCurrentItem());
        assertEquals(0, mPrevSessionCount.get());
        assertEquals(0, mNextSessionCount.get());
        assertTrue(mFiredKeys.isEmpty());
    }

    @Test
    public void unmappedDownSwipeOnUpOnlyKeyCancelsSilentlyWithoutPrimaryClick() {
        long t0 = SystemClock.uptimeMillis();
        dispatchTouch(t0, t0, MotionEvent.ACTION_DOWN, LEFT_CENTER_X, BAR_CENTER_Y);
        dispatchTouch(t0, t0 + 16, MotionEvent.ACTION_MOVE, LEFT_CENTER_X, BAR_CENTER_Y + 25f);
        dispatchTouch(t0, t0 + 32, MotionEvent.ACTION_UP, LEFT_CENTER_X, BAR_CENTER_Y + 25f);

        assertTrue("Swiping down on UP-only LEFT key must not fire LEFT: " + mFiredKeys, mFiredKeys.isEmpty());
        assertEquals(0, mNextSessionCount.get());
        assertEquals(0, mPrevSessionCount.get());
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

    private void reloadThreeRowMatrix() throws Exception {
        // 3 rows x 4 columns inside 400x132 (each row = 44px tall: row0 [0..44), row1 [44..88), row2 [88..132))
        ExtraKeysInfo threeRows = new ExtraKeysInfo(
            "["
                + "[{key: 'BKSP', nw: 'HOME', up: 'DEL', ne: 'END', sw: 'PGUP', se: 'PGDN'}, 'ESC', 'UP', 'PGUP'],"
                + "['TAB', {key: 'LEFT', nw: 'HOME', sw: {macro: 'CTRL LEFT', display: 'C-←'}}, 'DOWN', {key: 'RIGHT', ne: 'END', se: {macro: 'CTRL RIGHT', display: 'C-→'}}],"
                + "['CTRL', {key: '~', nw: '!', ne: '@', sw: '?', se: '%'}, {key: '-', nw: '(', ne: ')', sw: '<', se: '>'}, {key: '=', nw: '[', ne: ']', sw: '{', se: '}'}]"
                + "]",
            "default", ExtraKeysConstants.CONTROL_CHARS_ALIASES);
        mExtraKeysView.reload(threeRows, TOOLBAR_HEIGHT);
        mPager.measure(
            View.MeasureSpec.makeMeasureSpec(TOOLBAR_WIDTH, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(TOOLBAR_HEIGHT, View.MeasureSpec.EXACTLY));
        mPager.layout(0, 0, TOOLBAR_WIDTH, TOOLBAR_HEIGHT);
    }

    @Test
    public void multiRowToolbarKeepsLowerRowsFreeOfHorizontalCorridorAndBlocksPagerSwipes() throws Exception {
        reloadThreeRowMatrix();
        final float row1Y = 66f;
        final float row2Y = 110f;
        final float leftKeyX = 150f;
        final float rightKeyX = 350f;

        // 1) Row 1 LEFT: shallow 5.7-degree leftward swipe (-20, -2) snaps directly to HOME without corridor swallow
        long t0 = SystemClock.uptimeMillis();
        dispatchTouch(t0, t0, MotionEvent.ACTION_DOWN, leftKeyX, row1Y);
        dispatchTouch(t0, t0 + 16, MotionEvent.ACTION_MOVE, leftKeyX - 20f, row1Y - 2f);
        assertEquals("HOME", getShowingPopupText());
        dispatchTouch(t0, t0 + 32, MotionEvent.ACTION_UP, leftKeyX - 20f, row1Y - 2f);
        assertEquals(Arrays.asList("HOME"), mFiredKeys);
        assertEquals(0, mNextSessionCount.get());
        assertEquals(0, mPrevSessionCount.get());
        assertEquals(0, mPager.getCurrentItem());

        // 2) Row 1 RIGHT: shallow rightward swipe never switches session or opens Page 1
        mFiredKeys.clear();
        long t1 = t0 + 300;
        dispatchTouch(t1, t1, MotionEvent.ACTION_DOWN, rightKeyX, row1Y);
        dispatchTouch(t1, t1 + 16, MotionEvent.ACTION_MOVE, rightKeyX + 20f, row1Y + 2f);
        assertEquals("C-→", getShowingPopupText());
        dispatchTouch(t1, t1 + 32, MotionEvent.ACTION_MOVE, rightKeyX + 40f, row1Y + 3f);
        assertEquals(0f, mPager.getLastStartPull(), 0f);
        dispatchTouch(t1, t1 + 48, MotionEvent.ACTION_UP, rightKeyX + 40f, row1Y + 3f);
        assertEquals(Arrays.asList("CTRL RIGHT"), mFiredKeys);
        assertEquals(0, mNextSessionCount.get());
        assertEquals(0, mPrevSessionCount.get());

        // 3) Row 1 RIGHT: deep leftward pull past 55% of toolbar width never switches session or opens Page 1
        mFiredKeys.clear();
        long t2 = t1 + 300;
        dispatchTouch(t2, t2, MotionEvent.ACTION_DOWN, rightKeyX, row1Y);
        dispatchTouch(t2, t2 + 16, MotionEvent.ACTION_MOVE, rightKeyX - 240f, row1Y);
        dispatchTouch(t2, t2 + 32, MotionEvent.ACTION_UP, rightKeyX - 240f, row1Y);
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS);
        assertEquals("Lower row left drag must never open Page 1", 0, mPager.getCurrentItem());
        assertEquals(0, mNextSessionCount.get());
        assertEquals(0, mPrevSessionCount.get());
        assertEquals(0f, mPager.getLastEndPull(), 0f);
        assertTrue(mPager.hapticEvents.isEmpty());

        // 4) Row 2 '~': shallow horizontal right drag (+80px) triggers '@' corner instead of switching session
        mFiredKeys.clear();
        long t3 = t2 + 300;
        dispatchTouch(t3, t3, MotionEvent.ACTION_DOWN, leftKeyX, row2Y);
        dispatchTouch(t3, t3 + 16, MotionEvent.ACTION_MOVE, leftKeyX + 20f, row2Y - 2f);
        assertEquals("@", getShowingPopupText());
        dispatchTouch(t3, t3 + 32, MotionEvent.ACTION_MOVE, leftKeyX + 80f, row2Y - 4f);
        assertEquals(0f, mPager.getLastStartPull(), 0f);
        dispatchTouch(t3, t3 + 48, MotionEvent.ACTION_UP, leftKeyX + 80f, row2Y - 4f);
        assertEquals(Arrays.asList("@"), mFiredKeys);
        assertEquals(0, mNextSessionCount.get());
        assertEquals(0, mPrevSessionCount.get());

        // 5) Row 2 '=': deep leftward pull past 55% of toolbar width stays owned by '[' and never opens Page 1
        mFiredKeys.clear();
        long t4 = t3 + 300;
        dispatchTouch(t4, t4, MotionEvent.ACTION_DOWN, rightKeyX, row2Y);
        dispatchTouch(t4, t4 + 16, MotionEvent.ACTION_MOVE, rightKeyX - 240f, row2Y - 2f);
        dispatchTouch(t4, t4 + 32, MotionEvent.ACTION_UP, rightKeyX - 240f, row2Y - 2f);
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS);
        assertEquals("Bottom row left drag must never open Page 1", 0, mPager.getCurrentItem());
        assertEquals(Arrays.asList("["), mFiredKeys);
        assertEquals(0, mNextSessionCount.get());
        assertEquals(0, mPrevSessionCount.get());
        assertEquals(0f, mPager.getLastEndPull(), 0f);
        assertTrue(mPager.hapticEvents.isEmpty());
    }

    @Test
    public void multiRowToolbarRestrictsSessionAndTextInputSwipesToTopRowAndPreservesReloadTransitions() throws Exception {
        reloadThreeRowMatrix();
        final float row0Y = 22f;
        final float row2Y = 110f;

        // 1) Top row short left swipe -> next session + CLOCK_TICK, no popup flash or key misfire
        long t0 = SystemClock.uptimeMillis();
        dispatchTouch(t0, t0, MotionEvent.ACTION_DOWN, 350f, row0Y);
        dispatchTouch(t0, t0 + 20, MotionEvent.ACTION_MOVE, 330f, row0Y);
        assertFalse(isAnyPopupShowing());
        assertEquals(0, mKeyHapticCount.get());
        dispatchTouch(t0, t0 + 60, MotionEvent.ACTION_MOVE, 286f, row0Y);
        assertEquals(Arrays.asList(HapticFeedbackConstants.CLOCK_TICK), mPager.hapticEvents);
        dispatchTouch(t0, t0 + 120, MotionEvent.ACTION_UP, 286f, row0Y);
        assertEquals(1, mNextSessionCount.get());
        assertEquals(0, mPrevSessionCount.get());
        assertTrue(mFiredKeys.isEmpty());

        // 2) Top row short right swipe -> previous session
        mPager.hapticEvents.clear();
        long t1 = t0 + 400;
        dispatchTouch(t1, t1, MotionEvent.ACTION_DOWN, 50f, row0Y);
        dispatchTouch(t1, t1 + 60, MotionEvent.ACTION_MOVE, 114f, row0Y);
        dispatchTouch(t1, t1 + 120, MotionEvent.ACTION_UP, 114f, row0Y);
        assertEquals(1, mNextSessionCount.get());
        assertEquals(1, mPrevSessionCount.get());
        assertTrue(mFiredKeys.isEmpty());

        // 3) Top row diagonal corner swipe on BKSP still fires HOME cleanly
        long t2 = t1 + 400;
        dispatchTouch(t2, t2, MotionEvent.ACTION_DOWN, BKSP_CENTER_X, row0Y);
        dispatchTouch(t2, t2 + 16, MotionEvent.ACTION_MOVE, BKSP_CENTER_X - 16f, row0Y - 16f);
        assertEquals("HOME", getShowingPopupText());
        dispatchTouch(t2, t2 + 32, MotionEvent.ACTION_UP, BKSP_CENTER_X - 16f, row0Y - 16f);
        assertEquals(Arrays.asList("HOME"), mFiredKeys);

        // 4) Top row deep left pull (> 55%) opens Page 1; right swipe from anywhere on Page 1 returns cleanly
        mFiredKeys.clear();
        long t3 = t2 + 400;
        dispatchTouch(t3, t3, MotionEvent.ACTION_DOWN, 360f, row0Y);
        dispatchTouch(t3, t3 + 16, MotionEvent.ACTION_MOVE, 320f, row0Y);
        dispatchTouch(t3, t3 + 32, MotionEvent.ACTION_MOVE, 120f, row0Y);
        dispatchTouch(t3, t3 + 64, MotionEvent.ACTION_UP, 120f, row0Y);
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS);
        assertEquals(1, mPager.getCurrentItem());

        long t4 = t3 + 500;
        dispatchTouch(t4, t4, MotionEvent.ACTION_DOWN, 180f, row2Y);
        dispatchTouch(t4, t4 + 16, MotionEvent.ACTION_MOVE, 340f, row2Y);
        dispatchTouch(t4, t4 + 32, MotionEvent.ACTION_UP, 340f, row2Y);
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS);
        assertEquals(0, mPager.getCurrentItem());
        assertEquals(1, mPrevSessionCount.get());

        // 5) Reload back to single-row matrix -> lower y (row2Y) becomes eligible for horizontal swipes again
        ExtraKeysInfo singleRow = new ExtraKeysInfo(
            "[[{key: 'BKSP', nw: 'HOME', up: 'DEL', ne: 'END', sw: 'PGUP', se: 'PGDN'}, 'CTRL', 'LEFT', 'TAB']]",
            "default", ExtraKeysConstants.CONTROL_CHARS_ALIASES);
        mExtraKeysView.reload(singleRow, TOOLBAR_HEIGHT);
        mPager.measure(
            View.MeasureSpec.makeMeasureSpec(TOOLBAR_WIDTH, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(TOOLBAR_HEIGHT, View.MeasureSpec.EXACTLY));
        mPager.layout(0, 0, TOOLBAR_WIDTH, TOOLBAR_HEIGHT);

        long t5 = t4 + 500;
        dispatchTouch(t5, t5, MotionEvent.ACTION_DOWN, 50f, row2Y);
        dispatchTouch(t5, t5 + 60, MotionEvent.ACTION_MOVE, 114f, row2Y);
        dispatchTouch(t5, t5 + 120, MotionEvent.ACTION_UP, 114f, row2Y);
        assertEquals(2, mPrevSessionCount.get());
        assertTrue(mFiredKeys.isEmpty());
    }

    @Test
    public void holdingCtrlThenHoldingRepeatingKeyCancelsCtrlLockTimer() {
        assertRepeatingCtrlLeft(CTRL_CENTER_X, LEFT_CENTER_X);
    }

    @Test
    public void holdingLeftThenHoldingCtrlNeverArmsCtrlLockTimer() {
        assertRepeatingCtrlLeft(LEFT_CENTER_X, CTRL_CENTER_X);
    }

    private void assertRepeatingCtrlLeft(float first, float second) {
        long down = SystemClock.uptimeMillis();
        int secondIndex = 1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT;
        int[] both = {0, 1};
        float[][] positions = {{first, BAR_CENTER_Y}, {second, BAR_CENTER_Y}};
        dispatchTouch(down, down, MotionEvent.ACTION_DOWN, first, BAR_CENTER_Y);
        ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS);
        dispatchMultiTouch(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_POINTER_DOWN | secondIndex, both, positions);
        ShadowLooper.idleMainLooper(560, TimeUnit.MILLISECONDS);
        assertFalse("LEFT should repeat before either finger lifts", mFiredKeys.isEmpty());
        dispatchMultiTouch(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_POINTER_UP | secondIndex, both, positions);
        dispatchTouch(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, first, BAR_CENTER_Y);

        for (String key : mFiredKeys) assertEquals("LEFT", key);
        for (Boolean ctrl : mCtrlAtClick) assertTrue("Every LEFT repeat should be modified", ctrl);
        assertEquals(Boolean.FALSE, mExtraKeysView.readSpecialButton(SpecialButton.CTRL, false));
        tapKey(LEFT_CENTER_X);
        assertFalse(mCtrlAtClick.get(mCtrlAtClick.size() - 1));
    }

    @Test
    public void fingerInUnmappedDirectionDoesNotBlockStandaloneCtrlLock() {
        long down = SystemClock.uptimeMillis();
        int secondIndex = 1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT;
        int[] both = {0, 1};
        float[][] positions = {{LEFT_CENTER_X, BAR_CENTER_Y + 30}, {CTRL_CENTER_X, BAR_CENTER_Y}};
        dispatchTouch(down, down, MotionEvent.ACTION_DOWN, LEFT_CENTER_X, BAR_CENTER_Y);
        dispatchTouch(down, down + 10, MotionEvent.ACTION_MOVE, LEFT_CENTER_X, BAR_CENTER_Y + 30);
        dispatchMultiTouch(down, down + 20, MotionEvent.ACTION_POINTER_DOWN | secondIndex, both, positions);
        ShadowLooper.idleMainLooper(250, TimeUnit.MILLISECONDS);
        dispatchMultiTouch(down, down + 250, MotionEvent.ACTION_POINTER_UP | secondIndex, both, positions);
        dispatchTouch(down, down + 260, MotionEvent.ACTION_UP, LEFT_CENTER_X, BAR_CENTER_Y + 30);
        assertTrue(mFiredKeys.isEmpty());
        assertEquals(Boolean.TRUE, mExtraKeysView.readSpecialButton(SpecialButton.CTRL, true));
        assertEquals(Boolean.TRUE, mExtraKeysView.readSpecialButton(SpecialButton.CTRL, true));
    }

    @Test
    public void returningCtrlToCenterWhileAnotherFingerTargetsASwipeDoesNotRearmLock() {
        long down = SystemClock.uptimeMillis();
        int[] both = {0, 1};
        int secondIndex = 1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT;
        float[][] positions = {{CTRL_CENTER_X, BAR_CENTER_Y - 30}, {BKSP_CENTER_X, BAR_CENTER_Y}};
        dispatchTouch(down, down, MotionEvent.ACTION_DOWN, CTRL_CENTER_X, BAR_CENTER_Y);
        dispatchTouch(down, down + 10, MotionEvent.ACTION_MOVE, CTRL_CENTER_X, BAR_CENTER_Y - 30);
        assertEquals(Boolean.FALSE, mExtraKeysView.readSpecialButton(SpecialButton.CTRL, false));
        dispatchMultiTouch(down, down + 20, MotionEvent.ACTION_POINTER_DOWN | secondIndex, both, positions);
        positions[1][1] -= 30; // Aim at DEL rather than the center BKSP.
        dispatchMultiTouch(down, down + 30, MotionEvent.ACTION_MOVE, both, positions);
        positions[0][1] = BAR_CENTER_Y;
        dispatchMultiTouch(down, down + 40, MotionEvent.ACTION_MOVE, both, positions);
        ShadowLooper.idleMainLooper(560, TimeUnit.MILLISECONDS);
        dispatchMultiTouch(down, down + 560, MotionEvent.ACTION_POINTER_UP | secondIndex, both, positions);
        dispatchTouch(down, down + 570, MotionEvent.ACTION_UP, CTRL_CENTER_X, BAR_CENTER_Y);
        assertFalse(mFiredKeys.isEmpty());
        for (String key : mFiredKeys) assertEquals("DEL", key);
        for (Boolean ctrl : mCtrlAtClick) assertTrue(ctrl);
        assertEquals(Boolean.FALSE, mExtraKeysView.readSpecialButton(SpecialButton.CTRL, false));
    }
}
