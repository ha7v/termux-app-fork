package com.termux.app.terminal.io;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewParent;
import android.widget.EditText;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.viewpager.widget.ViewPager;

import com.termux.R;
import com.termux.app.TermuxActivity;
import com.termux.shared.termux.extrakeys.ExtraKeysView;

public class TerminalToolbarViewPager extends ViewPager {

    private final ToolbarPageZeroSwipeController mPageZeroController;
    private final ToolbarSwipeFeedbackController mFeedback;
    private final int mMaxFlingVelocity;

    @Nullable
    private VelocityTracker mVelocityTracker;
    private int mPageOnePointerId = MotionEvent.INVALID_POINTER_ID;
    private float mPageOneDownX;

    /** Listener invoked when a horizontal swipe on page 0 triggers a session switch. */
    public interface OnSessionSwipeListener {
        /**
         * @param forward {@code true} for next session (left swipe by default),
         *                {@code false} for previous session (right swipe by default).
         */
        void onSessionSwipe(boolean forward);
    }

    @Nullable
    private OnSessionSwipeListener mOnSessionSwipeListener;
    @Nullable
    private ExtraKeysView mExtraKeysView;

    public TerminalToolbarViewPager(@NonNull Context context) {
        this(context, null);
    }

    public TerminalToolbarViewPager(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        ViewConfiguration vc = ViewConfiguration.get(context);
        float density = context.getResources().getDisplayMetrics().density;
        mMaxFlingVelocity = vc.getScaledMaximumFlingVelocity();
        mPageZeroController = ToolbarPageZeroSwipeController.fromDisplayMetrics(
            density, vc.getScaledTouchSlop(), ViewConfiguration.getLongPressTimeout());
        mFeedback = new ToolbarSwipeFeedbackController(this);
    }

    /**
     * Listener invoked when a horizontal swipe on page 0 (extra keys toolbar) triggers a session
     * switch: short left swipe before the {@link ToolbarPageZeroSwipeController#LEFT_BREAKAWAY_FRACTION}
     * text-input detent maps to next session ({@code forward = true}), right swipe maps to previous
     * session ({@code forward = false}), matching two-finger horizontal session swipes.
     */
    public void setOnSessionSwipeListener(@Nullable OnSessionSwipeListener listener) {
        mOnSessionSwipeListener = listener;
    }

    @Override
    public void onViewAdded(View child) {
        super.onViewAdded(child);
        if (child instanceof ExtraKeysView) {
            ExtraKeysView extraKeysView = (ExtraKeysView) child;
            mExtraKeysView = extraKeysView;
            extraKeysView.setHorizontalSwipeBottomRowOnly(true);
            extraKeysView.setHorizontalSwipeCorridorRatio(ToolbarPageZeroSwipeController.HORIZONTAL_AXIS_RATIO);
        }
    }

    @Override
    public void onViewRemoved(View child) {
        if (child instanceof ExtraKeysView) {
            ExtraKeysView extraKeysView = (ExtraKeysView) child;
            extraKeysView.setHorizontalSwipeCorridorRatio(0f);
            extraKeysView.setHorizontalSwipeBottomRowOnly(false);
            if (mExtraKeysView == extraKeysView) {
                mExtraKeysView = null;
            }
        }
        super.onViewRemoved(child);
    }

    @Override
    public void requestDisallowInterceptTouchEvent(boolean disallowIntercept) {
        if (disallowIntercept && getCurrentItem() == 1 && !isPageOneTextSelected()) {
            // Android 11+ Editor cursor-scrubbing requests disallow-intercept on horizontal drag
            // even in an empty single-line EditText, which would trap the user on page 1 outside
            // ViewPager's narrow left-edge gutter (colliding with system edge-back navigation).
            return;
        }
        super.requestDisallowInterceptTouchEvent(disallowIntercept);
    }

    @Override
    protected boolean canScroll(View v, boolean checkV, int dx, int x, int y) {
        if (getCurrentItem() == 1 && dx > 0 && !isPageOneTextSelected()) {
            // Let a right swipe anywhere on the text-input bar glide smoothly back to page 0.
            return false;
        }
        return super.canScroll(v, checkV, dx, x, y);
    }

    private boolean isPageOneTextSelected() {
        if (getCurrentItem() != 1) return false;
        EditText editText = findViewById(R.id.terminal_toolbar_text_input);
        return editText != null && editText.hasSelection();
    }

    private boolean isHorizontalSwipeAllowedAt(float x, float y) {
        if (mExtraKeysView == null) {
            return true;
        }
        float localX = x + getScrollX() - mExtraKeysView.getLeft();
        float localY = y + getScrollY() - mExtraKeysView.getTop();
        return mExtraKeysView.isHorizontalSwipeEligibleAt(localX, localY);
    }

