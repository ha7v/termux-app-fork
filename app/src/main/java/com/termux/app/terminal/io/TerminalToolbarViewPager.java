package com.termux.app.terminal.io;

import android.annotation.SuppressLint;
import android.content.Context;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.widget.EditText;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.viewpager.widget.ViewPager;

import com.termux.R;
import com.termux.app.TermuxActivity;

public class TerminalToolbarViewPager extends ViewPager {

    private int mPageOnePointerId = MotionEvent.INVALID_POINTER_ID;
    private float mPageOneDownX;

    public TerminalToolbarViewPager(@NonNull Context context) {
        this(context, null);
    }

    public TerminalToolbarViewPager(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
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

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        // Every direction belongs to the key that received DOWN, on every row.
        if (getCurrentItem() == 0) return false;

        if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
            mPageOnePointerId = ev.getPointerId(0);
            mPageOneDownX = ev.getX();
        } else if (ev.getActionMasked() == MotionEvent.ACTION_MOVE) {
            // On the resting draft page, leave leftward cursor drags to EditText.
            int width = getWidth() - getPaddingLeft() - getPaddingRight();
            int index = ev.findPointerIndex(mPageOnePointerId);
            if (width > 0 && getScrollX() >= width && index >= 0 && ev.getX(index) < mPageOneDownX) {
                return false;
            }
        }
        try {
            return super.onInterceptTouchEvent(ev);
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        // A blank part of the grid (or an empty matrix) must not start a ViewPager drag either.
        if (getCurrentItem() == 0) return true;
        try {
            return super.onTouchEvent(ev);
        } catch (IllegalArgumentException ignored) {
            return false;
        }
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
