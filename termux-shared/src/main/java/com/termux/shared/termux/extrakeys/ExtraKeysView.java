package com.termux.shared.termux.extrakeys;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Paint;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.AttributeSet;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;

import java.util.Map;
import java.util.HashMap;
import java.util.stream.Collectors;

import android.view.HapticFeedbackConstants;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.GridLayout;
import android.widget.PopupWindow;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.button.MaterialButton;
import com.termux.shared.R;
import com.termux.shared.termux.terminal.io.TerminalExtraKeys;
import com.termux.shared.theme.ThemeUtils;

/**
 * A {@link View} showing extra keys (such as Escape, Ctrl, Alt) not normally available on an Android soft
 * keyboards.
 *
 * To use it, add following to a layout file and import it in your activity layout file or inflate
 * it with a {@link androidx.viewpager.widget.ViewPager}.:
 * {@code
 * <?xml version="1.0" encoding="utf-8"?>
 * <com.termux.shared.termux.extrakeys.ExtraKeysView xmlns:android="http://schemas.android.com/apk/res/android"
 *     android:id="@+id/extra_keys"
 *     style="?android:attr/buttonBarStyle"
 *     android:layout_width="match_parent"
 *     android:layout_height="match_parent"
 *     android:layout_alignParentBottom="true"
 *     android:orientation="horizontal" />
 * }
 *
 * Then in your activity, get its reference by a call to {@link android.app.Activity#findViewById(int)}
 * or {@link LayoutInflater#inflate(int, ViewGroup)} if using {@link androidx.viewpager.widget.ViewPager}.
 * Then call {@link #setExtraKeysViewClient(IExtraKeysView)} and pass it the implementation of
 * {@link IExtraKeysView} so that you can receive callbacks. You can also override other values set
 * in {@link ExtraKeysView#ExtraKeysView(Context, AttributeSet)} by calling the respective functions.
 * If you extend {@link ExtraKeysView}, you can also set them in the constructor, but do call super().
 *
 * After this you will have to make a call to {@link ExtraKeysView#reload(ExtraKeysInfo, float) and pass
 * it the {@link ExtraKeysInfo} to load and display the extra keys. Read its class javadocs for more
 * info on how to create it.
 *
 * Termux app defines the view in res/layout/view_terminal_toolbar_extra_keys and
 * inflates it in TerminalToolbarViewPager.instantiateItem() and sets the {@link ExtraKeysView} client
 * and calls {@link ExtraKeysView#reload(ExtraKeysInfo).
 * The {@link ExtraKeysInfo} is created by TermuxAppSharedProperties.setExtraKeys().
 * Then its got and the view height is adjusted in TermuxActivity.setTerminalToolbarHeight().
 * The client used is TermuxTerminalExtraKeys, which extends
 * {@link TerminalExtraKeys } to handle Termux app specific logic and
 * leave the rest to the super class.
 */
public final class ExtraKeysView extends GridLayout {

    /** The client for the {@link ExtraKeysView}. */
    public interface IExtraKeysView {

        /**
         * This is called by {@link ExtraKeysView} when a button is clicked. This is also called
         * for {@link #mRepetitiveKeys} and {@link ExtraKeyButton} that have a popup set.
         * However, this is not called for {@link #mSpecialButtons}, whose state can instead be read
         * via a call to {@link #readSpecialButton(SpecialButton, boolean)}.
         *
         * @param view The view that was clicked.
         * @param buttonInfo The {@link ExtraKeyButton} for the button that was clicked.
         *                   The button may be a {@link ExtraKeyButton#KEY_MACRO} set which can be
         *                   checked with a call to {@link ExtraKeyButton#isMacro()}.
         * @param button The {@link MaterialButton} that was clicked.
         */
        void onExtraKeyButtonClick(View view, ExtraKeyButton buttonInfo, MaterialButton button);

        /**
         * This is called by {@link ExtraKeysView} when a button is clicked so that the client
         * can perform any hepatic feedback. This is only called in the {@link MaterialButton.OnClickListener}
         * and not for every repeat. Its also called for {@link #mSpecialButtons}.
         *
         * @param view The view that was clicked.
         * @param buttonInfo The {@link ExtraKeyButton} for the button that was clicked.
         * @param button The {@link MaterialButton} that was clicked.
         * @return Return {@code true} if the client handled the feedback, otherwise {@code false}
         * so that {@link ExtraKeysView#performExtraKeyButtonHapticFeedback(View, ExtraKeyButton, MaterialButton)}
         * can handle it depending on system settings.
         */
        boolean performExtraKeyButtonHapticFeedback(View view, ExtraKeyButton buttonInfo, MaterialButton button);

    }


    private static final ExtraKeyDirection[] DIRECTIONS = ExtraKeyDirection.values();

    /** Defines the default value for {@link #mButtonTextColor} defined by current theme. */
    public static final int ATTR_BUTTON_TEXT_COLOR = R.attr.extraKeysButtonTextColor;
    /** Defines the default value for {@link #mButtonActiveTextColor} defined by current theme. */
    public static final int ATTR_BUTTON_ACTIVE_TEXT_COLOR = R.attr.extraKeysButtonActiveTextColor;
    /** Defines the default value for {@link #mButtonBackgroundColor} defined by current theme. */
    public static final int ATTR_BUTTON_BACKGROUND_COLOR = R.attr.extraKeysButtonBackgroundColor;
    /** Defines the default value for {@link #mButtonActiveBackgroundColor} defined by current theme. */
    public static final int ATTR_BUTTON_ACTIVE_BACKGROUND_COLOR = R.attr.extraKeysButtonActiveBackgroundColor;

    /** Defines the default fallback value for {@link #mButtonTextColor} if {@link #ATTR_BUTTON_TEXT_COLOR} is undefined. */
    public static final int DEFAULT_BUTTON_TEXT_COLOR = 0xFFFFFFFF;
    /** Defines the default fallback value for {@link #mButtonActiveTextColor} if {@link #ATTR_BUTTON_ACTIVE_TEXT_COLOR} is undefined. */
    public static final int DEFAULT_BUTTON_ACTIVE_TEXT_COLOR = 0xFF80DEEA;
    /** Defines the default fallback value for {@link #mButtonBackgroundColor} if {@link #ATTR_BUTTON_BACKGROUND_COLOR} is undefined. */
    public static final int DEFAULT_BUTTON_BACKGROUND_COLOR = 0x00000000;
    /** Defines the default fallback value for {@link #mButtonActiveBackgroundColor} if {@link #ATTR_BUTTON_ACTIVE_BACKGROUND_COLOR} is undefined. */
    public static final int DEFAULT_BUTTON_ACTIVE_BACKGROUND_COLOR = 0xFF7F7F7F;



