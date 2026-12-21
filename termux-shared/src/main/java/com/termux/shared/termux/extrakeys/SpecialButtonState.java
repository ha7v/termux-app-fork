package com.termux.shared.termux.extrakeys;

import android.graphics.Paint;

import com.google.android.material.button.MaterialButton;

import java.util.ArrayList;
import java.util.List;

/** The {@link Class} that maintains a state of a {@link SpecialButton} */
public class SpecialButtonState {

    /** If special button has been created for the {@link ExtraKeysView}. */
    boolean isCreated = false;
    // A layout may expose the same modifier on multiple keys and swipe directions.
    private int physicalHolds;
    private boolean latched;
    boolean isLocked;
    boolean usedWhileHeld;

    List<MaterialButton> buttons = new ArrayList<>();
    List<ExtraKeyButtonView> subLabelButtons = new ArrayList<>();

    ExtraKeysView mExtraKeysView;

    /**
     * Initialize a {@link SpecialButtonState} to maintain state of a {@link SpecialButton}.
     *
     * @param extraKeysView The {@link ExtraKeysView} instance in which the {@link SpecialButton}
     *                      is to be registered.
     */
    public SpecialButtonState(ExtraKeysView extraKeysView) {
        mExtraKeysView = extraKeysView;
    }

    /** Set {@link #isCreated}. */
    public void setIsCreated(boolean value) {
        isCreated = value;
    }

    public boolean isActive() {
        return isPhysicallyHeld() || latched || isLocked;
    }

    boolean isPhysicallyHeld() {
        return physicalHolds > 0;
    }

    void beginHold() {
        if (++physicalHolds == 1) updateButtonStyles();
    }

    void endHold() {
        if (--physicalHolds == 0) {
            usedWhileHeld = false;
            updateButtonStyles();
        }
    }

    /** A chord consumes a one-shot latch, but stays effective until the last finger lifts. */
    void consume() {
        if (isPhysicallyHeld()) usedWhileHeld = true;
        if (!isLocked && latched) setIsActive(false);
    }

    /** Programmatically set the one-shot latch, independently of a held or locked modifier. */
    public void setIsActive(boolean value) {
        latched = value;
        updateButtonStyles();
    }

    /** Set {@link #isLocked}. */
    public void setIsLocked(boolean value) {
        isLocked = value;
        updateButtonStyles();
    }

    void toggleLatch() {
        latched = !latched && !isLocked;
        isLocked = false;
        updateButtonStyles();
    }

    void toggleLock() {
        latched = false;
        isLocked = !isLocked;
        updateButtonStyles();
    }

    private void updateButtonStyles() {
        int textColor = isActive() ? mExtraKeysView.getButtonActiveTextColor() : mExtraKeysView.getButtonTextColor();
        for (MaterialButton button : buttons) {
            button.setTextColor(textColor);
            int flags = button.getPaintFlags();
            if (isLocked) {
                button.setPaintFlags(flags | Paint.UNDERLINE_TEXT_FLAG);
            } else {
                button.setPaintFlags(flags & ~Paint.UNDERLINE_TEXT_FLAG);
            }
        }
        for (ExtraKeyButtonView hostButton : subLabelButtons) {
            hostButton.invalidate();
        }
    }

}
