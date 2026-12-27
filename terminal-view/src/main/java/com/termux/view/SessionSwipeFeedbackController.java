package com.termux.view;

import android.graphics.Canvas;
import android.os.Build;
import android.provider.Settings;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.widget.EdgeEffect;

/** Native edge stretch and detent feedback without moving the terminal's pixel or row viewport. */
final class SessionSwipeFeedbackController {

    private final View mView;
    private final EdgeEffect mStartStretchEdge;
    private final EdgeEffect mEndStretchEdge;
    private float mLastStartPull;
    private float mLastEndPull;

    SessionSwipeFeedbackController(View view) {
        mView = view;
        mStartStretchEdge = new EdgeEffect(view.getContext());
        mEndStretchEdge = new EdgeEffect(view.getContext());
    }

    void onMove(SingleFingerSessionSwipeDetector.MoveEvent event, float pull, float y) {
        if (event == SingleFingerSessionSwipeDetector.MoveEvent.JUST_ARMED_SESSION_SWITCH
            && Settings.System.getInt(mView.getContext().getContentResolver(),
                Settings.System.HAPTIC_FEEDBACK_ENABLED, 0) != 0) {
            if (!mView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)) {
                mView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            }
        }

        if (pull == 0f || mView.getOverScrollMode() == View.OVER_SCROLL_NEVER) {
            releaseStretchEdges();
            return;
        }
        float displacement = Math.max(0f, Math.min(1f, y / Math.max(1, mView.getHeight())));
        // A reversal must not leave a second, receding stretch on the opposite edge.
        if (pull > 0f) {
            mEndStretchEdge.finish();
            mLastEndPull = 0f;
            pullEdge(mStartStretchEdge, pull, mLastStartPull, 1f - displacement);
            mLastStartPull = pull;
        } else {
            mStartStretchEdge.finish();
            mLastStartPull = 0f;
            pullEdge(mEndStretchEdge, -pull, mLastEndPull, displacement);
            mLastEndPull = -pull;
        }
        mView.postInvalidateOnAnimation();
    }

    private void pullEdge(EdgeEffect edge, float target, float previous, float displacement) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            edge.onPullDistance(target - edge.getDistance(), displacement);
        } else {
            edge.onPull(target - previous, displacement);
        }
    }

    void releaseStretchEdges() {
        if (mLastStartPull == 0f && mLastEndPull == 0f) return;
        mLastStartPull = mLastEndPull = 0f;
        mStartStretchEdge.onRelease();
        mEndStretchEdge.onRelease();
        mView.postInvalidateOnAnimation();
    }

    void onDetachedFromWindow() {
        finishStretchEdges();
    }

    private void finishStretchEdges() {
        mStartStretchEdge.finish();
        mEndStretchEdge.finish();
        mLastStartPull = mLastEndPull = 0f;
    }

    void drawStretchEdges(Canvas canvas) {
        if (mStartStretchEdge.isFinished() && mEndStretchEdge.isFinished()) return;
        if (mView.getOverScrollMode() == View.OVER_SCROLL_NEVER) {
            finishStretchEdges();
            return;
        }
        int width = mView.getWidth();
        int height = mView.getHeight();
        if (width <= 0 || height <= 0) return;
        boolean animate = false;
        if (!mStartStretchEdge.isFinished()) {
            int save = canvas.save();
            canvas.rotate(270f);
            canvas.translate(-height, 0f);
            mStartStretchEdge.setSize(height, width);
            animate = mStartStretchEdge.draw(canvas);
            canvas.restoreToCount(save);
        }
        if (!mEndStretchEdge.isFinished()) {
            int save = canvas.save();
            canvas.rotate(90f);
            canvas.translate(0f, -width);
            mEndStretchEdge.setSize(height, width);
            animate |= mEndStretchEdge.draw(canvas);
            canvas.restoreToCount(save);
        }
        if (animate) mView.postInvalidateOnAnimation();
    }

    float getLastStartPull() {
        return mLastStartPull;
    }

    float getLastEndPull() {
        return mLastEndPull;
    }
}