    /** Defines the minimum allowed duration in milliseconds for {@link #mLongPressTimeout}. */
    public static final int MIN_LONG_PRESS_DURATION = 200;
    /** Defines the maximum allowed duration in milliseconds for {@link #mLongPressTimeout}. */
    public static final int MAX_LONG_PRESS_DURATION = 3000;
    /** Defines the fallback duration in milliseconds for {@link #mLongPressTimeout}. */
    public static final int FALLBACK_LONG_PRESS_DURATION = 400;

    /** Defines the minimum allowed duration in milliseconds for {@link #mLongPressRepeatDelay}. */
    public static final int MIN_LONG_PRESS__REPEAT_DELAY = 5;
    /** Defines the maximum allowed duration in milliseconds for {@link #mLongPressRepeatDelay}. */
    public static final int MAX_LONG_PRESS__REPEAT_DELAY = 2000;
    /** Defines the default duration in milliseconds for {@link #mLongPressRepeatDelay}. */
    public static final int DEFAULT_LONG_PRESS_REPEAT_DELAY = 80;

    /** Defines the minimum allowed duration in milliseconds for {@link #mSpecialButtonLockTimeout}. */
    public static final int MIN_SPECIAL_BUTTON_LOCK_DURATION = 100;
    /** Defines the default duration in milliseconds to hold a modifier special button to lock it. */
    public static final int DEFAULT_SPECIAL_BUTTON_LOCK_TIMEOUT = 220;



    /** The implementation of the {@link IExtraKeysView} that acts as a client for the {@link ExtraKeysView}. */
    protected IExtraKeysView mExtraKeysViewClient;

    /** The map for the {@link SpecialButton} and their {@link SpecialButtonState}. Defaults to
     * the one returned by {@link #getDefaultSpecialButtons(ExtraKeysView)}. */
    protected Map<SpecialButton, SpecialButtonState> mSpecialButtons;

    /** The keys for the {@link SpecialButton} added to {@link #mSpecialButtons}. This is automatically
     * set when the call to {@link #setSpecialButtons(Map)} is made. */
    protected Set<String> mSpecialButtonsKeys;


    /**
     * The list of keys for which auto repeat of key should be triggered if its extra keys button
     * is long pressed. This is done by calling {@link IExtraKeysView#onExtraKeyButtonClick(View, ExtraKeyButton, MaterialButton)}
     * every {@link #mLongPressRepeatDelay} seconds after {@link #mLongPressTimeout} has passed.
     * The default keys are defined by {@link ExtraKeysConstants#PRIMARY_REPETITIVE_KEYS}.
     */
    protected List<String> mRepetitiveKeys;


    /** The text color for the extra keys button. Defaults to {@link #DEFAULT_BUTTON_TEXT_COLOR}. */
    protected int mButtonTextColor;
    /** The text color for the extra keys button when its active.
     * Defaults to {@link #DEFAULT_BUTTON_ACTIVE_TEXT_COLOR}. */
    protected int mButtonActiveTextColor;
    /** The background color for the extra keys button. Defaults to {@link #DEFAULT_BUTTON_BACKGROUND_COLOR}. */
    protected int mButtonBackgroundColor;
    /** The background color for the extra keys button when its active. Defaults to
     * {@link #DEFAULT_BUTTON_ACTIVE_BACKGROUND_COLOR}. */
    protected int mButtonActiveBackgroundColor;

    /** Defines whether text for the extra keys button should be all capitalized automatically. */
    protected boolean mButtonTextAllCaps = true;

    /** Layout spec controlling directional corner sub-label convergence. */
    @NonNull
    protected ExtraKeySubLabelLayout.Spec mSubLabelLayoutSpec = ExtraKeySubLabelLayout.Spec.DEFAULT;

    /**
     * Horizontal {@code |dx| / |dy|} corridor ratio yielded to a hosting toolbar pager before
     * activating directional corner swipes ({@code <= 0} disables yielding).
     */
    protected float mHorizontalSwipeCorridorRatio = 0f;

    /**
     * When {@code true} and the matrix has multiple rows, only the bottom row yields the
     * horizontal corridor to the hosting toolbar pager; upper rows keep full 360° directional
     * snapping without a horizontal dead corridor.
     */
    protected boolean mHorizontalSwipeBottomRowOnly = false;

    private int mMatrixRowCount = 0;


    /**
     * Defines the duration in milliseconds before a press turns into a long press. The default
     * duration used is the one returned by a call to {@link ViewConfiguration#getLongPressTimeout()}
     * which will return the system defined duration which can be changed in accessibility settings.
     * The duration must be in between {@link #MIN_LONG_PRESS_DURATION} and {@link #MAX_LONG_PRESS_DURATION},
     * otherwise {@link #FALLBACK_LONG_PRESS_DURATION} is used.
     */
    protected int mLongPressTimeout;

    /**
     * Defines the duration in milliseconds for the delay between trigger of each repeat of
     * {@link #mRepetitiveKeys}. The default value is defined by {@link #DEFAULT_LONG_PRESS_REPEAT_DELAY}.
     * The duration must be in between {@link #MIN_LONG_PRESS__REPEAT_DELAY} and
     * {@link #MAX_LONG_PRESS__REPEAT_DELAY}, otherwise {@link #DEFAULT_LONG_PRESS_REPEAT_DELAY} is used.
     */
    protected int mLongPressRepeatDelay;

    /**
     * Defines the duration in milliseconds to hold a modifier {@link SpecialButton} before it
     * locks active. Kept shorter than {@link #mLongPressTimeout} so locking feels snappy without
     * affecting auto-repeat delay on repetitive keys.
     */
    protected int mSpecialButtonLockTimeout;


    /** Manhattan distance (in dp) from touch-down required to activate a directional swipe key. */
    public static final float SWIPE_ENTER_DISTANCE_DP = 16f;
    /** Manhattan distance (in dp) below which an active swipe returns to the center key (hysteresis). */
    public static final float SWIPE_EXIT_DISTANCE_DP = 10f;


    /** The popup window shown when a directional swipe key is active. */
    protected PopupWindow mPopupWindow;
    protected MaterialButton mPopupButton;
    @Nullable
    private View mPopupAnchorView;
    @Nullable
    private ExtraKeyButton mPopupExtraButton;

    protected ScheduledExecutorService mScheduledExecutor;
    protected Handler mHandler;
    protected SpecialButtonsLongHoldRunnable mSpecialButtonsLongHoldRunnable;
    protected int mLongPressCount;

