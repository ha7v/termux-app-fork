package com.termux.shared.termux.extrakeys;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.util.TypedValue;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.button.MaterialButton;

import java.util.Locale;
import java.util.function.Predicate;

/**
 * {@link MaterialButton} subclass that renders up to 5 directional sub-labels (NW, UP, NE, SW, SE)
 * around the primary button label, inspired by Unexpected Keyboard.
 *
 * <p>Extending {@link MaterialButton} preserves full binary and behavioral compatibility with
 * {@link ExtraKeysView.IExtraKeysView} and {@link SpecialButtonState}.
 */
public class ExtraKeyButtonView extends MaterialButton {

    private static final ExtraKeyDirection[] DIRECTIONS = ExtraKeyDirection.values();

    private static final float SUB_LABEL_ALPHA_FACTOR = 0.62f;
    public static final int DANGER_TEXT_COLOR = 0xFFFF5252;

    private final Paint mSubLabelPaint;
    private final Paint.FontMetrics mSubFontMetrics = new Paint.FontMetrics();
    private final String[] mResolvedSubLabels = new String[DIRECTIONS.length];
    private final String[] mSubKeys = new String[DIRECTIONS.length];
    private final boolean[] mBoldFlags = new boolean[DIRECTIONS.length];
    private final boolean[] mEnlargedFlags = new boolean[DIRECTIONS.length];
    private final boolean[] mLockedFlags = new boolean[DIRECTIONS.length];
    private final boolean[] mDangerFlags = new boolean[DIRECTIONS.length];
    private final ExtraKeySubLabelLayout.Result mLayoutResult = new ExtraKeySubLabelLayout.Result();
    private final ExtraKeySubLabelLayout.TextMetrics mPaintMetrics;

    @Nullable
    private ExtraKeyButton mButtonInfo;
    @Nullable
    private ExtraKeyDirection mActiveSwipeDirection;
    @Nullable
    private Predicate<String> mActiveSpecialKeyChecker;
    @Nullable
    private Predicate<String> mLockedSpecialKeyChecker;
    @Nullable
    private Predicate<String> mDangerKeyChecker;

    private boolean mHasAnySubLabel;

    private int mSubLabelColor = applySubAlpha(ExtraKeysView.DEFAULT_BUTTON_TEXT_COLOR);
    private int mActiveSubLabelColor = ExtraKeysView.DEFAULT_BUTTON_ACTIVE_TEXT_COLOR;
    private boolean mSubLabelAllCaps = true;
    @NonNull
    private ExtraKeySubLabelLayout.Spec mSubLabelLayoutSpec = ExtraKeySubLabelLayout.Spec.DEFAULT;

    public ExtraKeyButtonView(@NonNull Context context) {
        this(context, null);
    }

