package com.termux.view;

import android.content.Context;
import android.graphics.Matrix;
import android.os.Build;
import android.text.Editable;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.CursorAnchorInfo;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;

import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalSession;

/**
 * Package-private collaborator owning {@link TerminalView}'s IME {@link InputConnection},
 * monotonic session-isolation epoch, composing-text lifecycle, and {@link CursorAnchorInfo}
 * frame-coalesced reporting.
 */
final class TerminalImeBridge {

    private final TerminalView mView;

    /**
     * The currently active {@link BaseInputConnection} created in
     * {@link #onCreateInputConnection(EditorInfo)}, or {@code null} if none has been created yet.
     * Used to reach the local {@link Editable} that holds in-progress IME composing text, which
     * must be committed before input that bypasses the IME is written to the terminal.
     */
    private BaseInputConnection mInputConnection;

    /**
     * Monotonic epoch counter incremented whenever {@link TerminalView} leaves an attached session
     * or detaches from its window, so queued callbacks from previous sessions'
     * {@link InputConnection} instances are rejected even if the view later switches back to an
     * earlier session.
     *
     * <p>This epoch is intentionally NOT incremented inside {@link #onCreateInputConnection(EditorInfo)}
     * or during the initial {@code null -> session} attach on cold start: Android's cold-start IME
     * handshake ({@code WINDOW_FOCUS_GAIN} -> {@code SESSION_CREATED_BY_IME}) can invoke
     * {@code onCreateInputConnection()} before {@code attachSession()} runs or multiple times for
     * the same session while the IME remains bound to an earlier connection.
     */
    private long mInputSessionEpoch;

    /**
     * True while {@link InputConnection#finishComposingText()} is flushing already-typed composing
     * text so latched ExtraKeys modifiers ({@code CTRL}/{@code ALT}/{@code SHIFT}) are preserved
     * for the subsequent key event (e.g. {@code ExtraKeys SHIFT + Enter}) instead of being consumed
     * by or applied to the previously composed word.
     */
    private boolean mIsFinishingComposingText;

    /**
     * The cursor update mode last requested by the IME via
     * {@link InputConnection#requestCursorUpdates(int)}. A non-zero
     * {@link InputConnection#CURSOR_UPDATE_MONITOR} means that the cursor anchor info must be kept
     * up to date as the terminal content changes.
     */
    int mCursorUpdateMode;

    /** Whether a cursor anchor info update has already been posted for the next frame. */
    boolean mCursorAnchorInfoUpdatePending;
    private final CursorAnchorInfo.Builder mCursorAnchorInfoBuilder = new CursorAnchorInfo.Builder();
    private final Matrix mCursorAnchorMatrix = new Matrix();
    private final Matrix mLastCursorAnchorMatrix = new Matrix();
    private final int[] mCursorAnchorLocation = new int[2];
    private boolean mHasLastCursorAnchorInfo;
    boolean mLastCursorAnchorVisible;
    private float mLastCursorAnchorLeft;
    private float mLastCursorAnchorTop;
    private float mLastCursorAnchorBottom;
    private float mLastCursorAnchorBaseline;
    private final Runnable mCursorAnchorInfoUpdateRunnable = () -> {
        mCursorAnchorInfoUpdatePending = false;
        updateCursorAnchorInfo(false);
    };

    TerminalImeBridge(TerminalView view) {
        mView = view;
    }

    long getSessionEpoch() {
        return mInputSessionEpoch;
    }

    boolean isFinishingComposingText() {
        return mIsFinishingComposingText;
    }

    /**
     * Prepare IME state for attaching a different {@link TerminalSession}.
     *
     * @param hasPreviousSession {@code true} when switching away from an already attached session;
     *                           {@code false} on initial cold-start {@code null -> session} attach.
     * @return {@code true} if the view had an active {@link InputConnection} on a previous session
     *         and should call {@link TerminalView#restartInput()} once the new session is attached.
     */
    boolean onSessionReplacing(boolean hasPreviousSession) {
        final boolean hadInputConnection = mInputConnection != null;
        if (hasPreviousSession) {
            discardComposingAndInvalidateInputConnection();
        } else {
            clearComposingStateForInitialAttach();
        }
        return hasPreviousSession && hadInputConnection;
    }