    private final List<ButtonPressSession> mButtonSessions = new ArrayList<>();
    private boolean mMultiTouchObserved;

    @Nullable
    private String mDangerKey;


    public ExtraKeysView(Context context, AttributeSet attrs) {
        super(context, attrs);

        // Let each button own its pointer for the lifetime of a multi-finger chord.
        setMotionEventSplittingEnabled(true);
        setRepetitiveKeys(ExtraKeysConstants.PRIMARY_REPETITIVE_KEYS);
        setSpecialButtons(getDefaultSpecialButtons(this));

        setButtonColors(
            ThemeUtils.getSystemAttrColor(context, ATTR_BUTTON_TEXT_COLOR, DEFAULT_BUTTON_TEXT_COLOR),
            ThemeUtils.getSystemAttrColor(context, ATTR_BUTTON_ACTIVE_TEXT_COLOR, DEFAULT_BUTTON_ACTIVE_TEXT_COLOR),
            ThemeUtils.getSystemAttrColor(context, ATTR_BUTTON_BACKGROUND_COLOR, DEFAULT_BUTTON_BACKGROUND_COLOR),
            ThemeUtils.getSystemAttrColor(context, ATTR_BUTTON_ACTIVE_BACKGROUND_COLOR, DEFAULT_BUTTON_ACTIVE_BACKGROUND_COLOR));

        setLongPressTimeout(ViewConfiguration.getLongPressTimeout());
        setLongPressRepeatDelay(DEFAULT_LONG_PRESS_REPEAT_DELAY);
        setSpecialButtonLockTimeout(DEFAULT_SPECIAL_BUTTON_LOCK_TIMEOUT);
    }


    /** Get {@link #mExtraKeysViewClient}. */
    public IExtraKeysView getExtraKeysViewClient() {
        return mExtraKeysViewClient;
    }

    /** Set {@link #mExtraKeysViewClient}. */
    public void setExtraKeysViewClient(IExtraKeysView extraKeysViewClient) {
        mExtraKeysViewClient = extraKeysViewClient;
    }


    /** Get {@link #mRepetitiveKeys}. */
    public List<String> getRepetitiveKeys() {
        if (mRepetitiveKeys == null) return null;
        return mRepetitiveKeys.stream().map(String::new).collect(Collectors.toList());
    }

    /** Set {@link #mRepetitiveKeys}. Must not be {@code null}. */
    public void setRepetitiveKeys(@NonNull List<String> repetitiveKeys) {
        mRepetitiveKeys = repetitiveKeys;
    }


