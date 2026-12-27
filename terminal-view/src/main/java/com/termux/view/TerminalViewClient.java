package com.termux.view;

import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

import com.termux.terminal.TerminalSession;

/**
 * The interface for communication between {@link TerminalView} and its client. It allows for getting
 * various  configuration options from the client and for sending back data to the client like logs,
 * key events, both hardware and IME (which makes it different from that available with
 * {@link View#setOnKeyListener(View.OnKeyListener)}, etc. It must be set for the
 * {@link TerminalView} through {@link TerminalView#setTerminalViewClient(TerminalViewClient)}.
 */
public interface TerminalViewClient {

    /**
     * Callback function on scale events according to {@link ScaleGestureDetector#getScaleFactor()}.
     */
    float onScale(float scale);



    /**
     * On a single tap on the terminal if terminal mouse reporting not enabled.
     */
    void onSingleTapUp(MotionEvent e);

    /**
     * Whether a primary click/tap at {@code event} carries a modifier (such as {@code Ctrl+Click}
     * on a URL) that should be intercepted by the client instead of being forwarded to mouse-aware
     * terminal programs on button press.
     */
    default boolean shouldInterceptModifiedTap(MotionEvent event) {
        return false;
    }

    /**
     * Handle a modified single tap or primary mouse click (such as {@code Ctrl+Click} to open a URL
     * or {@code Ctrl+Shift+Click} to copy it), taking precedence over terminal mouse tracking.
     *
     * @return {@code true} if the tap was consumed.
     */
    default boolean onModifiedSingleTap(MotionEvent event) {
        return false;
    }

    /**
     * Whether hovering with a mouse pointer at {@code event} targets a clickable URL, used to
     * display a hand pointer icon on API 24+.
     */
    default boolean isClickableUrlAt(MotionEvent event) {
        return false;
    }

    /**
     * Whether {@code Shift} is active for {@code event} (either held on a hardware keyboard or
     * latched on the extra keys bar, without consuming a latched modifier yet), used to let
     * {@code Shift+Left} bypass TUI mouse tracking on an external mouse.
     */
    default boolean isShiftModifierActive(MotionEvent event) {
        return (event.getMetaState() & KeyEvent.META_SHIFT_ON) != 0;
    }

    boolean shouldBackButtonBeMappedToEscape();

    boolean shouldEnforceCharBasedInput();

    /** The {@code inputType} passed to the IME is {@link android.text.InputType#TYPE_NULL}. */
    int KEYBOARD_MODE_STANDARD = 0;
    /** The {@code inputType} passed to the IME is normal text input, for IMEs that need a real text field. */
    int KEYBOARD_MODE_IME = 1;
    /** The {@code inputType} passed to the IME is a visible password, which disables suggestions. */
    int KEYBOARD_MODE_SECURE = 2;

    /**
     * The keyboard mode that defines the {@code inputType} reported to the IME. Defaults to
     * {@link #KEYBOARD_MODE_SECURE} if {@link #shouldEnforceCharBasedInput()} is {@code true}, and
     * to {@link #KEYBOARD_MODE_STANDARD} otherwise.
     */
    default int getKeyboardMode() {
        return shouldEnforceCharBasedInput() ? KEYBOARD_MODE_SECURE : KEYBOARD_MODE_STANDARD;
    }

    boolean shouldUseCtrlSpaceWorkaround();

    boolean isTerminalViewSelected();



    void copyModeChanged(boolean copyMode);



    /** Whether this key acts as a modifier without producing input. Must not change modifier state. */
    default boolean isVirtualModifierKey(int keyCode, KeyEvent event) {
        return false;
    }

    /**
     * Whether a client binding declined the key for terminal passthrough. The effective
     * {@link com.termux.terminal.KeyHandler} modifiers include already-consumed sticky keys.
     */
    default boolean shouldBypassLocalScrollShortcut(int keyCode, KeyEvent event, int keyMod) {
        return false;
    }

    boolean onKeyDown(int keyCode, KeyEvent e, TerminalSession session);

    /**
     * Called from {@link TerminalView#onKeyDown(int, KeyEvent)} when a key is pressed while text is
     * selected, before the selection is cleared, so that the client can act on the selected text.
     *
     * @return {@code true} if the key was consumed, otherwise {@code false} to let the selection be
     * cleared and the key be processed as usual.
     */
    default boolean onKeyDownWhileSelectingText(int keyCode, KeyEvent e) {
        return false;
    }

    /**
     * Called from {@link TerminalView} when text is about to be written to the terminal while text
     * is selected, before the selection is cleared. The counterpart of
     * {@link #onKeyDownWhileSelectingText(int, KeyEvent)} for input that does not arrive as a
     * {@link KeyEvent}, like text committed by the IME.
     *
     * @return {@code true} if the text was consumed, otherwise {@code false} to let the selection be
     * cleared and the text be written as usual.
     */
    default boolean onTextInputWhileSelectingText(CharSequence text, boolean controlDown) {
        return false;
    }

    /**
     * Full-modifier overload of {@link #onTextInputWhileSelectingText(CharSequence, boolean)} so
     * clients receive the exact modifier snapshot without inferring Shift or dropping Alt.
     */
    default boolean onTextInputWhileSelectingText(CharSequence text, boolean controlDown, boolean altDown, boolean shiftDown) {
        return onTextInputWhileSelectingText(text, controlDown);
    }

    /** Called on a three-finger tap, used to open the session drawer. */
    default boolean onThreeFingerTap() {
        return false;
    }

    /**
     * Called on release of a single-finger horizontal session swipe, or when a two-finger
     * horizontal swipe wins arbitration against pinch zoom. Left requests the next session
     * and right requests the previous session, before any client-side reversal preference.
     *
     * @param forward {@code true} to switch to the next session, {@code false} for the previous one.
     */
    default boolean onSessionSwipe(boolean forward) {
        return false;
    }

    boolean onKeyUp(int keyCode, KeyEvent e);

    boolean onLongPress(MotionEvent event);



    boolean readControlKey();

    boolean readAltKey();

    boolean readShiftKey();

    boolean readFnKey();



    boolean onCodePoint(int codePoint, boolean ctrlDown, TerminalSession session);

    /**
     * Full-modifier overload of {@link #onCodePoint(int, boolean, TerminalSession)} carrying the
     * exact modifier snapshot (Ctrl, Alt, Shift) read once by {@link TerminalView}.
     */
    default boolean onCodePoint(int codePoint, boolean ctrlDown, boolean altDown, boolean shiftDown, TerminalSession session) {
        return onCodePoint(codePoint, ctrlDown, session);
    }

    /**
     * Full-modifier overload that also identifies whether {@code Ctrl} originated directly from a
     * {@link KeyEvent} (as opposed to virtual ExtraKeys/IME modifiers), so hardware-shortcut
     * disablement is respected consistently when {@code onKeyDown} falls through to code-point input.
     */
    default boolean onCodePoint(int codePoint, boolean ctrlDown, boolean altDown, boolean shiftDown,
                                boolean hardwareCtrlFromEvent, TerminalSession session) {
        return onCodePoint(codePoint, ctrlDown, altDown, shiftDown, session);
    }


    void onEmulatorSet();


    void logError(String tag, String message);

    void logWarn(String tag, String message);

    void logInfo(String tag, String message);

    void logDebug(String tag, String message);

    void logVerbose(String tag, String message);

    void logStackTraceWithMessage(String tag, String message, Exception e);

    void logStackTrace(String tag, Exception e);

}