    void resetCursorAnchorCache() {
        mHasLastCursorAnchorInfo = false;
    }

    void onDetached() {
        discardComposingAndInvalidateInputConnection();
        mView.removeCallbacks(mCursorAnchorInfoUpdateRunnable);
        mCursorAnchorInfoUpdatePending = false;
        mHasLastCursorAnchorInfo = false;
    }

    void onScreenOrScrollUpdated() {
        if ((mCursorUpdateMode & InputConnection.CURSOR_UPDATE_MONITOR) != 0) {
            scheduleCursorAnchorInfoUpdate();
        }
    }

    /**
     * Discard any in-progress IME composing text and advance {@link #mInputSessionEpoch} so
     * delayed callbacks from previous sessions cannot write into a newly attached session.
     */
    private void discardComposingAndInvalidateInputConnection() {
        mInputSessionEpoch++;
        if (mInputConnection != null) {
            Editable editable = mInputConnection.getEditable();
            if (editable != null) {
                BaseInputConnection.removeComposingSpans(editable);
                editable.clear();
            }
            mInputConnection = null;
        }
        mCursorUpdateMode = 0;
        mHasLastCursorAnchorInfo = false;
        mIsFinishingComposingText = false;
    }

    /**
     * Clear any stray local composing state before the initial {@code null -> session} attach
     * without advancing {@link #mInputSessionEpoch}, clearing {@link #mInputConnection}, or
     * resetting {@link #mCursorUpdateMode}, so an {@link InputConnection} created earlier during
     * cold start can seamlessly bind to the first session.
     */
    private void clearComposingStateForInitialAttach() {
        if (mInputConnection != null) {
            Editable editable = mInputConnection.getEditable();
            if (editable != null) {
                BaseInputConnection.removeComposingSpans(editable);
                editable.clear();
            }
        }
        mIsFinishingComposingText = false;
    }