    /** Get {@link #mSpecialButtons}. */
    public Map<SpecialButton, SpecialButtonState> getSpecialButtons() {
        if (mSpecialButtons == null) return null;
        return mSpecialButtons.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    /** Get {@link #mSpecialButtonsKeys}. */
    public Set<String> getSpecialButtonsKeys() {
        if (mSpecialButtonsKeys == null) return null;
        return mSpecialButtonsKeys.stream().map(String::new).collect(Collectors.toSet());
    }

    /** Set {@link #mSpecialButtonsKeys}. Must not be {@code null}. */
    public void setSpecialButtons(@NonNull Map<SpecialButton, SpecialButtonState> specialButtons) {
        mSpecialButtons = specialButtons;
        mSpecialButtonsKeys = this.mSpecialButtons.keySet().stream().map(SpecialButton::getKey).collect(Collectors.toSet());
    }


    /**
     * Set the {@link ExtraKeysView} button colors.
     *
     * @param buttonTextColor The value for {@link #mButtonTextColor}.
     * @param buttonActiveTextColor The value for {@link #mButtonActiveTextColor}.
     * @param buttonBackgroundColor The value for {@link #mButtonBackgroundColor}.
     * @param buttonActiveBackgroundColor The value for {@link #mButtonActiveBackgroundColor}.
     */
    public void setButtonColors(int buttonTextColor, int buttonActiveTextColor, int buttonBackgroundColor, int buttonActiveBackgroundColor) {
        mButtonTextColor = buttonTextColor;
        mButtonActiveTextColor = buttonActiveTextColor;
        mButtonBackgroundColor = buttonBackgroundColor;
        mButtonActiveBackgroundColor = buttonActiveBackgroundColor;
    }


    /** Get {@link #mButtonTextColor}. */
    public int getButtonTextColor() {
        return mButtonTextColor;
    }

    /** Set {@link #mButtonTextColor}. */
    public void setButtonTextColor(int buttonTextColor) {
        mButtonTextColor = buttonTextColor;
    }

    /**
     * Update {@link #mButtonTextColor} and recolor existing button views and any visible preview
     * popup in place without rebuilding the grid or interrupting active touch/press sessions.
     */
    public void updateButtonTextColorInPlace(int buttonTextColor) {
        mButtonTextColor = buttonTextColor;
        for (int i = 0; i < mButtonSessions.size(); i++) {
            ButtonPressSession session = mButtonSessions.get(i);
            ExtraKeyButton info = session.primaryButtonInfo;
            ExtraKeyButtonView view = session.buttonView;
            view.setSubLabelColors(mButtonTextColor, mButtonActiveTextColor);
            if (isSpecialButton(info)) {
                SpecialButtonState state = getSpecialButtonStateByName(info.getKey());
                if (state == null || !state.isActive()) {
                    view.setTextColor(mButtonTextColor);
                }
            } else {
                view.setTextColor(isDangerKeyByName(info.getKey())
                    ? ExtraKeyButtonView.DANGER_TEXT_COLOR
                    : mButtonTextColor);
            }
        }
        if (mPopupButton != null && mPopupExtraButton != null) {
            applyPopupButtonStyle(mPopupButton, mPopupExtraButton);
        }
    }


    /** Get {@link #mButtonActiveTextColor}. */
    public int getButtonActiveTextColor() {
        return mButtonActiveTextColor;
    }

    /** Set {@link #mButtonActiveTextColor}. */
    public void setButtonActiveTextColor(int buttonActiveTextColor) {
        mButtonActiveTextColor = buttonActiveTextColor;
    }


    /** Get {@link #mButtonBackgroundColor}. */
    public int getButtonBackgroundColor() {
        return mButtonBackgroundColor;
    }

    /** Set {@link #mButtonBackgroundColor}. */
    public void setButtonBackgroundColor(int buttonBackgroundColor) {
        mButtonBackgroundColor = buttonBackgroundColor;
    }


    /** Get {@link #mButtonActiveBackgroundColor}. */
    public int getButtonActiveBackgroundColor() {
        return mButtonActiveBackgroundColor;
    }

    /** Set {@link #mButtonActiveBackgroundColor}. */
    public void setButtonActiveBackgroundColor(int buttonActiveBackgroundColor) {
        mButtonActiveBackgroundColor = buttonActiveBackgroundColor;
    }

    /** Set {@link #mButtonTextAllCaps}. */
    public void setButtonTextAllCaps(boolean buttonTextAllCaps) {
        mButtonTextAllCaps = buttonTextAllCaps;
    }

    /**
     * Configure directional corner sub-label spread ({@code 0.0} compact .. {@code 1.0}
     * edge-hugging, default {@code 0.75}) and update any currently mounted buttons.
     */
    public void setSubLabelCornerSpread(float spread) {
        mSubLabelLayoutSpec = ExtraKeySubLabelLayout.Spec.fromSpread(spread);
        for (int i = 0; i < mButtonSessions.size(); i++) {
            mButtonSessions.get(i).buttonView.setSubLabelLayoutSpec(mSubLabelLayoutSpec);
        }
    }

    /**
     * Configure the pure-horizontal {@code |dx| / |dy|} corridor ratio reserved for a hosting
     * toolbar pager (e.g. {@code 3.0f} = ±18.4°). Pass {@code <= 0} to disable yielding.
     */
    public void setHorizontalSwipeCorridorRatio(float ratio) {
        mHorizontalSwipeCorridorRatio = (Float.isFinite(ratio) && ratio > 0f) ? ratio : 0f;
        syncHorizontalSwipeCorridors();
    }

    /**
     * Restrict horizontal pager swipe yielding to the bottom row when multiple rows are present.
     * Single-row and empty matrices remain fully eligible.
     */
    public void setHorizontalSwipeBottomRowOnly(boolean bottomRowOnly) {
        if (mHorizontalSwipeBottomRowOnly == bottomRowOnly) {
            return;
        }
        mHorizontalSwipeBottomRowOnly = bottomRowOnly;
        syncHorizontalSwipeCorridors();
    }

    /**
     * Determine whether a touch starting at view-local coordinates {@code (x, y)} belongs to a
     * row eligible for horizontal toolbar pager swipes.
     */
    public boolean isHorizontalSwipeEligibleAt(float x, float y) {
        if (!mHorizontalSwipeBottomRowOnly || mMatrixRowCount <= 1 || mButtonSessions.isEmpty()) {
            return true;
        }
        int bottomRowTop = Integer.MAX_VALUE;
        for (int i = 0; i < mButtonSessions.size(); i++) {
            ButtonPressSession session = mButtonSessions.get(i);
            ExtraKeyButtonView button = session.buttonView;
            int left = button.getLeft();
            int top = button.getTop();
            int right = button.getRight();
            int bottom = button.getBottom();
            if (right > left && bottom > top) {
                if (session.rowIndex == mMatrixRowCount - 1 && top < bottomRowTop) {
                    bottomRowTop = top;
                }
                if (x >= left && x < right && y >= top && y < bottom) {
                    return isRowEligibleForHorizontalSwipe(session.rowIndex);
                }
            }
        }
        if (bottomRowTop != Integer.MAX_VALUE) {
            return y >= bottomRowTop;
        }
        int height = getHeight();
        if (height <= 0) {
            return true;
        }
        return y >= height * (mMatrixRowCount - 1f) / mMatrixRowCount;
    }

    private boolean isRowEligibleForHorizontalSwipe(int rowIndex) {
        if (!mHorizontalSwipeBottomRowOnly || mMatrixRowCount <= 1) {
            return true;
        }
        return rowIndex == mMatrixRowCount - 1;
    }

    private float getHorizontalCorridorRatioForRow(int rowIndex) {
        return isRowEligibleForHorizontalSwipe(rowIndex) ? mHorizontalSwipeCorridorRatio : 0f;
    }

    private void syncHorizontalSwipeCorridors() {
        for (int i = 0; i < mButtonSessions.size(); i++) {
            ButtonPressSession session = mButtonSessions.get(i);
            session.swipeTracker.setHorizontalCorridorRatio(getHorizontalCorridorRatioForRow(session.rowIndex));
        }
    }


    /** Get {@link #mLongPressTimeout}. */
    public int getLongPressTimeout() {
        return mLongPressTimeout;
    }

    /** Set {@link #mLongPressTimeout}. */
    public void setLongPressTimeout(int longPressDuration) {
        if (longPressDuration >= MIN_LONG_PRESS_DURATION && longPressDuration <= MAX_LONG_PRESS_DURATION) {
            mLongPressTimeout = longPressDuration;
        } else {
            mLongPressTimeout = FALLBACK_LONG_PRESS_DURATION;
        }
    }

    /** Get {@link #mLongPressRepeatDelay}. */
    public int getLongPressRepeatDelay() {
        return mLongPressRepeatDelay;
    }

    /** Set {@link #mLongPressRepeatDelay}. */
    public void setLongPressRepeatDelay(int longPressRepeatDelay) {
        if (longPressRepeatDelay >= MIN_LONG_PRESS__REPEAT_DELAY && longPressRepeatDelay <= MAX_LONG_PRESS__REPEAT_DELAY) {
            mLongPressRepeatDelay = longPressRepeatDelay;
        } else {
            mLongPressRepeatDelay = DEFAULT_LONG_PRESS_REPEAT_DELAY;
        }
    }

    /** Get {@link #mSpecialButtonLockTimeout}. */
    public int getSpecialButtonLockTimeout() {
        return mSpecialButtonLockTimeout;
    }

    /** Set {@link #mSpecialButtonLockTimeout}. */
    public void setSpecialButtonLockTimeout(int lockTimeout) {
        if (lockTimeout >= MIN_SPECIAL_BUTTON_LOCK_DURATION && lockTimeout <= MAX_LONG_PRESS_DURATION) {
            mSpecialButtonLockTimeout = lockTimeout;
        } else {
            mSpecialButtonLockTimeout = DEFAULT_SPECIAL_BUTTON_LOCK_TIMEOUT;
        }
    }


    /** Get the default map that can be used for {@link #mSpecialButtons}. */
    @NonNull
    public Map<SpecialButton, SpecialButtonState> getDefaultSpecialButtons(ExtraKeysView extraKeysView) {
        return new HashMap<SpecialButton, SpecialButtonState>() {{
            put(SpecialButton.CTRL, new SpecialButtonState(extraKeysView));
            put(SpecialButton.ALT, new SpecialButtonState(extraKeysView));
            put(SpecialButton.SHIFT, new SpecialButtonState(extraKeysView));
            put(SpecialButton.FN, new SpecialButtonState(extraKeysView));
        }};
    }



    /**
     * Reload this instance of {@link ExtraKeysView} with the info passed in {@code extraKeysInfo}.
     *
     * @param extraKeysInfo The {@link ExtraKeysInfo} that defines the necessary info for the extra keys.
     * @param heightPx The height in pixels of the parent surrounding the {@link ExtraKeysView}. It must
     *                 be a single child.
     */
    @SuppressLint("ClickableViewAccessibility")
    public void reload(ExtraKeysInfo extraKeysInfo, float heightPx) {
        if (extraKeysInfo == null)
            return;

        releaseAllButtonSessions();
        mButtonSessions.clear();

        for (SpecialButtonState state : mSpecialButtons.values()) {
            state.setIsCreated(false);
            state.buttons = new ArrayList<>();
            state.subLabelButtons = new ArrayList<>();
        }

        removeAllViews();

        ExtraKeyButton[][] buttons = extraKeysInfo.getMatrix();
        mMatrixRowCount = buttons.length;

        setRowCount(buttons.length);
        setColumnCount(maximumLength(buttons));

        float density = getResources().getDisplayMetrics().density;
        float swipeEnterPx = SWIPE_ENTER_DISTANCE_DP * density;
        float swipeExitPx = SWIPE_EXIT_DISTANCE_DP * density;

        for (int row = 0; row < buttons.length; row++) {
            for (int col = 0; col < buttons[row].length; col++) {
                final ExtraKeyButton buttonInfo = buttons[row][col];

                final ExtraKeyButtonView button;
                if (isSpecialButton(buttonInfo)) {
                    MaterialButton special = createSpecialButton(buttonInfo.getKey(), true);
                    if (special == null) return;
                    button = (ExtraKeyButtonView) special;
                } else {
                    button = new ExtraKeyButtonView(getContext(), null, android.R.attr.buttonBarButtonStyle);
                }

                registerSwipeSpecialButtons(buttonInfo, button);

                boolean hasUpOnlyVertical = buttonInfo.getSwipeKey(ExtraKeyDirection.UP) != null
                    && buttonInfo.getSwipeKey(ExtraKeyDirection.SOUTH_WEST) == null
                    && buttonInfo.getSwipeKey(ExtraKeyDirection.SOUTH_EAST) == null;

                button.setText(buttonInfo.getDisplay());
                button.setTextColor(isSpecialButton(buttonInfo)
                    ? button.getCurrentTextColor()
                    : (isDangerKeyByName(buttonInfo.getKey()) ? ExtraKeyButtonView.DANGER_TEXT_COLOR : mButtonTextColor));
                button.setAllCaps(mButtonTextAllCaps);
                button.setPadding(0, hasUpOnlyVertical ? Math.round(3f * density) : 0, 0, 0);
                button.setExtraKeyButtonInfo(buttonInfo);
                button.setSubLabelColors(mButtonTextColor, mButtonActiveTextColor);
                button.setSubLabelAllCaps(mButtonTextAllCaps);
                button.setSubLabelLayoutSpec(mSubLabelLayoutSpec);
                button.setActiveSpecialKeyChecker(this::isSpecialKeyActiveByName);
                button.setLockedSpecialKeyChecker(this::isSpecialKeyLockedByName);
                button.setDangerKeyChecker(this::isDangerKeyByName);

                button.setOnClickListener(view -> {
                    performExtraKeyButtonHapticFeedback(view, buttonInfo, button);
                    onAnyExtraKeyButtonClick(view, buttonInfo, button);
                });

                final ButtonPressSession session = new ButtonPressSession(
                    button, buttonInfo, row,
                    new ExtraKeySwipeTracker(swipeEnterPx, swipeExitPx, getHorizontalCorridorRatioForRow(row)));
                mButtonSessions.add(session);

                button.setOnTouchListener((view, event) -> handleButtonTouch(session, event));

                LayoutParams param = new GridLayout.LayoutParams();
                param.width = 0;
                if (Build.VERSION.SDK_INT == Build.VERSION_CODES.LOLLIPOP) {
                    param.height = (int) (heightPx + 0.5);
                } else {
                    param.height = 0;
                }
                param.setMargins(0, 0, 0, 0);
                param.columnSpec = GridLayout.spec(col, GridLayout.FILL, 1.f);
                param.rowSpec = GridLayout.spec(row, GridLayout.FILL, 1.f);
                button.setLayoutParams(param);

                addView(button);
            }
        }
    }

    private void registerSwipeSpecialButtons(@NonNull ExtraKeyButton buttonInfo,
                                             @NonNull ExtraKeyButtonView hostButton) {
        if (!buttonInfo.hasAnySwipeKey()) return;
        for (ExtraKeyDirection dir : DIRECTIONS) {
            ExtraKeyButton sub = buttonInfo.getSwipeKey(dir);
            if (sub != null && isSpecialButton(sub)) {
                SpecialButtonState state = mSpecialButtons.get(SpecialButton.valueOf(sub.getKey()));
                if (state != null) {
                    state.setIsCreated(true);
                    if (!state.subLabelButtons.contains(hostButton)) {
                        state.subLabelButtons.add(hostButton);
                    }
                }
            }
        }
    }

    @Nullable
    private SpecialButtonState getSpecialButtonStateByName(@Nullable String keyName) {
        if (keyName == null || !mSpecialButtonsKeys.contains(keyName)) return null;
        return mSpecialButtons.get(SpecialButton.valueOf(keyName));
    }

    private boolean isSpecialKeyActiveByName(@NonNull String keyName) {
        SpecialButtonState state = getSpecialButtonStateByName(keyName);
        return state != null && state.isActive();
    }

    private boolean isSpecialKeyLockedByName(@NonNull String keyName) {
        SpecialButtonState state = getSpecialButtonStateByName(keyName);
        return state != null && state.isLocked;
    }

    private boolean isDangerKeyByName(@NonNull String keyName) {
        return mDangerKey != null && mDangerKey.equals(keyName);
    }

    /**
     * Emphasize a key (whether primary button or swipe sub-label) in danger red, or pass
     * {@code null} to clear the emphasis.
     */
    public void setDangerKey(@Nullable String keyName) {
        mDangerKey = keyName;
        for (int i = 0; i < mButtonSessions.size(); i++) {
            ButtonPressSession session = mButtonSessions.get(i);
            ExtraKeyButton info = session.primaryButtonInfo;
            ExtraKeyButtonView view = session.buttonView;
            if (!isSpecialButton(info)) {
                boolean primaryDanger = isDangerKeyByName(info.getKey());
                view.setTextColor(primaryDanger ? ExtraKeyButtonView.DANGER_TEXT_COLOR : mButtonTextColor);
            }
            view.invalidate();
        }
        if (mPopupButton != null && mPopupExtraButton != null) {
            applyPopupButtonStyle(mPopupButton, mPopupExtraButton);
        }
    }

    private int countActiveButtonSessions() {
        int active = 0;
        for (int i = 0; i < mButtonSessions.size(); i++) {
            if (mButtonSessions.get(i).activePointerId != MotionEvent.INVALID_POINTER_ID) {
                active++;
            }
        }
        return active;
    }

    private boolean handleButtonTouch(@NonNull ButtonPressSession session, @NonNull MotionEvent event) {
        int action = event.getActionMasked();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                if (session.activePointerId != MotionEvent.INVALID_POINTER_ID) session.releaseTouchState();
                session.activePointerId = event.getPointerId(0);
                if (countActiveButtonSessions() > 1) mMultiTouchObserved = true;
                session.setCenterHighlighted(true);
                session.buttonView.setActiveSwipeDirection(null);
                dismissPopupIfAnchoredTo(session.buttonView);
                session.swipeTracker.onDown(event.getX(0), event.getY(0));
                session.startScheduledForButton(session.primaryButtonInfo, true);
                break;

            case MotionEvent.ACTION_MOVE:
            case MotionEvent.ACTION_POINTER_UP:
            case MotionEvent.ACTION_UP:
                if (session.activePointerId == MotionEvent.INVALID_POINTER_ID) break;
                int idx = event.findPointerIndex(session.activePointerId);
                if (idx < 0 || (action != MotionEvent.ACTION_MOVE && idx != event.getActionIndex())) break;
                // A fast flick may cross a threshold only in the last sample before release.
                boolean releasing = action != MotionEvent.ACTION_MOVE;
                updateButtonTouch(session, event.getX(idx), event.getY(idx), releasing);
                if (releasing) completeButtonTouch(session);
                break;

            case MotionEvent.ACTION_CANCEL:
                session.releaseTouchState();
                break;
        }
        return true;
    }