    private void activatePageZeroTracking(boolean onRestingPageZero, @NonNull MotionEvent ev) {
        float downX = ev.getX(0);
        float downY = ev.getY(0);
        boolean allowHorizontalSwipe = onRestingPageZero && isHorizontalSwipeAllowedAt(downX, downY);
        mPageZeroController.onDown(
            onRestingPageZero, allowHorizontalSwipe, ev.getPointerId(0), ev.getEventTime(), downX, downY);
        if (allowHorizontalSwipe && mVelocityTracker == null) {
            mVelocityTracker = VelocityTracker.obtain();
            mVelocityTracker.addMovement(ev);
        }
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                mFeedback.onActionDown();
                resetPageZeroTouchTracking();
                mPageOnePointerId = ev.getPointerId(0);
                mPageOneDownX = ev.getX(0);
                boolean onRestingPageZero = getCurrentItem() == 0 && getScrollX() == 0;
                activatePageZeroTracking(onRestingPageZero, ev);
                return super.dispatchTouchEvent(ev);
            }

            case MotionEvent.ACTION_POINTER_DOWN: {
                // Observe secondary pointers at dispatch level so child FLAG_DISALLOW_INTERCEPT
                // cannot mask multi-touch transitions.
                boolean wasCaptured = mPageZeroController.isCaptured();
                mPageZeroController.onSecondaryPointerDown();
                recycleVelocityTracker();
                if (wasCaptured) {
                    mFeedback.onActionUpOrCancelCleanup();
                    requestParentDisallowIntercept(false);
                    mFeedback.animateScrollToZero();
                    return true;
                }
                return super.dispatchTouchEvent(ev);
            }

            case MotionEvent.ACTION_MOVE: {
                if (mVelocityTracker != null && mPageZeroController.isActive()) {
                    mVelocityTracker.addMovement(ev);
                }
                return super.dispatchTouchEvent(ev);
            }

            case MotionEvent.ACTION_UP: {
                if (mVelocityTracker != null && mPageZeroController.isActive()) {
                    mVelocityTracker.addMovement(ev);
                }
                boolean handled = super.dispatchTouchEvent(ev);
                resetPageZeroTouchTracking();
                return handled;
            }

            case MotionEvent.ACTION_CANCEL: {
                boolean handled = super.dispatchTouchEvent(ev);
                resetPageZeroTouchTracking();
                return handled;
            }

