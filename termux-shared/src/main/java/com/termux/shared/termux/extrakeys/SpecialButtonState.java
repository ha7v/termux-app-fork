package com.termux.shared.termux.extrakeys;

import android.graphics.Paint;

import com.google.android.material.button.MaterialButton;

import java.util.ArrayList;
import java.util.List;

/** The {@link Class} that maintains a state of a {@link SpecialButton} */
public class SpecialButtonState {

    /** If special button has been created for the {@link ExtraKeysView}. */
    boolean isCreated = false;
    /** If special button is active. */
    boolean isActive = false;
    /** If special button is locked due to long hold on it and should not be deactivated if its
     * state is read. */
    boolean isLocked = false;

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

    /** Set {@link #isActive}. */
    public void setIsActive(boolean value) {
        isActive = value;
        updateButtonStyles();
    }

    /** Set {@link #isLocked}. */
    public void setIsLocked(boolean value) {
        isLocked = value;
        updateButtonStyles();
    }

    /** Atomically update both active and lock flags with a single button style pass. */
    void setState(boolean active, boolean locked) {
        isActive = active;
        isLocked = locked;
        updateButtonStyles();
    }

    private void updateButtonStyles() {
        boolean lockedActive = isActive && isLocked;
        int textColor = isActive ? mExtraKeysView.getButtonActiveTextColor() : mExtraKeysView.getButtonTextColor();
        for (MaterialButton button : buttons) {
            button.setTextColor(textColor);
            int flags = button.getPaintFlags();
            if (lockedActive) {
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