    private void updateButtonTouch(ButtonPressSession session, float x, float y, boolean releasing) {
        ExtraKeyButtonView button = session.buttonView;
        boolean allowHorizontalYield = !mMultiTouchObserved && countActiveButtonSessions() <= 1;
        ExtraKeySwipeTracker.MoveResult move = session.swipeTracker.onMove(
            x, y, session.primaryButtonInfo, allowHorizontalYield);
        if (!releasing && move.lockParentIntercept && !session.disallowingParentIntercept) {
            session.disallowingParentIntercept = true;
            syncParentDisallowIntercept();
        }
        // An unmapped direction or horizontal yield also leaves center, but has a null direction.
        if (!move.directionChanged && move.inCenter == session.centerHighlighted) return;
        if (releasing) {
            if (move.directionChanged && move.activeDirection != null) {
                ExtraKeyButton swipeButton = session.primaryButtonInfo.getSwipeKey(move.activeDirection);
                if (swipeButton != null) performExtraKeyButtonHapticFeedback(button, swipeButton, button);
            }
            return;
        }
        session.setCenterHighlighted(move.inCenter);
        button.setActiveSwipeDirection(move.activeDirection);
        if (move.activeDirection == null) {
            dismissPopupIfAnchoredTo(button);
            if (move.inCenter) session.startScheduledForButton(session.primaryButtonInfo, true);
            else session.releaseTarget();
        } else {
            ExtraKeyButton swipeButton = session.primaryButtonInfo.getSwipeKey(move.activeDirection);
            session.startScheduledForButton(swipeButton, false);
            updatePopup(button, swipeButton);
            performExtraKeyButtonHapticFeedback(button, swipeButton, button);
        }
    }

