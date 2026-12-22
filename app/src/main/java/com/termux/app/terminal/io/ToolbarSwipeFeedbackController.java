package com.termux.app.terminal.io;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.os.Build;
import android.provider.Settings;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.EdgeEffect;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.view.ViewCompat;

/**
 * Owns visual {@link EdgeEffect} stretch rendering, breakaway catch-up / spring-back animators,
 * and detent haptic ticks for page-0 horizontal drags on {@link TerminalToolbarViewPager}.
 */
final class ToolbarSwipeFeedbackController {

    private static final long BREAKAWAY_CATCHUP_DURATION_MS = 140L;
    private static final long SPRING_BACK_DURATION_MS = 180L;

    private final TerminalToolbarViewPager mPager;
    private final EdgeEffect mStartStretchEdge;
    private final EdgeEffect mEndStretchEdge;

    @Nullable
    private ValueAnimator mCatchUpAnimator;
    @Nullable
    private ValueAnimator mSpringAnimator;
    private float mCatchUpFraction = 1f;
    private int mDetachStartScrollX;
    private float mLastStartPull;
    private float mLastEndPull;

    ToolbarSwipeFeedbackController(@NonNull TerminalToolbarViewPager pager) {
        mPager = pager;
        mStartStretchEdge = new EdgeEffect(pager.getContext());
        mEndStretchEdge = new EdgeEffect(pager.getContext());
    }

    void onActionDown() {
        cancelAnimationsAndSnapPageZero();
        mLastStartPull = 0f;
        mLastEndPull = 0f;
    }

    void onSecondaryPointerCanceledCapture() {
        cancelCatchUpAnimator();
        releaseStretchEdges();
        animateScrollToZero();
    }

    void onActionUpOrCancelCleanup() {
        cancelCatchUpAnimator();
        releaseStretchEdges();
    }

    void handleMoveEvent(@NonNull ToolbarPageZeroSwipeController.MoveEvent moveEvent) {
        switch (moveEvent) {
            case JUST_ARMED_SESSION_SWITCH:
                performDetentHapticFeedback();
                break;
            case JUST_DETACHED_LEFT: {
                int startScroll = mPager.getScrollX();
                cancelSpringAnimatorOnly();
                releaseStretchEdges();
                performDetentHapticFeedback();
                startBreakawayCatchUpAnimator(startScroll);
                break;
            }
            case JUST_REATTACHED:
                cancelCatchUpAnimator();
                mCatchUpFraction = 1f;
                animateScrollToZero();
                break;
            case NONE:
            default:
                break;
        }
    }

    void applyPageZeroFeedback(@NonNull ToolbarPageZeroSwipeController controller) {
        if (mPager.getCurrentItem() != 0 || !controller.isCaptured()) {
            return;
        }
        if (controller.isDetachedLeft()) {
            mPager.scrollTo(controller.computeDetachedScrollX(mDetachStartScrollX, mCatchUpFraction), 0);
            return;
        }
        if (mSpringAnimator != null) {
            // Do not snap EdgeEffect stretch onto a retreating non-zero scrollX while springing back.
            releaseStretchEdges();
            return;
        }
        if (mPager.getScrollX() != 0) {
            mPager.scrollTo(0, 0);
        }
        float edgePull = controller.computeEdgePullFraction();
        if (edgePull > 0f) {
            if (!mEndStretchEdge.isFinished()) {
                mEndStretchEdge.finish();
            }
            mLastEndPull = 0f;
            updateEdgePull(mStartStretchEdge, edgePull, true);
        } else if (edgePull < 0f) {
            if (!mStartStretchEdge.isFinished()) {
                mStartStretchEdge.finish();
            }
            mLastStartPull = 0f;
            updateEdgePull(mEndStretchEdge, -edgePull, false);
        } else {
            updateEdgePull(mStartStretchEdge, 0f, true);
            updateEdgePull(mEndStretchEdge, 0f, false);
        }
    }

    void drawStretchEdges(@NonNull Canvas canvas) {
        boolean needsInvalidate = false;
        int overScrollMode = mPager.getOverScrollMode();
        if (overScrollMode == View.OVER_SCROLL_ALWAYS || overScrollMode == View.OVER_SCROLL_IF_CONTENT_SCROLLS) {
            int width = mPager.getWidth();
            int height = mPager.getHeight() - mPager.getPaddingTop() - mPager.getPaddingBottom();
            if (width > 0 && height > 0) {
                if (!mStartStretchEdge.isFinished()) {
                    int restoreCount = canvas.save();
                    canvas.rotate(270f);
                    canvas.translate(-height + mPager.getPaddingTop(), mPager.getScrollX());
                    mStartStretchEdge.setSize(height, width);
                    needsInvalidate |= mStartStretchEdge.draw(canvas);
                    canvas.restoreToCount(restoreCount);
                }
                if (!mEndStretchEdge.isFinished()) {
                    int restoreCount = canvas.save();
                    canvas.rotate(90f);
                    canvas.translate(mPager.getPaddingTop(), -(width + mPager.getScrollX()));
                    mEndStretchEdge.setSize(height, width);
                    needsInvalidate |= mEndStretchEdge.draw(canvas);
                    canvas.restoreToCount(restoreCount);
                }
            }
        } else {
            mStartStretchEdge.finish();
            mEndStretchEdge.finish();
        }
        if (needsInvalidate) {
            ViewCompat.postInvalidateOnAnimation(mPager);
        }
    }