    public ExtraKeyButtonView(@NonNull Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, android.R.attr.buttonBarButtonStyle);
    }

    public ExtraKeyButtonView(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        mSubLabelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        mSubLabelPaint.setTypeface(Typeface.DEFAULT);
        mPaintMetrics = new ExtraKeySubLabelLayout.TextMetrics() {
            private float mCachedMetricsSizePx = -1f;
            private boolean mCachedMetricsBold;
            private Typeface mCachedMetricsTypeface;

            private void ensureFontMetrics(float textSizePx, boolean bold) {
                Typeface tf = mSubLabelPaint.getTypeface();
                if (mCachedMetricsSizePx != textSizePx || mCachedMetricsBold != bold || mCachedMetricsTypeface != tf) {
                    mSubLabelPaint.setFakeBoldText(bold);
                    mSubLabelPaint.setTextSize(textSizePx);
                    mSubLabelPaint.getFontMetrics(mSubFontMetrics);
                    mCachedMetricsSizePx = textSizePx;
                    mCachedMetricsBold = bold;
                    mCachedMetricsTypeface = tf;
                }
            }

            @Override
            public float measureText(@NonNull String text, float textSizePx, boolean bold) {
                mSubLabelPaint.setFakeBoldText(bold);
                mSubLabelPaint.setTextSize(textSizePx);
                return mSubLabelPaint.measureText(text);
            }

            @Override
            public float getAscentAboveBaseline(float textSizePx, boolean bold) {
                ensureFontMetrics(textSizePx, bold);
                return -mSubFontMetrics.ascent;
            }

            @Override
            public float getDescentBelowBaseline(float textSizePx, boolean bold) {
                ensureFontMetrics(textSizePx, bold);
                return mSubFontMetrics.descent;
            }
        };
    }

    /** Bind the {@link ExtraKeyButton} model whose directional sub-labels should be drawn. */
    public void setExtraKeyButtonInfo(@Nullable ExtraKeyButton buttonInfo) {
        mButtonInfo = buttonInfo;
        mActiveSwipeDirection = null;
        rebuildSubLabelCache();
        invalidate();
    }

    /** Configure normal and active colors for directional sub-labels. */
    public void setSubLabelColors(int baseTextColor, int activeTextColor) {
        mSubLabelColor = applySubAlpha(baseTextColor);
        mActiveSubLabelColor = activeTextColor;
        invalidate();
    }

    /** Configure whether sub-labels should be uppercased to match {@link #setAllCaps(boolean)}. */
    public void setSubLabelAllCaps(boolean allCaps) {
        if (mSubLabelAllCaps != allCaps) {
            mSubLabelAllCaps = allCaps;
            rebuildSubLabelCache();
            invalidate();
        }
    }

    /** Configure the layout spec controlling corner sub-label convergence. */
    public void setSubLabelLayoutSpec(@NonNull ExtraKeySubLabelLayout.Spec spec) {
        if (!mSubLabelLayoutSpec.equals(spec)) {
            mSubLabelLayoutSpec = spec;
            invalidate();
        }
    }

    /** Optional predicate reporting whether a secondary modifier key (e.g. ALT/FN) is latched active. */
    public void setActiveSpecialKeyChecker(@Nullable Predicate<String> checker) {
        mActiveSpecialKeyChecker = checker;
        invalidate();
    }

    /** Optional predicate reporting whether a secondary modifier key (e.g. ALT/FN) is locked active. */
    public void setLockedSpecialKeyChecker(@Nullable Predicate<String> checker) {
        mLockedSpecialKeyChecker = checker;
        invalidate();
    }

    /** Optional predicate reporting whether a secondary key is currently armed/emphasized in danger red. */
    public void setDangerKeyChecker(@Nullable Predicate<String> checker) {
        mDangerKeyChecker = checker;
        invalidate();
    }

    /** Highlight the currently targeted swipe direction, or {@code null} when in center. */
    public void setActiveSwipeDirection(@Nullable ExtraKeyDirection direction) {
        if (mActiveSwipeDirection != direction) {
            mActiveSwipeDirection = direction;
            invalidate();
        }
    }

    @Nullable
    public ExtraKeyDirection getActiveSwipeDirection() {
        return mActiveSwipeDirection;
    }

    private void rebuildSubLabelCache() {
        mHasAnySubLabel = false;

        for (int i = 0; i < DIRECTIONS.length; i++) {
            ExtraKeyDirection dir = DIRECTIONS[i];
            ExtraKeyButton sub = (mButtonInfo != null) ? mButtonInfo.getSwipeKey(dir) : null;
            String raw = (sub != null) ? sub.getDisplay() : null;
            if (raw != null && !raw.isEmpty()) {
                mResolvedSubLabels[i] = mSubLabelAllCaps ? raw.toUpperCase(Locale.ROOT) : raw;
                mSubKeys[i] = sub.getKey();
                mHasAnySubLabel = true;
            } else {
                mResolvedSubLabels[i] = null;
                mSubKeys[i] = null;
            }
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);

        if (!mHasAnySubLabel) {
            return;
        }

        int width = getWidth();
        int height = getHeight();
        if (width <= 0 || height <= 0) {
            return;
        }

        Typeface baseTypeface = getTypeface();
        if (baseTypeface != null) {
            mSubLabelPaint.setTypeface(baseTypeface);
        }

        for (int i = 0; i < DIRECTIONS.length; i++) {
            String label = mResolvedSubLabels[i];
            if (label == null) {
                mBoldFlags[i] = false;
                mEnlargedFlags[i] = false;
                mLockedFlags[i] = false;
                mDangerFlags[i] = false;
                continue;
            }
            ExtraKeyDirection dir = DIRECTIONS[i];
            boolean isTargeted = (dir == mActiveSwipeDirection);
            String subKey = mSubKeys[i];
            boolean isLatchedSpecial = (subKey != null && mActiveSpecialKeyChecker != null
                && mActiveSpecialKeyChecker.test(subKey));
            boolean isLockedSpecial = (subKey != null && mLockedSpecialKeyChecker != null
                && mLockedSpecialKeyChecker.test(subKey));
            boolean isDanger = (subKey != null && mDangerKeyChecker != null
                && mDangerKeyChecker.test(subKey));

            mBoldFlags[i] = isTargeted || isLatchedSpecial || isDanger;
            mEnlargedFlags[i] = isTargeted || isDanger;
            mLockedFlags[i] = isLockedSpecial;
            mDangerFlags[i] = isDanger;
        }

        float density = getResources().getDisplayMetrics().density;
        float minSpPx = spToPx(ExtraKeySubLabelLayout.SUB_LABEL_MIN_SP);
        float maxSpPx = spToPx(ExtraKeySubLabelLayout.SUB_LABEL_MAX_SP);

        ExtraKeySubLabelLayout.compute(
            width,
            height,
            density,
            minSpPx,
            maxSpPx,
            mResolvedSubLabels,
            mBoldFlags,
            mEnlargedFlags,
            mPaintMetrics,
            mSubLabelLayoutSpec,
            mLayoutResult
        );

        for (int i = 0; i < DIRECTIONS.length; i++) {
            if (!mLayoutResult.visible[i]) continue;
            String label = mResolvedSubLabels[i];
            if (label == null) continue;

            boolean isHighlighted = mBoldFlags[i];
            boolean isDanger = mDangerFlags[i];

            mSubLabelPaint.setFakeBoldText(isHighlighted);
            mSubLabelPaint.setUnderlineText(mLockedFlags[i]);
            int subColor = isDanger ? DANGER_TEXT_COLOR : (isHighlighted ? mActiveSubLabelColor : mSubLabelColor);
            mSubLabelPaint.setColor(subColor);
            mSubLabelPaint.setTextSize(mLayoutResult.textSizePx[i]);
            mSubLabelPaint.setTextAlign(toPaintAlign(mLayoutResult.align[i]));

            canvas.drawText(label, mLayoutResult.x[i], mLayoutResult.y[i], mSubLabelPaint);
        }
    }

    private static Paint.Align toPaintAlign(@NonNull ExtraKeySubLabelLayout.HorizontalAlign align) {
        switch (align) {
            case LEFT:   return Paint.Align.LEFT;
            case RIGHT:  return Paint.Align.RIGHT;
            case CENTER:
            default:     return Paint.Align.CENTER;
        }
    }

    private float spToPx(float sp) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, getResources().getDisplayMetrics());
    }

    private static int applySubAlpha(int color) {
        int alpha = Math.round(Color.alpha(color) * SUB_LABEL_ALPHA_FACTOR);
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color));
    }
}