    private void completeButtonTouch(ButtonPressSession session) {
        ExtraKeySwipeTracker.ReleaseResult release = session.swipeTracker.finish();
        boolean consumed = session.longPressCount != 0
            || (session.heldSpecial != null && session.heldSpecial.usedWhileHeld);
        session.releaseTouchState();

        if (consumed) return;
        if (release.swipeDirection != null) {
            ExtraKeyButton swipeButton = session.primaryButtonInfo.getSwipeKey(release.swipeDirection);
            if (swipeButton != null) {
                onAnyExtraKeyButtonClick(session.buttonView, swipeButton, session.buttonView);
            }
        } else if (release.firePrimaryClick) {
            session.buttonView.performClick();
        }
    }

    public void onExtraKeyButtonClick(View view, ExtraKeyButton buttonInfo, MaterialButton button) {
        if (mExtraKeysViewClient != null)
            mExtraKeysViewClient.onExtraKeyButtonClick(view, buttonInfo, button);
    }

    public void performExtraKeyButtonHapticFeedback(View view, ExtraKeyButton buttonInfo, MaterialButton button) {
        if (mExtraKeysViewClient != null) {
            // If client handled the feedback, then just return
            if (mExtraKeysViewClient.performExtraKeyButtonHapticFeedback(view, buttonInfo, button))
                return;
        }

        if (Settings.System.getInt(getContext().getContentResolver(),
            Settings.System.HAPTIC_FEEDBACK_ENABLED, 0) != 0) {

            if (Build.VERSION.SDK_INT >= 28) {
                button.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            } else {
                // Perform haptic feedback only if no total silence mode enabled.
                if (Settings.Global.getInt(getContext().getContentResolver(), "zen_mode", 0) != 2) {
                    button.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                }
            }
        }
    }



    public void onAnyExtraKeyButtonClick(View view, @NonNull ExtraKeyButton buttonInfo, MaterialButton button) {
        if (isSpecialButton(buttonInfo)) {
            SpecialButtonState state = getSpecialButtonStateByName(buttonInfo.getKey());
            if (state == null) return;

            state.toggleLatch();
        } else {
            onExtraKeyButtonClick(view, buttonInfo, button);
        }
    }


    public void startScheduledExecutors(View view, ExtraKeyButton buttonInfo, MaterialButton button) {
        stopScheduledExecutors();
        mLongPressCount = 0;
        if (ExtraKeySwipeTracker.isRepetitiveButton(buttonInfo, mRepetitiveKeys)) {
            ensureHandler();
            Runnable repeat = new Runnable() {
                @Override
                public void run() {
                    mLongPressCount++;
                    onExtraKeyButtonClick(view, buttonInfo, button);
                    if (mHandler != null) {
                        mHandler.postDelayed(this, mLongPressRepeatDelay);
                    }
                }
            };
            mHandler.postDelayed(repeat, mLongPressTimeout);
        } else if (isSpecialButton(buttonInfo)) {
            SpecialButtonState state = mSpecialButtons.get(SpecialButton.valueOf(buttonInfo.getKey()));
            if (state == null) return;
            ensureHandler();
            mSpecialButtonsLongHoldRunnable = new SpecialButtonsLongHoldRunnable(state);
            mHandler.postDelayed(mSpecialButtonsLongHoldRunnable, mSpecialButtonLockTimeout);
        }
    }