    private void updateEdgePull(@NonNull EdgeEffect edge, float targetDistance, boolean isStartEdge) {
        if (targetDistance <= 0f) {
            if (isStartEdge) {
                mLastStartPull = 0f;
            } else {
                mLastEndPull = 0f;
            }
            if (!edge.isFinished()) {
                edge.onRelease();
                ViewCompat.postInvalidateOnAnimation(mPager);
            }
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            float delta = targetDistance - edge.getDistance();
            if (Math.abs(delta) > 1e-4f) {
                edge.onPullDistance(delta, 0.5f);
            }
        } else {
            float prev = isStartEdge ? mLastStartPull : mLastEndPull;
            float delta = targetDistance - prev;
            if (delta > 0f) {
                edge.onPull(delta, 0.5f);
            }
        }
        if (isStartEdge) {
            mLastStartPull = targetDistance;
        } else {
            mLastEndPull = targetDistance;
        }
        ViewCompat.postInvalidateOnAnimation(mPager);
    }

    void releaseStretchEdges() {
        mLastStartPull = 0f;
        mLastEndPull = 0f;
        boolean needsInvalidate = false;
        if (!mStartStretchEdge.isFinished()) {
            mStartStretchEdge.onRelease();
            needsInvalidate = true;
        }
        if (!mEndStretchEdge.isFinished()) {
            mEndStretchEdge.onRelease();
            needsInvalidate = true;
        }
        if (needsInvalidate) {
            ViewCompat.postInvalidateOnAnimation(mPager);
        }
    }

    private void startBreakawayCatchUpAnimator(int startScrollX) {
        cancelCatchUpAnimator();
        mDetachStartScrollX = startScrollX;
        mCatchUpFraction = 0f;
        ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(BREAKAWAY_CATCHUP_DURATION_MS);
        animator.setInterpolator(new DecelerateInterpolator(1.6f));
        animator.addUpdateListener(anim -> {
            mCatchUpFraction = (Float) anim.getAnimatedValue();
            applyPageZeroFeedback(mPager.getPageZeroController());
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (mCatchUpAnimator == animation) {
                    mCatchUpAnimator = null;
                }
            }
        });
        mCatchUpAnimator = animator;
        animator.start();
    }

    private void cancelCatchUpAnimator() {
        if (mCatchUpAnimator != null) {
            mCatchUpAnimator.cancel();
            mCatchUpAnimator = null;
        }
    }

    private void cancelSpringAnimatorOnly() {
        if (mSpringAnimator != null) {
            mSpringAnimator.cancel();
            mSpringAnimator = null;
        }
    }

    void animateScrollToZero() {
        cancelCatchUpAnimator();
        cancelSpringAnimatorOnly();
        if (mPager.getCurrentItem() != 0) {
            return;
        }
        int startScrollX = mPager.getScrollX();
        if (startScrollX == 0) {
            return;
        }
        ValueAnimator animator = ValueAnimator.ofInt(startScrollX, 0);
        animator.setDuration(SPRING_BACK_DURATION_MS);
        animator.setInterpolator(new DecelerateInterpolator(1.8f));
        animator.addUpdateListener(anim -> {
            if (mPager.getCurrentItem() == 0) {
                mPager.scrollTo((Integer) anim.getAnimatedValue(), 0);
            }
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (mSpringAnimator == animation) {
                    mSpringAnimator = null;
                }
            }
        });
        mSpringAnimator = animator;
        animator.start();
    }

    private void cancelAnimationsAndSnapPageZero() {
        cancelCatchUpAnimator();
        if (mSpringAnimator != null) {
            mSpringAnimator.cancel();
            mSpringAnimator = null;
            if (mPager.getCurrentItem() == 0 && mPager.getScrollX() != 0) {
                mPager.scrollTo(0, 0);
            }
        }
    }

    private void performDetentHapticFeedback() {
        if (Settings.System.getInt(mPager.getContext().getContentResolver(),
            Settings.System.HAPTIC_FEEDBACK_ENABLED, 0) == 0) {
            return;
        }
        if (!mPager.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)) {
            mPager.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        }
    }

    void onDetachedFromWindow() {
        cancelCatchUpAnimator();
        cancelSpringAnimatorOnly();
        mStartStretchEdge.finish();
        mEndStretchEdge.finish();
        mLastStartPull = 0f;
        mLastEndPull = 0f;
    }

    float getLastStartPull() {
        return mLastStartPull;
    }

    float getLastEndPull() {
        return mLastEndPull;
    }

    boolean isCatchUpAnimatorRunning() {
        return mCatchUpAnimator != null && mCatchUpAnimator.isRunning();
    }

    boolean isSpringAnimatorRunning() {
        return mSpringAnimator != null && mSpringAnimator.isRunning();
    }
}
