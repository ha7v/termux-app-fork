package com.termux.app.terminal.io;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.app.Application;
import android.graphics.Paint;
import android.os.SystemClock;
import android.provider.Settings;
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

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * End-to-end Robolectric motion tests running the real
 * {@link TerminalToolbarViewPager} hosting a real {@link ExtraKeysView} on page 0 and a real
 * {@link EditText} on page 1.
 *
 * <p>All tests feed fixed physical touch trajectories (without mirroring production threshold
 * formulas) and assert strictly observable outcomes: fired keys, page switches,
 * real {@link PopupWindow} previews, haptic feedback and in-flight page positions.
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

    private TerminalToolbarViewPager mPager;
    private ExtraKeysView mExtraKeysView;
    private List<String> mFiredKeys;
    private final List<Boolean> mCtrlAtClick = new ArrayList<>();
    private AtomicInteger mKeyHapticCount;

    @Before
    public void setUp() throws Exception {
        Activity activity = Robolectric.buildActivity(Activity.class).create().start().resume().visible().get();
        Settings.System.putInt(activity.getContentResolver(), Settings.System.HAPTIC_FEEDBACK_ENABLED, 1);

        mFiredKeys = new ArrayList<>();
        mKeyHapticCount = new AtomicInteger();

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

        mPager = new TerminalToolbarViewPager(activity);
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
                    editText.setSingleLine();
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

    private void assertCornerSwipe(float x, float y, float dx, float dy, String popup, String key) {
        mFiredKeys.clear();
        int ticks = mKeyHapticCount.get();
        long down = SystemClock.uptimeMillis();
        dispatchTouch(down, down, MotionEvent.ACTION_DOWN, x, y);
        dispatchTouch(down, down + 16, MotionEvent.ACTION_MOVE, x + dx, y + dy);
        assertEquals(popup, getShowingPopupText());
        assertEquals(ticks + 1, mKeyHapticCount.get());
        assertEquals(0, mPager.getScrollX());
        dispatchTouch(down, down + 32, MotionEvent.ACTION_UP, x + dx, y + dy);
        assertFalse(isAnyPopupShowing());
        assertEquals(Arrays.asList(key), mFiredKeys);
        assertEquals(0, mPager.getCurrentItem());
        assertEquals(0, mPager.getScrollX());
    }

    @Test
    public void shallowSingleRowSwipesPreviewAndCommitAllFourCorners() {
        // 5.7 to 14 degrees on either side of the horizontal axis.
        assertCornerSwipe(BKSP_CENTER_X, BAR_CENTER_Y, 20f, -2f, "END", "END");
        assertCornerSwipe(BKSP_CENTER_X, BAR_CENTER_Y, 20f, 5f, "PGDN", "PGDN");
        assertCornerSwipe(TAB_CENTER_X, BAR_CENTER_Y, -20f, -5f, "HOME", "HOME");
        assertCornerSwipe(TAB_CENTER_X, BAR_CENTER_Y, -20f, 2f, "PGUP", "PGUP");
        assertCornerSwipe(TAB_CENTER_X, BAR_CENTER_Y, -300f, -30f, "HOME", "HOME");
    }

    @Test
    public void blankPageZeroNeverStartsAPagerDrag() throws Exception {
        mExtraKeysView.reload(new ExtraKeysInfo("[]", "default", ExtraKeysConstants.CONTROL_CHARS_ALIASES),
            TOOLBAR_HEIGHT);
        assertEquals(0, mExtraKeysView.getChildCount());
        long down = SystemClock.uptimeMillis();
        dispatchTouch(down, down, MotionEvent.ACTION_DOWN, 360f, BAR_CENTER_Y);
        dispatchTouch(down, down + 16, MotionEvent.ACTION_MOVE, 280f, BAR_CENTER_Y);
        dispatchTouch(down, down + 32, MotionEvent.ACTION_MOVE, 40f, BAR_CENTER_Y);
        assertEquals(0, mPager.getScrollX());
        dispatchTouch(down, down + 48, MotionEvent.ACTION_UP, 20f, BAR_CENTER_Y);
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS);
        assertEquals(0, mPager.getCurrentItem());
        assertEquals(0, mPager.getScrollX());
        assertTrue(mFiredKeys.isEmpty());
    }

    @Test
    public void flatTwentyDegreeCornerSwipeAndVerticalSlideAcrossEastStayOwnedByKey() {
        // 1) Flat 20-degree NE corner swipe on BKSP shooting past 60px: shows the END popup
        long t0 = SystemClock.uptimeMillis();
        dispatchTouch(t0, t0, MotionEvent.ACTION_DOWN, BKSP_CENTER_X, BAR_CENTER_Y);
        dispatchTouch(t0, t0 + 16, MotionEvent.ACTION_MOVE, BKSP_CENTER_X + 15f, BAR_CENTER_Y - 5.5f);
        assertEquals("END", getShowingPopupText());
        assertEquals(1, mKeyHapticCount.get());
        dispatchTouch(t0, t0 + 32, MotionEvent.ACTION_MOVE, BKSP_CENTER_X + 65f, BAR_CENTER_Y - 24f);
        assertEquals("END", getShowingPopupText());
        dispatchTouch(t0, t0 + 48, MotionEvent.ACTION_UP, BKSP_CENTER_X + 65f, BAR_CENTER_Y - 24f);

        assertFalse("PopupWindow must dismiss on release", isAnyPopupShowing());
        assertEquals(Arrays.asList("END"), mFiredKeys);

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
    public void shallowSwipeStillFiresAfterFirstChordFingerLifts() {
        // Left thumb holds CTRL, right thumb lands on BKSP, left thumb lifts first,
        // then right thumb swipes shallow 15-deg horizontally on BKSP -> must fire END.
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

        assertEquals(Arrays.asList("END"), mFiredKeys);
    }

    @Test
    public void longPressModifierLockAndAutoRepeatRejectSubsequentHorizontalSlip() {
        // 1) Hold CTRL past 220ms lock timeout, then slip right +85px -> CTRL stays locked
        long t0 = SystemClock.uptimeMillis();
        dispatchTouch(t0, t0, MotionEvent.ACTION_DOWN, CTRL_CENTER_X, BAR_CENTER_Y);
        ShadowLooper.idleMainLooper(250, TimeUnit.MILLISECONDS);
        dispatchTouch(t0, t0 + 260, MotionEvent.ACTION_MOVE, CTRL_CENTER_X + 85f, BAR_CENTER_Y);
        dispatchTouch(t0, t0 + 280, MotionEvent.ACTION_UP, CTRL_CENTER_X + 85f, BAR_CENTER_Y);

        assertEquals(Boolean.TRUE, mExtraKeysView.readSpecialButton(SpecialButton.CTRL, false));
        // Clear locked CTRL before next scenario
        assertEquals(Boolean.TRUE, mExtraKeysView.readSpecialButton(SpecialButton.CTRL, true));

        // 2) Hold BKSP past 400ms auto-repeat timeout, then slip right +85px -> repeats BKSP only
        long t1 = SystemClock.uptimeMillis() + 500;
        dispatchTouch(t1, t1, MotionEvent.ACTION_DOWN, BKSP_CENTER_X, BAR_CENTER_Y);
        ShadowLooper.idleMainLooper(520, TimeUnit.MILLISECONDS);
        dispatchTouch(t1, t1 + 540, MotionEvent.ACTION_MOVE, BKSP_CENTER_X + 85f, BAR_CENTER_Y);
        dispatchTouch(t1, t1 + 560, MotionEvent.ACTION_UP, BKSP_CENTER_X + 85f, BAR_CENTER_Y);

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
    public void pageOneRightDragTracksFingerAndReturnsFromAnywhereWithoutASelection() {
        for (float x : new float[]{36f, 180f, 270f}) {
            mPager.setCurrentItem(1, false);
            EditText input = mPager.findViewById(R.id.terminal_toolbar_text_input);
            input.setText(x == 180f ? "a long draft that can scroll horizontally without a selection" : "");
            input.setSelection(input.length());
            assertFalse(input.hasSelection());
            assertEquals(TOOLBAR_WIDTH, mPager.getScrollX());
            long down = SystemClock.uptimeMillis();
            dispatchTouch(down, down, MotionEvent.ACTION_DOWN, x, BAR_CENTER_Y);
            // Model Android 11+ cursor scrubbing, including an empty EditText.
            input.getParent().requestDisallowInterceptTouchEvent(true);
            dispatchTouch(down, down + 16, MotionEvent.ACTION_MOVE, x + 40f, BAR_CENTER_Y);
            dispatchTouch(down, down + 32, MotionEvent.ACTION_MOVE, x + 85f, BAR_CENTER_Y);
            int intermediate = mPager.getScrollX();
            assertTrue(intermediate > 0 && intermediate < TOOLBAR_WIDTH);
            dispatchTouch(down, down + 48, MotionEvent.ACTION_MOVE, x + 115f, BAR_CENTER_Y);
            assertTrue(mPager.getScrollX() > 0 && mPager.getScrollX() < intermediate);
            dispatchTouch(down, down + 64, MotionEvent.ACTION_UP, x + 120f, BAR_CENTER_Y);
            assertEquals(0, mPager.getCurrentItem());
            ShadowLooper.idleMainLooper(700, TimeUnit.MILLISECONDS);
            mPager.computeScroll();
            assertEquals(0, mPager.getScrollX());
            assertTrue(mFiredKeys.isEmpty());
        }
    }

    @Test
    public void pageOneLeavesLeftwardCursorDragsWithEditText() {
        mPager.setCurrentItem(1, false);
        EditText input = mPager.findViewById(R.id.terminal_toolbar_text_input);
        input.setText("edit this draft");
        List<Integer> actions = new ArrayList<>();
        input.setOnTouchListener((v, event) -> {
            actions.add(event.getActionMasked());
            return false;
        });
        long down = SystemClock.uptimeMillis();
        dispatchTouch(down, down, MotionEvent.ACTION_DOWN, 360f, BAR_CENTER_Y);
        dispatchTouch(down, down + 16, MotionEvent.ACTION_MOVE, 280f, BAR_CENTER_Y);
        dispatchTouch(down, down + 32, MotionEvent.ACTION_MOVE, 50f, BAR_CENTER_Y);
        dispatchTouch(down, down + 48, MotionEvent.ACTION_UP, 30f, BAR_CENTER_Y);
        assertEquals(Arrays.asList(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_MOVE,
            MotionEvent.ACTION_UP), actions);
        assertEquals(1, mPager.getCurrentItem());
        assertEquals(TOOLBAR_WIDTH, mPager.getScrollX());
    }

    @Test
    public void pageOneHonorsDisallowInterceptWhenEditingASelection() {
        mPager.setCurrentItem(1, false);
        EditText input = mPager.findViewById(R.id.terminal_toolbar_text_input);
        input.setText("edit this draft");
        long down = SystemClock.uptimeMillis();
        dispatchTouch(down, down, MotionEvent.ACTION_DOWN, 50f, BAR_CENTER_Y);
        input.setSelection(1, 5);
        input.getParent().requestDisallowInterceptTouchEvent(true);
        dispatchTouch(down, down + 16, MotionEvent.ACTION_MOVE, 160f, BAR_CENTER_Y);
        dispatchTouch(down, down + 32, MotionEvent.ACTION_MOVE, 350f, BAR_CENTER_Y);
        dispatchTouch(down, down + 48, MotionEvent.ACTION_UP, 360f, BAR_CENTER_Y);
        assertEquals(1, mPager.getCurrentItem());
        assertEquals(TOOLBAR_WIDTH, mPager.getScrollX());
    }

    @Test
    public void unmappedDownSwipeOnUpOnlyKeyCancelsSilentlyWithoutPrimaryClick() {
        long t0 = SystemClock.uptimeMillis();
        dispatchTouch(t0, t0, MotionEvent.ACTION_DOWN, LEFT_CENTER_X, BAR_CENTER_Y);
        dispatchTouch(t0, t0 + 16, MotionEvent.ACTION_MOVE, LEFT_CENTER_X, BAR_CENTER_Y + 25f);
        dispatchTouch(t0, t0 + 32, MotionEvent.ACTION_UP, LEFT_CENTER_X, BAR_CENTER_Y + 25f);

        assertTrue("Swiping down on UP-only LEFT key must not fire LEFT: " + mFiredKeys, mFiredKeys.isEmpty());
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
    public void shallowSwipesAndDeepLeftPullsBelongToKeysOnEveryRowEvenAfterReload() throws Exception {
        reloadThreeRowMatrix();
        assertCornerSwipe(50f, 22f, 20f, -2f, "END", "END");
        assertCornerSwipe(150f, 66f, -20f, -2f, "HOME", "HOME");
        assertCornerSwipe(350f, 66f, 20f, 5f, "C-→", "CTRL RIGHT");
        assertCornerSwipe(150f, 110f, 20f, -2f, "@", "@");
        assertCornerSwipe(350f, 110f, -20f, 5f, "{", "{");
        assertCornerSwipe(350f, 110f, -300f, -30f, "[", "[");

        mExtraKeysView.reload(new ExtraKeysInfo(
            "[[{key:'BKSP', nw:'HOME', up:'DEL', ne:'END', sw:'PGUP', se:'PGDN'},'CTRL','LEFT','TAB']]",
            "default", ExtraKeysConstants.CONTROL_CHARS_ALIASES), TOOLBAR_HEIGHT);
        mPager.measure(View.MeasureSpec.makeMeasureSpec(TOOLBAR_WIDTH, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(TOOLBAR_HEIGHT, View.MeasureSpec.EXACTLY));
        mPager.layout(0, 0, TOOLBAR_WIDTH, TOOLBAR_HEIGHT);
        assertCornerSwipe(50f, 110f, 20f, -2f, "END", "END");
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