    InputConnection onCreateInputConnection(EditorInfo outAttrs) {
        // The IME has to request cursor updates again for the new connection, like TextView does.
        mCursorUpdateMode = 0;
        mHasLastCursorAnchorInfo = false;

        // Ensure that inputType is only set if TerminalView is selected view with the keyboard and
        // an alternate view is not selected, like an EditText. This is necessary if an activity is
        // initially started with the alternate view or if activity is returned to from another app
        // and the alternate view was the one selected the last time.
        if (mView.mClient.isTerminalViewSelected()) {
            final int keyboardMode = mView.mClient.getKeyboardMode();
            if (keyboardMode == TerminalViewClient.KEYBOARD_MODE_IME) {
                // Report a real text field so that IMEs that need one, like CJK IMEs for candidate
                // selection, provide full composition and candidate UI. The composing text is kept
                // in the local editable of the input connection below and is only sent to the
                // terminal once it is committed, so no partial text reaches the terminal.
                // NO_SUGGESTIONS keeps the IME from showing its autocorrect/suggestion strip, which
                // does not apply to terminal input, but leaves composing and the CJK candidate bar
                // alone. A visible password field would suppress suggestions too, but it disables
                // composing as well, which breaks CJK input.
                outAttrs.inputType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_NORMAL | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
            } else if (keyboardMode == TerminalViewClient.KEYBOARD_MODE_SECURE) {
                // Some keyboards seems do not reset the internal state on TYPE_NULL.
                // Affects mostly Samsung stock keyboards.
                // https://github.com/termux/termux-app/issues/686
                // However, this is not a valid value as per AOSP since `InputType.TYPE_CLASS_*` is
                // not set and it logs a warning:
                // W/InputAttributes: Unexpected input class: inputType=0x00080090 imeOptions=0x02000000
                // https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:packages/inputmethods/LatinIME/java/src/com/android/inputmethod/latin/InputAttributes.java;l=79
                outAttrs.inputType = InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
            } else {
                // Using InputType.NULL is the most correct input type and avoids issues with other hacks.
                //
                // Previous keyboard issues:
                // https://github.com/termux/termux-packages/issues/25
                // https://github.com/termux/termux-app/issues/87.
                // https://github.com/termux/termux-app/issues/126.
                // https://github.com/termux/termux-app/issues/137 (japanese chars and TYPE_NULL).
                outAttrs.inputType = InputType.TYPE_NULL;
            }
        } else {
            // Corresponds to android:inputType="text"
            outAttrs.inputType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_NORMAL;
        }

        // Note that IME_ACTION_NONE cannot be used as that makes it impossible to input newlines using the on-screen
        // keyboard on Android TV (see https://github.com/termux/termux-app/issues/221).
        // IME_FLAG_NO_EXTRACT_UI stops the IME from showing its full-screen/half-screen extracted text overlay over
        // the terminal in landscape or large screen mode, where the terminal itself is already big enough.
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN | EditorInfo.IME_FLAG_NO_EXTRACT_UI;

        final long connectionEpoch = mInputSessionEpoch;
        mInputConnection = new BaseInputConnection(mView, true) {

            private TerminalSession mBoundSession = mView.mTermSession;
            private boolean mClosed;

            private boolean isCurrentEpoch() {
                if (mClosed || connectionEpoch != mInputSessionEpoch) {
                    return false;
                }
                if (mBoundSession == null && mView.mTermSession != null) {
                    mBoundSession = mView.mTermSession;
                }
                return mBoundSession == null || mBoundSession == mView.mTermSession;
            }

            private boolean isCurrentConnection() {
                return isCurrentEpoch() && mView.mTermSession != null;
            }

            @Override
            public void closeConnection() {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    super.closeConnection();
                } else {
                    finishComposingText();
                }
                mClosed = true;
                if (mInputConnection == this) {
                    mInputConnection = null;
                }
            }

            @Override
            public boolean requestCursorUpdates(int cursorUpdateMode) {
                if (!isCurrentEpoch()) return false;
                if (TerminalView.TERMINAL_VIEW_KEY_LOGGING_ENABLED) {
                    mView.mClient.logInfo(TerminalView.LOG_TAG, "IME: requestCursorUpdates(" + cursorUpdateMode + ")");
                }
                mCursorUpdateMode = cursorUpdateMode;
                if ((cursorUpdateMode & InputConnection.CURSOR_UPDATE_IMMEDIATE) != 0)
                    updateCursorAnchorInfo(true);
                return true;
            }

            @Override
            public boolean setComposingText(CharSequence text, int newCursorPosition) {
                if (!isCurrentConnection()) return false;
                // Track whichever live connection in the current epoch is holding composing text
                // so finalizeComposingIfActive() and session-switch cleanup act on its Editable.
                mInputConnection = this;
                return super.setComposingText(text, newCursorPosition);
            }

            @Override
            public boolean setComposingRegion(int start, int end) {
                if (!isCurrentConnection()) return false;
                mInputConnection = this;
                return super.setComposingRegion(start, end);
            }

            @Override
            public boolean finishComposingText() {
                if (TerminalView.TERMINAL_VIEW_KEY_LOGGING_ENABLED) {
                    mView.mClient.logInfo(TerminalView.LOG_TAG, "IME: finishComposingText()");
                }
                if (!isCurrentConnection()) {
                    Editable editable = getEditable();
                    if (editable != null) {
                        BaseInputConnection.removeComposingSpans(editable);
                        editable.clear();
                    }
                    return false;
                }
                super.finishComposingText();

                mIsFinishingComposingText = true;
                try {
                    flushEditable();
                } finally {
                    mIsFinishingComposingText = false;
                }
                return true;
            }

            @Override
            public boolean commitText(CharSequence text, int newCursorPosition) {
                if (TerminalView.TERMINAL_VIEW_KEY_LOGGING_ENABLED) {
                    mView.mClient.logInfo(TerminalView.LOG_TAG, "IME: commitText(\"" + text + "\", " + newCursorPosition + ")");
                }
                if (!isCurrentConnection()) {
                    Editable editable = getEditable();
                    if (editable != null) {
                        BaseInputConnection.removeComposingSpans(editable);
                        editable.clear();
                    }
                    return false;
                }
                super.commitText(text, newCursorPosition);
                flushEditable();
                return true;
            }

            private void flushEditable() {
                // A shortcut can synchronously attach another session and clear this Editable.
                // Also leave any new composition started during dispatch untouched.
                final Editable content = getEditable();
                final String textSnapshot = content.toString();
                content.clear();
                if (mView.mEmulator != null && isCurrentConnection()) sendTextToTerminal(textSnapshot);
            }

            @Override
            public boolean deleteSurroundingText(int leftLength, int rightLength) {
                if (TerminalView.TERMINAL_VIEW_KEY_LOGGING_ENABLED) {
                    mView.mClient.logInfo(TerminalView.LOG_TAG, "IME: deleteSurroundingText(" + leftLength + ", " + rightLength + ")");
                }
                if (!isCurrentConnection()) return false;
                sendSurroundingDeleteKeys(leftLength, rightLength);
                return super.deleteSurroundingText(leftLength, rightLength);
            }

            @Override
            public boolean deleteSurroundingTextInCodePoints(int beforeLength, int afterLength) {
                if (TerminalView.TERMINAL_VIEW_KEY_LOGGING_ENABLED) {
                    mView.mClient.logInfo(TerminalView.LOG_TAG, "IME: deleteSurroundingTextInCodePoints(" + beforeLength + ", " + afterLength + ")");
                }
                if (!isCurrentConnection()) return false;
                sendSurroundingDeleteKeys(beforeLength, afterLength);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    return super.deleteSurroundingTextInCodePoints(beforeLength, afterLength);
                }
                return true;
            }