            default:
                return super.dispatchTouchEvent(ev);
        }
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                boolean superIntercepted = superOnInterceptTouchEventSafe(ev);
                if (!superIntercepted && getCurrentItem() == 0 && getScrollX() == 0) {
                    if (!mPageZeroController.isTrackingPageZero()) {
                        // ViewPager snapped a <= mCloseEnough settle tail to scrollX == 0.
                        activatePageZeroTracking(true, ev);
                    }
                    return false;
                }
                return superIntercepted;
            }

            case MotionEvent.ACTION_POINTER_DOWN: {
                if (mPageZeroController.isTrackingPageZero()) {
                    return false;
                }
                break;
            }

            case MotionEvent.ACTION_MOVE: {
                if (mPageZeroController.isTrackingPageZero()) {
                    // Gestures starting on page 0 are owned exclusively by our unified controller
                    // and never fall through to raw ViewPager.onInterceptTouchEvent().
                    return mPageZeroController.isPending() && tryCapturePageZeroMove(ev);
                }

                // On resting page 1 (the last page), do not intercept leftward drags so EditText
                // cursor positioning works undisturbed while rightward drags return to page 0.
                int clientWidth = getClientWidthPx();
                if (getCurrentItem() == 1 && clientWidth > 0 && getScrollX() >= clientWidth) {
                    int idx = ev.findPointerIndex(mPageOnePointerId);
                    if (idx >= 0 && ev.getX(idx) < mPageOneDownX) {
                        return false;
                    }
                }
                break;
            }

            default:
                break;
        }

        return superOnInterceptTouchEventSafe(ev);
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        int action = ev.getActionMasked();

        if (mPageZeroController.isBlocked()) {
            return true;
        }

        if (mPageZeroController.isPending()) {
            // Direct touch on page 0 when no child button consumed ACTION_DOWN (e.g. empty matrix).
            if (action == MotionEvent.ACTION_MOVE) {
                tryCapturePageZeroMove(ev);
            }
            return true;
        }

        if (mPageZeroController.isCaptured()) {
            switch (action) {
                case MotionEvent.ACTION_MOVE: {
                    int idx = ev.findPointerIndex(mPageZeroController.getActivePointerId());
                    if (idx >= 0) {
                        ToolbarPageZeroSwipeController.MoveEvent moveEvent = mPageZeroController.onCapturedMove(
                            ev.getX(idx), ev.getY(idx), getClientWidthPx());
                        mFeedback.handleMoveEvent(moveEvent);
                        mFeedback.applyPageZeroFeedback(mPageZeroController);
                    }
                    return true;
                }

                case MotionEvent.ACTION_UP: {
                    float vx = 0f;
                    if (mVelocityTracker != null) {
                        mVelocityTracker.computeCurrentVelocity(1000, mMaxFlingVelocity);
                        vx = mVelocityTracker.getXVelocity(mPageZeroController.getActivePointerId());
                    }
                    mFeedback.onActionUpOrCancelCleanup();
                    recycleVelocityTracker();
                    requestParentDisallowIntercept(false);

                    int actionIdx = ev.getActionIndex();
                    ToolbarPageZeroSwipeController.ReleaseAction releaseAction = mPageZeroController.onUp(
                        ev.getPointerId(actionIdx),
                        ev.getX(actionIdx),
                        ev.getY(actionIdx),
                        vx,
                        getClientWidthPx()
                    );
                    switch (releaseAction) {
                        case OPEN_TEXT_INPUT:
                            setCurrentItem(1, true);
                            break;
                        case SWITCH_NEXT_SESSION:
                        case SWITCH_PREV_SESSION:
                            mFeedback.animateScrollToZero();
                            if (mOnSessionSwipeListener != null) {
                                mOnSessionSwipeListener.onSessionSwipe(
                                    releaseAction == ToolbarPageZeroSwipeController.ReleaseAction.SWITCH_NEXT_SESSION);
                            }
                            break;
                        case SPRING_BACK:
                        default:
                            mFeedback.animateScrollToZero();
                            break;
                    }
                    return true;
                }

                case MotionEvent.ACTION_CANCEL: {
                    mFeedback.onActionUpOrCancelCleanup();
                    requestParentDisallowIntercept(false);
                    mFeedback.animateScrollToZero();
                    mPageZeroController.reset();
                    return true;
                }

                default:
                    return true;
            }
        }

        return superOnTouchEventSafe(ev);
    }

    /** Evaluate pending horizontal capture and apply immediate stretch/detent feedback if captured. */
    private boolean tryCapturePageZeroMove(@NonNull MotionEvent ev) {
        int idx = ev.findPointerIndex(mPageZeroController.getActivePointerId());
        if (idx < 0) {
            return false;
        }
        ToolbarPageZeroSwipeController.MoveEvent moveEvent = mPageZeroController.onPendingMove(
            ev.getPointerId(idx), ev.getEventTime(), ev.getX(idx), ev.getY(idx), getClientWidthPx());
        if (!mPageZeroController.isCaptured()) {
            return false;
        }
        requestParentDisallowIntercept(true);
        mFeedback.handleMoveEvent(moveEvent);
        mFeedback.applyPageZeroFeedback(mPageZeroController);
        return true;
    }

    private void resetPageZeroTouchTracking() {
        mPageOnePointerId = MotionEvent.INVALID_POINTER_ID;
        mPageZeroController.reset();
        recycleVelocityTracker();
    }

    @Override
    public void draw(Canvas canvas) {
        super.draw(canvas);
        mFeedback.drawStretchEdges(canvas);
    }

    private boolean superOnInterceptTouchEventSafe(MotionEvent ev) {
        try {
            return super.onInterceptTouchEvent(ev);
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    private boolean superOnTouchEventSafe(MotionEvent ev) {
        try {
            return super.onTouchEvent(ev);
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    private int getClientWidthPx() {
        return getWidth() - getPaddingLeft() - getPaddingRight();
    }

    private void requestParentDisallowIntercept(boolean disallow) {
        ViewParent parent = getParent();
        if (parent != null) {
            parent.requestDisallowInterceptTouchEvent(disallow);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        mFeedback.onDetachedFromWindow();
        resetPageZeroTouchTracking();
        super.onDetachedFromWindow();
    }

    private void recycleVelocityTracker() {
        if (mVelocityTracker != null) {
            mVelocityTracker.recycle();
            mVelocityTracker = null;
        }
    }

    @NonNull
    ToolbarPageZeroSwipeController getPageZeroController() {
        return mPageZeroController;
    }

    float getLastStartPull() {
        return mFeedback.getLastStartPull();
    }

    float getLastEndPull() {
        return mFeedback.getLastEndPull();
    }

    boolean isCatchUpAnimatorRunning() {
        return mFeedback.isCatchUpAnimatorRunning();
    }

    boolean isSpringAnimatorRunning() {
        return mFeedback.isSpringAnimatorRunning();
    }

    /** Thin upstream-compatible nested adapter delegating to {@link ToolbarPageAdapter}. */
    public static class PageAdapter extends ToolbarPageAdapter {
        public PageAdapter(TermuxActivity activity, String savedTextInput) {
            super(activity, savedTextInput);
        }
    }

    /** Thin upstream-compatible nested page listener delegating to {@link ToolbarPageAdapter.PageChangeListener}. */
    public static class OnPageChangeListener extends ToolbarPageAdapter.PageChangeListener {
        public OnPageChangeListener(TermuxActivity activity, ViewPager viewPager) {
            super(activity, viewPager);
        }
    }
}