    private void ensureHandler() {
        if (mHandler == null) {
            mHandler = new Handler(Looper.getMainLooper());
        }
    }

    private void syncParentDisallowIntercept() {
        boolean anyDisallowing = false;
        for (int i = 0; i < mButtonSessions.size(); i++) {
            if (mButtonSessions.get(i).disallowingParentIntercept) {
                anyDisallowing = true;
                break;
            }
        }
        ViewParent parent = getParent();
        if (parent != null) {
            parent.requestDisallowInterceptTouchEvent(anyDisallowing);
        }
    }

    public void stopScheduledExecutors() {
        for (int i = 0; i < mButtonSessions.size(); i++) {
            mButtonSessions.get(i).cancelScheduled();
        }
        mSpecialButtonsLongHoldRunnable = null;
        if (mHandler != null) {
            mHandler.removeCallbacksAndMessages(null);
        }
        mLongPressCount = 0;
    }

    /** Stop holds, repeats and swipe popups without changing latched or locked modifiers. */
    public void cancelActiveTouches() {
        releaseAllButtonSessions();
    }

    private void releaseAllButtonSessions() {
        // View(Context, AttributeSet) may invoke onVisibilityChanged before field initializers run.
        if (mButtonSessions == null) return;
        for (int i = 0; i < mButtonSessions.size(); i++) {
            mButtonSessions.get(i).releaseTouchState();
        }
        mSpecialButtonsLongHoldRunnable = null;
        if (mHandler != null) {
            mHandler.removeCallbacksAndMessages(null);
            // A legacy repeat can trigger a session switch from inside its click callback.
            mHandler = null;
        }
        mLongPressCount = 0;
        dismissPopup();
    }

    private final class ButtonPressSession {
        final ExtraKeyButtonView buttonView;
        final ExtraKeyButton primaryButtonInfo;
        final int rowIndex;
        final ExtraKeySwipeTracker swipeTracker;

        int activePointerId = MotionEvent.INVALID_POINTER_ID;
        int longPressCount = 0;
        boolean disallowingParentIntercept = false;
        boolean centerHighlighted = false;
        @Nullable
        SpecialButtonState heldSpecial;
        @Nullable
        Runnable scheduledRunnable;

        ButtonPressSession(@NonNull ExtraKeyButtonView buttonView,
                           @NonNull ExtraKeyButton primaryButtonInfo,
                           int rowIndex,
                           @NonNull ExtraKeySwipeTracker swipeTracker) {
            this.buttonView = buttonView;
            this.primaryButtonInfo = primaryButtonInfo;
            this.rowIndex = rowIndex;
            this.swipeTracker = swipeTracker;
        }

        void setCenterHighlighted(boolean highlighted) {
            if (centerHighlighted == highlighted) return;
            centerHighlighted = highlighted;
            buttonView.setBackgroundColor(highlighted ? mButtonActiveBackgroundColor : mButtonBackgroundColor);
        }

        void commitTarget() {
            swipeTracker.lockCurrentTarget();
            if (!disallowingParentIntercept) {
                disallowingParentIntercept = true;
                syncParentDisallowIntercept();
            }
        }

        void startScheduledForButton(@NonNull ExtraKeyButton targetInfo, boolean isCenterKey) {
            releaseTarget();
            longPressCount = 0;
            heldSpecial = getSpecialButtonStateByName(targetInfo.getKey());
            if (heldSpecial != null) {
                heldSpecial.beginHold();
                // The other finger may already be holding a key when we land on this
                // modifier (including a swipe target or a return to center).
                if (heldSpecial.usedWhileHeld || hasActiveNonModifierTarget()) {
                    commitTarget();
                    return;
                }
                ensureHandler();
                scheduledRunnable = new Runnable() {
                    @Override
                    public void run() {
                        if (scheduledRunnable != this) return;
                        scheduledRunnable = null;
                        commitTarget();
                        heldSpecial.toggleLock();
                        longPressCount++;
                        if (!isCenterKey) updatePopup(buttonView, targetInfo);
                        performExtraKeyButtonHapticFeedback(buttonView, targetInfo, buttonView);
                    }
                };
                mHandler.postDelayed(scheduledRunnable, mSpecialButtonLockTimeout);
            } else {
                // Another non-modifier key joined the chord: suspend pending modifier lock timers
                // immediately so holding Ctrl + holding LEFT never locks Ctrl before LEFT repeats.
                cancelPendingSpecialButtonLocks();
                if (ExtraKeySwipeTracker.isRepetitiveButton(targetInfo, mRepetitiveKeys)) {
                    ensureHandler();
                    Runnable runnable = new Runnable() {
                        @Override
                        public void run() {
                            if (scheduledRunnable != this) return;
                            if (longPressCount == 0) commitTarget();
                            longPressCount++;
                            onExtraKeyButtonClick(buttonView, targetInfo, buttonView);
                            if (scheduledRunnable == this && mHandler != null) {
                                mHandler.postDelayed(this, mLongPressRepeatDelay);
                            }
                        }
                    };
                    scheduledRunnable = runnable;
                    mHandler.postDelayed(runnable, mLongPressTimeout);
                }
            }
        }

        void releaseTarget() {
            cancelScheduled();
            if (heldSpecial != null) {
                heldSpecial.endHold();
                heldSpecial = null;
            }
        }

        void cancelScheduled() {
            if (scheduledRunnable != null && mHandler != null) {
                mHandler.removeCallbacks(scheduledRunnable);
            }
            scheduledRunnable = null;
        }

        void releaseTouchState() {
            activePointerId = MotionEvent.INVALID_POINTER_ID;
            if (countActiveButtonSessions() == 0) {
                mMultiTouchObserved = false;
            }
            longPressCount = 0;
            releaseTarget();
            swipeTracker.reset();
            buttonView.setActiveSwipeDirection(null);
            centerHighlighted = false;
            buttonView.setBackgroundColor(mButtonBackgroundColor);
            dismissPopupIfAnchoredTo(buttonView);
            if (disallowingParentIntercept) {
                disallowingParentIntercept = false;
                syncParentDisallowIntercept();
            }
        }
    }

    public class SpecialButtonsLongHoldRunnable implements Runnable {
        public final SpecialButtonState mState;

        public SpecialButtonsLongHoldRunnable(SpecialButtonState state) {
            mState = state;
        }