            private void sendSurroundingDeleteKeys(int beforeLength, int afterLength) {
                // The stock Samsung keyboard with 'Auto check spelling' enabled sends beforeLength > 1.
                if (beforeLength > 0) {
                    KeyEvent down = new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL);
                    KeyEvent up = new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL);
                    for (int i = 0; i < beforeLength && isCurrentConnection(); i++) {
                        sendKeyEvent(down);
                        if (isCurrentConnection()) sendKeyEvent(up);
                    }
                }
                if (afterLength > 0) {
                    KeyEvent down = new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_FORWARD_DEL);
                    KeyEvent up = new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_FORWARD_DEL);
                    for (int i = 0; i < afterLength && isCurrentConnection(); i++) {
                        sendKeyEvent(down);
                        if (isCurrentConnection()) sendKeyEvent(up);
                    }
                }
            }

            @Override
            public boolean sendKeyEvent(KeyEvent event) {
                if (event == null || !isCurrentConnection()) return false;
                final int action = event.getAction();
                if (event.isSystem() || action == KeyEvent.ACTION_MULTIPLE) return super.sendKeyEvent(event);

                // BaseInputConnection queues events for the focused view. By delivery time this
                // same view might already be showing a different shell.
                final int keyCode = event.getKeyCode();
                if (mView.onKeyPreIme(keyCode, event)) return true;
                if (!isCurrentConnection()) return false;
                if (action == KeyEvent.ACTION_DOWN) return mView.onKeyDown(keyCode, event);
                if (action == KeyEvent.ACTION_UP) return mView.onKeyUp(keyCode, event);
                return false;
            }

            private void sendTextToTerminal(String text) {
                final TerminalSession targetSession = mView.mTermSession;
                final long targetEpoch = mInputSessionEpoch;
                final int textLengthInChars = text.length();
                if (textLengthInChars == 0) return;

                // Modifiers may be latched on the extra keys bar, and reading them clears them, so they
                // are read once here and passed on to inputCodePoint() below. Do not consume latched
                // modifiers when flushing an already-typed composition in finishComposingText(), or
                // ExtraKeys SHIFT/CTRL/ALT meant for the following key (e.g. Shift+Enter) is lost.
                final boolean consumeModifiers = !mIsFinishingComposingText;
                final boolean controlDown = consumeModifiers && mView.mClient.readControlKey();
                final boolean altDown = consumeModifiers && mView.mClient.readAltKey();
                final boolean shiftDown = consumeModifiers && mView.mClient.readShiftKey();
                // The client may want to act on the selected text, like copying it on Ctrl+C, and it
                // has to get the chance before the selection is cleared below. Key events get the
                // same chance in onKeyDown().
                if (consumeModifiers && mView.isSelectingText() &&
                    mView.mClient.onTextInputWhileSelectingText(text, controlDown, altDown, shiftDown)) {
                    return;
                }
                mView.stopTextSelectionMode();
                for (int i = 0; i < textLengthInChars; i++) {
                    // Include the epoch: a shortcut can even switch away and back (ABA).
                    if (mView.mTermSession != targetSession || mInputSessionEpoch != targetEpoch || mClosed) return;
                    char firstChar = text.charAt(i);
                    int codePoint;
                    if (Character.isHighSurrogate(firstChar)) {
                        if (i + 1 < textLengthInChars && Character.isLowSurrogate(text.charAt(i + 1))) {
                            codePoint = Character.toCodePoint(firstChar, text.charAt(++i));
                        } else {
                            // Unpaired high surrogate: emit replacement char without swallowing the next char.
                            codePoint = TerminalEmulator.UNICODE_REPLACEMENT_CHAR;
                        }
                    } else if (Character.isLowSurrogate(firstChar)) {
                        codePoint = TerminalEmulator.UNICODE_REPLACEMENT_CHAR;
                    } else {
                        codePoint = firstChar;
                    }

                    int unshiftedCodePoint = codePoint;
                    // Check onKeyDown() for details.
                    if (shiftDown)
                        codePoint = Character.toUpperCase(codePoint);

                    boolean ctrlHeld = false;
                    if (codePoint == '\n' || codePoint == '\r') {
                        // The AOSP keyboard and descendants send \n as text when the enter key is pressed,
                        // instead of a key event like most other keyboard apps. A terminal expects \r for
                        // the enter key, and must not misclassify it as synthetic Ctrl+M under Kitty/modifyOtherKeys.
                        codePoint = '\r';
                        unshiftedCodePoint = '\r';
                    } else if (codePoint == '\t') {
                        // Preserve Tab as '\t' rather than converting it into synthetic Ctrl+I.
                        unshiftedCodePoint = '\t';
                    } else if (codePoint <= 31 && codePoint != 27) {
                        // E.g. penti keyboard for ctrl input.
                        ctrlHeld = true;
                        switch (codePoint) {
                            case 31:
                                codePoint = '_';
                                break;
                            case 30:
                                codePoint = '^';
                                break;
                            case 29:
                                codePoint = ']';
                                break;
                            case 28:
                                codePoint = '\\';
                                break;
                            default:
                                codePoint += 96;
                                break;
                        }
                        unshiftedCodePoint = codePoint;
                    }

                    mView.inputCodePointInternal(TerminalView.KEY_EVENT_SOURCE_SOFT_KEYBOARD, codePoint, unshiftedCodePoint,
                        ctrlHeld || controlDown, altDown, shiftDown, false);
                }
            }

        };
        return mInputConnection;
    }

    /**
     * Commit any in-progress IME composing text before input that bypasses the IME is written to
     * the terminal, so that it is not committed after that input.
     *
     * <p>The composing span is set by {@link BaseInputConnection#setComposingText(CharSequence, int)}
     * and removed by {@link BaseInputConnection#finishComposingText()}, so it is both the "is
     * composing" signal and the guard against recursing back here from the
     * {@link TerminalView#inputCodePoint} calls that committing makes.
     */
    void finalizeComposingIfActive() {
        if (mInputConnection == null) return;
        final Editable editable = mInputConnection.getEditable();
        if (BaseInputConnection.getComposingSpanStart(editable) < 0) return;
        mInputConnection.finishComposingText();
        // Some IMEs keep the committed text in their own composing buffer, so restart the input
        // connection to make them drop it.
        mView.post(mView::restartInput);
    }

    /**
     * Report the terminal cursor position and the view coordinates to the IME, so that IME windows
     * like the candidate bar can be shown next to the terminal cursor instead of at the bottom of the
     * screen. Only called if the IME requested cursor updates via
     * {@link InputConnection#requestCursorUpdates(int)}.
     */
    private void updateCursorAnchorInfo(boolean force) {
        final TerminalEmulator emulator = mView.mEmulator;
        final TerminalRenderer renderer = mView.mRenderer;
        if (emulator == null || renderer == null) return;

        InputMethodManager imm = (InputMethodManager) mView.getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm == null) return;

        final int visibleRow = emulator.getCursorRow() - mView.mTopRow;
        final boolean visible = visibleRow >= 0 && visibleRow < emulator.mRows;
        final float left;
        final float top;
        final float bottom;
        final float baseline;
        if (visible) {
            // Use the same geometry as `TerminalRenderer`, where the baseline of a row is at
            // `(row + 1) * mFontLineSpacing` and its cell is `mFontLineSpacing` high, starting at
            // `visibleRow * mFontLineSpacing + mFontLineSpacingAndAscent` (`-mFontAscent` above baseline).
            left = emulator.getCursorCol() * renderer.mFontWidth;
            top = visibleRow * renderer.mFontLineSpacing + renderer.mFontLineSpacingAndAscent;
            bottom = top + renderer.mFontLineSpacing;
            baseline = (visibleRow + 1) * renderer.mFontLineSpacing;
        } else {
            // The cursor is scrolled out of view, so there is nothing for the IME to anchor to.
            left = 0f;
            top = 0f;
            bottom = 0f;
            baseline = 0f;
        }

        // The IME expects the insertion marker in view local coordinates, so that the matrix maps
        // them to screen coordinates.
        mCursorAnchorMatrix.set(mView.getMatrix());
        mView.getLocationOnScreen(mCursorAnchorLocation);
        mCursorAnchorMatrix.postTranslate(mCursorAnchorLocation[0], mCursorAnchorLocation[1]);

        if (!force && mHasLastCursorAnchorInfo
            && visible == mLastCursorAnchorVisible
            && left == mLastCursorAnchorLeft
            && top == mLastCursorAnchorTop
            && bottom == mLastCursorAnchorBottom
            && baseline == mLastCursorAnchorBaseline
            && mCursorAnchorMatrix.equals(mLastCursorAnchorMatrix)) {
            return;
        }

        mHasLastCursorAnchorInfo = true;
        mLastCursorAnchorVisible = visible;
        mLastCursorAnchorLeft = left;
        mLastCursorAnchorTop = top;
        mLastCursorAnchorBottom = bottom;
        mLastCursorAnchorBaseline = baseline;
        mLastCursorAnchorMatrix.set(mCursorAnchorMatrix);

        mCursorAnchorInfoBuilder.reset();
        mCursorAnchorInfoBuilder.setInsertionMarkerLocation(
            left, top, baseline, bottom,
            visible ? CursorAnchorInfo.FLAG_HAS_VISIBLE_REGION : CursorAnchorInfo.FLAG_HAS_INVISIBLE_REGION);
        mCursorAnchorInfoBuilder.setMatrix(mCursorAnchorMatrix);
        imm.updateCursorAnchorInfo(mView, mCursorAnchorInfoBuilder.build());
    }

    /**
     * Post a cursor anchor info update for the next frame, coalescing the updates of a frame into a
     * single one, since the terminal content can change many times per frame.
     */
    private void scheduleCursorAnchorInfoUpdate() {
        if (mCursorAnchorInfoUpdatePending) return;
        mCursorAnchorInfoUpdatePending = true;
        mView.postOnAnimation(mCursorAnchorInfoUpdateRunnable);
    }
}