        public void run() {
            mState.toggleLock();
            mLongPressCount++;
        }
    }



    private void applyPopupButtonStyle(@NonNull MaterialButton button, @NonNull ExtraKeyButton extraButton) {
        int textColor = mButtonTextColor;
        boolean underline = false;
        if (isDangerKeyByName(extraButton.getKey())) {
            textColor = ExtraKeyButtonView.DANGER_TEXT_COLOR;
        } else {
            SpecialButtonState state = getSpecialButtonStateByName(extraButton.getKey());
            if (state != null && state.isActive()) {
                textColor = mButtonActiveTextColor;
                underline = state.isLocked;
            }
        }
        button.setTextColor(textColor);
        int flags = button.getPaintFlags();
        button.setPaintFlags(underline ? (flags | Paint.UNDERLINE_TEXT_FLAG) : (flags & ~Paint.UNDERLINE_TEXT_FLAG));
        button.setText(extraButton.getDisplay());
    }

    void updatePopup(View view, ExtraKeyButton extraButton) {
        if (!view.isAttachedToWindow()) {
            return;
        }
        if (mPopupWindow == null || mPopupButton == null || mPopupAnchorView != view || !mPopupWindow.isShowing()) {
            dismissPopup();
            showPopup(view, extraButton);
            return;
        }
        mPopupExtraButton = extraButton;
        applyPopupButtonStyle(mPopupButton, extraButton);
    }

    void showPopup(View view, ExtraKeyButton extraButton) {
        if (!view.isAttachedToWindow()) {
            return;
        }
        int width = view.getMeasuredWidth();
        int height = view.getMeasuredHeight();
        if (width <= 0 || height <= 0) {
            return;
        }
        MaterialButton button = new MaterialButton(getContext(), null, android.R.attr.buttonBarButtonStyle);
        applyPopupButtonStyle(button, extraButton);
        button.setAllCaps(mButtonTextAllCaps);
        button.setSingleLine(true);
        int padH = Math.round(4f * getResources().getDisplayMetrics().density);
        button.setPadding(padH, 0, padH, 0);
        button.setMinHeight(0);
        button.setMinWidth(width);
        button.setMinimumWidth(width);
        button.setMinimumHeight(0);
        button.setHeight(height);
        button.setBackgroundColor(mButtonActiveBackgroundColor);
        mPopupButton = button;
        mPopupAnchorView = view;
        mPopupExtraButton = extraButton;
        mPopupWindow = new PopupWindow(button, LayoutParams.WRAP_CONTENT, height, false);
        mPopupWindow.setOutsideTouchable(true);
        mPopupWindow.setTouchable(false);
        mPopupWindow.showAsDropDown(view, 0, -2 * height);
    }

    private void dismissPopupIfAnchoredTo(@NonNull View view) {
        if (mPopupAnchorView == view) {
            dismissPopup();
        }
    }

    public void dismissPopup() {
        if (mPopupWindow != null) {
            mPopupWindow.setContentView(null);
            mPopupWindow.dismiss();
            mPopupWindow = null;
        }
        mPopupButton = null;
        mPopupAnchorView = null;
        mPopupExtraButton = null;
    }

    @Override
    public void onWindowFocusChanged(boolean hasWindowFocus) {
        super.onWindowFocusChanged(hasWindowFocus);
        if (!hasWindowFocus) cancelActiveTouches();
    }

    @Override
    protected void onVisibilityChanged(@NonNull View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (visibility != View.VISIBLE) cancelActiveTouches();
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelActiveTouches();
        super.onDetachedFromWindow();
    }



    private boolean hasActiveNonModifierTarget() {
        for (ButtonPressSession session : mButtonSessions) {
            if (session.activePointerId == MotionEvent.INVALID_POINTER_ID || session.heldSpecial != null) continue;
            // A finger in an unmapped direction or the pager corridor has no key target.
            if (session.centerHighlighted || session.swipeTracker.getActiveDirection() != null) return true;
        }
        return false;
    }

    private void cancelPendingSpecialButtonLocks() {
        if (mButtonSessions == null) return;
        for (ButtonPressSession session : mButtonSessions) {
            if (session.heldSpecial != null) {
                session.cancelScheduled();
                session.commitTarget();
            }
        }
    }

    /** Check whether a {@link ExtraKeyButton} is a {@link SpecialButton}. */
    public boolean isSpecialButton(ExtraKeyButton button) {
        return mSpecialButtonsKeys.contains(button.getKey());
    }

    /**
     * Read whether {@link SpecialButton} registered in {@link #mSpecialButtons} is active or not.
     *
     * @param specialButton The {@link SpecialButton} to read.
     * @param autoSetInActive Consume a one-shot latch or mark a physical hold as used by a chord.
     *                        False is a side-effect-free peek.
     * @return Returns {@code null} if button does not exist in {@link #mSpecialButtons}. If button
     *         exists, then returns {@code true} if the button is created in {@link ExtraKeysView}
     *         and is active, otherwise {@code false}.
     */
    @Nullable
    public Boolean readSpecialButton(SpecialButton specialButton, boolean autoSetInActive) {
        SpecialButtonState state = mSpecialButtons.get(specialButton);
        if (state == null) return null;

        if (!state.isCreated || !state.isActive())
            return false;

        if (autoSetInActive) {
            if (state.isPhysicallyHeld() && !state.usedWhileHeld) {
                // Stop only this modifier's lock timer. Other fingers may still be repeating.
                for (ButtonPressSession session : mButtonSessions) {
                    if (session.heldSpecial == state) {
                        session.cancelScheduled();
                        session.commitTarget();
                    }
                }
            }
            state.consume();
        }

        return true;
    }

    public MaterialButton createSpecialButton(String buttonKey, boolean needUpdate) {
        SpecialButtonState state = mSpecialButtons.get(SpecialButton.valueOf(buttonKey));
        if (state == null) return null;
        state.setIsCreated(true);
        ExtraKeyButtonView button = new ExtraKeyButtonView(getContext(), null, android.R.attr.buttonBarButtonStyle);
        button.setTextColor(state.isActive() ? mButtonActiveTextColor : mButtonTextColor);
        if (state.isLocked) {
            button.setPaintFlags(button.getPaintFlags() | Paint.UNDERLINE_TEXT_FLAG);
        }
        if (needUpdate) {
            state.buttons.add(button);
        }
        return button;
    }



    /**
     * General util function to compute the longest column length in a matrix.
     */
    public static int maximumLength(Object[][] matrix) {
        int m = 0;
        for (Object[] row : matrix)
            m = Math.max(m, row.length);
        return m;
    }

}
