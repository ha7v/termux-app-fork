package com.termux.view;

import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.view.ActionMode;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MotionEvent;
import android.view.PointerIcon;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewTreeObserver;
import android.view.accessibility.AccessibilityManager;
import android.view.autofill.AutofillManager;
import android.view.autofill.AutofillValue;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;

import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;

import com.termux.terminal.KeyHandler;
import com.termux.terminal.KeyboardProtocol;
import com.termux.terminal.TerminalBuffer.ResizeAnchor;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalSession;
import com.termux.terminal.TextStyle;
import com.termux.view.textselection.TextSelectionCursorController;

/** View displaying and interacting with a {@link TerminalSession}. */
public final class TerminalView extends View {

    /** Log terminal view key and IME events. */
    static boolean TERMINAL_VIEW_KEY_LOGGING_ENABLED = false;

    /** The currently displayed terminal session, whose emulator is {@link #mEmulator}. */
    public TerminalSession mTermSession;
    /** Our terminal emulator whose session is {@link #mTermSession}. */
    public TerminalEmulator mEmulator;

    public TerminalRenderer mRenderer;

    public TerminalViewClient mClient;

    private TextSelectionCursorController mTextSelectionCursorController;

    private Handler mTerminalCursorBlinkerHandler;
    private TerminalCursorBlinkerRunnable mTerminalCursorBlinkerRunnable;
    private int mTerminalCursorBlinkerRate;
    private boolean mCursorInvisibleIgnoreOnce;
    public static final int TERMINAL_CURSOR_BLINK_RATE_MIN = 100;
    public static final int TERMINAL_CURSOR_BLINK_RATE_MAX = 2000;

    /** The top row of text to display. Ranges from -activeTranscriptRows to 0. */
    int mTopRow;
    int[] mDefaultSelectors = new int[]{-1,-1,-1,-1};

    /** Sentinel value indicating no mouse button press is currently forwarded to the emulator. */
    static final int NO_FORWARDED_MOUSE_BUTTON = -1;

    private int mScrollbarColor;

    /** Owns touch, external mouse, pinch-zoom, momentum fling, and selection edge auto-scroll. */
    final TerminalTouchController mTouchController;

    /** If non-zero, this is the last unicode code point received if that was a combining character. */
    int mCombiningAccent;

    /** Owns IME InputConnection, session-isolation epoch, composing text, and CursorAnchorInfo. */
    final TerminalImeBridge mImeBridge = new TerminalImeBridge(this);

    /**
     * The current AutoFill type returned for {@link View#getAutofillType()} by {@link #getAutofillType()}.
     *
     * The default is {@link #AUTOFILL_TYPE_NONE} so that AutoFill UI, like toolbar above keyboard
     * is not shown automatically, like on Activity starts/View create. This value should be updated
     * to required value, like {@link #AUTOFILL_TYPE_TEXT} before calling
     * {@link AutofillManager#requestAutofill(View)} so that AutoFill UI shows. The updated value
     * set will automatically be restored to {@link #AUTOFILL_TYPE_NONE} in
     * {@link #autofill(AutofillValue)} so that AutoFill UI isn't shown anymore by calling
     * {@link #resetAutoFill()}.
     */
    @RequiresApi(api = Build.VERSION_CODES.O)
    private int mAutoFillType = AUTOFILL_TYPE_NONE;

    /**
     * The current AutoFill type returned for {@link View#getImportantForAutofill()} by
     * {@link #getImportantForAutofill()}.
     *
     * The default is {@link #IMPORTANT_FOR_AUTOFILL_NO} so that view is not considered important
     * for AutoFill. This value should be updated to required value, like
     * {@link #IMPORTANT_FOR_AUTOFILL_YES} before calling {@link AutofillManager#requestAutofill(View)}
     * so that Android and apps consider the view as important for AutoFill to process the request.
     * The updated value set will automatically be restored to {@link #IMPORTANT_FOR_AUTOFILL_NO} in
     * {@link #autofill(AutofillValue)} by calling {@link #resetAutoFill()}.
     */
    @RequiresApi(api = Build.VERSION_CODES.O)
    private int mAutoFillImportance = IMPORTANT_FOR_AUTOFILL_NO;

    /**
     * The current AutoFill hints returned for {@link View#getAutofillHints()} ()} by {@link #getAutofillHints()} ()}.
     *
     * The default is an empty `string[]`. This value should be updated to required value. The
     * updated value set will automatically be restored an empty `string[]` in
     * {@link #autofill(AutofillValue)} by calling {@link #resetAutoFill()}.
     */
    private String[] mAutoFillHints = new String[0];
    private boolean mAutofillRequestActive;
    private long mAutofillRequestEpoch;

    private final boolean mAccessibilityEnabled;

    /** The {@link KeyEvent} is generated from a virtual keyboard, like manually with the {@link KeyEvent#KeyEvent(int, int)} constructor. */
    public final static int KEY_EVENT_SOURCE_VIRTUAL_KEYBOARD = KeyCharacterMap.VIRTUAL_KEYBOARD; // -1

    /** The {@link KeyEvent} is generated from a non-physical device, like if 0 value is returned by {@link KeyEvent#getDeviceId()}. */
    public final static int KEY_EVENT_SOURCE_SOFT_KEYBOARD = 0;

    static final String LOG_TAG = "TerminalView";

    public TerminalView(Context context, AttributeSet attributes) { // NO_UCD (unused code)
        super(context, attributes);
        mTouchController = new TerminalTouchController(this);
        AccessibilityManager am = (AccessibilityManager) context.getSystemService(Context.ACCESSIBILITY_SERVICE);
        mAccessibilityEnabled = am.isEnabled();
    }



    /**
     * @param client The {@link TerminalViewClient} interface implementation to allow
     *                           for communication between {@link TerminalView} and its client.
     */
    public void setTerminalViewClient(TerminalViewClient client) {
        this.mClient = client;
    }

    /**
     * Sets whether terminal view key logging is enabled or not.
     *
     * @param value The boolean value that defines the state.
     */
    public void setIsTerminalViewKeyLoggingEnabled(boolean value) {
        TERMINAL_VIEW_KEY_LOGGING_ENABLED = value;
    }



    /**
     * Attach a {@link TerminalSession} to this view.
     *
     * @param session The {@link TerminalSession} this view will be displaying.
     */
    public boolean attachSession(TerminalSession session) {
        mTouchController.stopScrollingAndFling();
        if (session == mTermSession) return false;

        final TerminalSession previousSession = mTermSession;
        final boolean shouldRestartInput = mImeBridge.onSessionReplacing(previousSession != null);
        cancelRequestAutoFill();

        observeViewport(null);
        mTouchController.onSessionReplacing(previousSession != null);
        discardSelection();
        if (mEmulator != null) {
            // updateSize() may be deferred while the new terminal has no layout yet.
            setTerminalCursorBlinkerState(false, false);
            mEmulator.reportFocusChange(false);
        }
        mTouchController.resetMouseMotionState();
        mImeBridge.resetCursorAnchorCache();

        mTermSession = session;
        mEmulator = null;
        mCombiningAccent = 0;

        // The emulator's cached value will be read in `updateSize()` when emulator is set.
        setTopRow(0, false);

        updateSize();

        // Wait with enabling the scrollbar until we have a terminal to get scroll position from.
        setVerticalScrollBarEnabled(true);

        if (shouldRestartInput) {
            restartInput();
        }

        return true;
    }

    @Override
    public InputConnection onCreateInputConnection(EditorInfo outAttrs) {
        return mImeBridge.onCreateInputConnection(outAttrs);
    }

    /** Cancel active flings and flush any in-progress IME composing text before pasting into the current session. */
    public void flushComposingText() {
        cancelFling();
        mImeBridge.finalizeComposingIfActive();
    }

    @Override
    protected int computeVerticalScrollRange() {
        return mEmulator == null ? 1 : mEmulator.getScreen().getActiveRows();
    }

    @Override
    protected int computeVerticalScrollExtent() {
        return mEmulator == null ? 1 : mEmulator.mRows;
    }

    @Override
    protected int computeVerticalScrollOffset() {
        return mEmulator == null ? 0 : mEmulator.getScreen().getActiveTranscriptRows() + mTopRow;
    }

    /** The renderer scrolls in terminal rows. Never also translate its canvas in native pixels. */
    @Override
    public void scrollTo(int x, int y) {
        super.scrollTo(0, 0);
    }

    private void updateScrollbarColor() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || mEmulator == null) return;
        int foreground = mEmulator.mColors.mCurrentColors[mEmulator.isReverseVideo()
            ? TextStyle.COLOR_INDEX_BACKGROUND : TextStyle.COLOR_INDEX_FOREGROUND];
        int color = 0x66000000 | (foreground & 0xffffff);
        if (color == mScrollbarColor) return;
        mScrollbarColor = color;
        GradientDrawable thumb = new GradientDrawable();
        thumb.setSize(Math.round(4 * getResources().getDisplayMetrics().density), -1);
        thumb.setColor(color);
        setVerticalScrollbarThumbDrawable(thumb);
    }

    private TerminalEmulator mObservedEmulator;
    private final TerminalEmulator.ViewportListener mViewportListener = new TerminalEmulator.ViewportListener() {
        @Override
        public boolean isViewportHeld() {
            return mObservedEmulator == mEmulator && (hasSelection()
                || (mTouchController.isScrollingOrFlinging() && !mEmulator.isMouseTrackingActive()));
        }

        @Override
        public void onScroll(int topMargin, int bottomMargin) {
            if (mObservedEmulator == mEmulator && hasSelection()
                && !mTextSelectionCursorController.onScroll(topMargin, bottomMargin)) {
                discardSelection();
            }
        }

        @Override
        public void onScreenChanged() {
            if (mObservedEmulator != mEmulator) return;
            discardSelection();
            onScreenResized(null);
        }

        @Override
        public ResizeAnchor[] getSelectionAnchorsForResize(int newColumns) {
            if (mObservedEmulator != mEmulator || !hasSelection()) return null;
            return mTextSelectionCursorController.getSelectionAnchorsForResize(newColumns);
        }

        @Override
        public void onScreenResized(ResizeAnchor[] selectionAnchors) {
            if (mObservedEmulator != mEmulator) return;
            mTouchController.stopScrollingAndFling();
            if (hasSelection() && !mTextSelectionCursorController.onResize(selectionAnchors)) {
                discardSelection();
            }
            setTopRow(mEmulator.getTopRow(), false);
        }

        @Override
        public void onUserInput() {
            if (mObservedEmulator != mEmulator) return;
            mTouchController.stopScrollingAndFling();
            setTopRow(mEmulator.getTopRow(), false);
        }
    };

    /** Also bind lazily for hosts that supply an emulator without a TerminalSession. */
    void observeViewport(TerminalEmulator emulator) {
        if (mObservedEmulator == emulator) return;
        if (mObservedEmulator != null) mObservedEmulator.removeViewportListener(mViewportListener);
        mObservedEmulator = emulator;
        if (emulator != null) emulator.setViewportListener(mViewportListener);
    }

    public void onScreenUpdated() {
        if (mEmulator == null) return;
        int previous = mTopRow;
        setTopRow(mEmulator.getTopRow(), false);
        mImeBridge.onScreenOrScrollUpdated();
        if (mAccessibilityEnabled && previous == mTopRow) setContentDescription(getText());
        updateScrollbarColor();
        invalidate();
    }

    /** Output never overrides a reading position, regardless of the old skip-scrolling hint. */
    public void onScreenUpdated(boolean skipScrolling) {
        onScreenUpdated();
    }

    /** This must be called by the hosting activity in {@link Activity#onContextMenuClosed(Menu)}
     * when context menu for the {@link TerminalView} is started by
     * {@link TextSelectionCursorController#ACTION_MORE} is closed. */
    public void onContextMenuClosed(Menu menu) {
        // Unset the stored text since it shouldn't be used anymore and should be cleared from memory
        unsetStoredSelectedText();
    }

    /**
     * Sets the text size, which in turn sets the number of rows and columns.
     *
     * @param textSize the new font size, in density-independent pixels.
     */
    public void setTextSize(int textSize) {
        mRenderer = new TerminalRenderer(textSize, mRenderer == null ? Typeface.MONOSPACE : mRenderer.mTypeface);
        updateSize();
    }

    public void setTypeface(Typeface newTypeface) {
        mRenderer = new TerminalRenderer(mRenderer.mTextSize, newTypeface);
        updateSize();
        invalidate();
    }

    @Override
    public boolean onCheckIsTextEditor() {
        return true;
    }

    @Override
    public boolean isOpaque() {
        return true;
    }

    /**
     * Get the zero indexed column and row of the terminal view for the
     * position of the event.
     *
     * @param event The event with the position to get the column and row for.
     * @param relativeToScroll If true the column number will take the scroll
     * position into account. E.g. if scrolled 3 lines up and the event
     * position is in the top left, column will be -3 if relativeToScroll is
     * true and 0 if relativeToScroll is false.
     * @return Array with the column and row.
     */
    public int[] getColumnAndRow(MotionEvent event, boolean relativeToScroll) {
        return new int[] { pixelToCol(event.getX()), pixelToRow(event.getY(), relativeToScroll) };
    }

    /** Send a single mouse event code to the terminal. */
    void sendMouseEventCode(MotionEvent e, int button, boolean pressed) {
        mTouchController.sendMouseEventCode(e, button, pressed);
    }

    /** Send a single mouse event at a view-relative pixel position. */
    void sendMouseEventCodeAt(int button, float x, float y, boolean pressed) {
        mTouchController.sendMouseEventCodeAt(button, x, y, pressed);
    }

    /** A disappearing handle must not stop the other handle's drag. */
    public void stopDragAutoScroll(Runnable owner) {
        mTouchController.stopDragAutoScroll(owner);
    }

    /** Shared timed edge scroll for touch, mouse and handles. Reproject the pointer after each row. */
    public void updateDragAutoScroll(float y, Runnable updateSelection) {
        mTouchController.updateDragAutoScroll(y, updateSelection);
    }

    void cancelFling() {
        mTouchController.cancelFling();
    }

    int pixelToCol(float x) {
        return (int) (x / mRenderer.mFontWidth);
    }

    int pixelToRow(float y) {
        return pixelToRow(y, true);
    }

    int pixelToRow(float y, boolean relativeToScroll) {
        int row = (int) ((y - mRenderer.mFontLineSpacingAndAscent) / mRenderer.mFontLineSpacing);
        return relativeToScroll ? row + mTopRow : row;
    }

    boolean awakenTerminalScrollBars() {
        return awakenScrollBars();
    }

    /**
     * Flush any active IME composition before non-IME input proceeds, returning {@code false} if
     * flushing triggered a synchronous session switch or detach (advancing the IME session epoch).
     */
    private boolean flushComposingForBypassInput(long expectedEpoch, boolean flushComposing) {
        if (flushComposing) {
            mImeBridge.finalizeComposingIfActive();
        }
        return expectedEpoch == mImeBridge.getSessionEpoch();
    }

    void pasteFromClipboard() {
        cancelFling();
        final long inputEpoch = mImeBridge.getSessionEpoch();
        if (!flushComposingForBypassInput(inputEpoch, true) || mEmulator == null) return;
        ClipboardManager clipboardManager = (ClipboardManager) getContext().getSystemService(Context.CLIPBOARD_SERVICE);
        ClipData clipData = clipboardManager != null ? clipboardManager.getPrimaryClip() : null;
        if (clipData != null && clipData.getItemCount() > 0) {
            ClipData.Item clipItem = clipData.getItemAt(0);
            if (clipItem != null) {
                CharSequence text = clipItem.coerceToText(getContext());
                if (!TextUtils.isEmpty(text)) mEmulator.paste(text.toString());
            }
        }
    }

    /** Perform a scroll, either from dragging the screen or by scrolling a mouse wheel. */
    void doScroll(MotionEvent event, int rowsDown) {
        mTouchController.doScroll(event, rowsDown);
    }

    /** Explicit local scrolling, including Shift+Page even when a program tracks the mouse. */
    void scrollHistoryBy(int rows) {
        int previous = mTopRow;
        setTopRow(mTopRow + rows);
        if (mTopRow != previous) awakenScrollBars();
    }

    @RequiresApi(api = Build.VERSION_CODES.N)
    @Override
    public PointerIcon onResolvePointerIcon(MotionEvent event, int pointerIndex) {
        PointerIcon icon = mTouchController.resolvePointerIcon(event);
        return icon != null ? icon : super.onResolvePointerIcon(event, pointerIndex);
    }

    /** Overriding {@link View#onGenericMotionEvent(MotionEvent)}. */
    @Override
    public boolean onGenericMotionEvent(MotionEvent event) {
        return mTouchController.onGenericMotionEvent(event);
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    @TargetApi(23)
    public boolean onTouchEvent(MotionEvent event) {
        return mTouchController.onTouchEvent(event);
    }

    @Override
    public boolean onKeyPreIme(int keyCode, KeyEvent event) {
        if (TERMINAL_VIEW_KEY_LOGGING_ENABLED)
            mClient.logInfo(LOG_TAG, "onKeyPreIme(keyCode=" + keyCode + ", event=" + event + ")");
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            cancelRequestAutoFill();
            if (isSelectingText()) {
                stopTextSelectionMode();
                return true;
            } else if (mClient.shouldBackButtonBeMappedToEscape()) {
                // Intercept back button to treat it as escape:
                switch (event.getAction()) {
                    case KeyEvent.ACTION_DOWN:
                        return onKeyDown(keyCode, event);
                    case KeyEvent.ACTION_UP:
                        return onKeyUp(keyCode, event);
                }
            }
        } else if (mClient.shouldUseCtrlSpaceWorkaround() &&
                   keyCode == KeyEvent.KEYCODE_SPACE && event.isCtrlPressed()) {
            /* ctrl+space does not work on some ROMs without this workaround.
               However, this breaks it on devices where it works out of the box. */
            switch (event.getAction()) {
                case KeyEvent.ACTION_DOWN:
                    return onKeyDown(keyCode, event);
                case KeyEvent.ACTION_UP:
                    return onKeyUp(keyCode, event);
            }
        }
        return super.onKeyPreIme(keyCode, event);
    }

    @Override
    public boolean onKeyMultiple(int keyCode, int repeatCount, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_UNKNOWN && event.getCharacters() != null) {
            return mImeBridge.sendKeyCharacters(event.getCharacters());
        }
        return super.onKeyMultiple(keyCode, repeatCount, event);
    }

    /**
     * Key presses in software keyboards will generally NOT trigger this listener, although some
     * may elect to do so in some situations. Do not rely on this to catch software key presses.
     * Gboard calls this when shouldEnforceCharBasedInput() is disabled (InputType.TYPE_NULL) instead
     * of calling commitText(), with deviceId=-1. However, Hacker's Keyboard, OpenBoard, LG Keyboard
     * call commitText().
     *
     * This function may also be called directly without android calling it, like by
     * `TerminalExtraKeys` which generates a KeyEvent manually which uses {@link KeyCharacterMap#VIRTUAL_KEYBOARD}
     * as the device (deviceId=-1), as does Gboard. That would normally use mappings defined in
     * `/system/usr/keychars/Virtual.kcm`. You can run `dumpsys input` to find the `KeyCharacterMapFile`
     * used by virtual keyboard or hardware keyboard. Note that virtual keyboard device is not the
     * same as software keyboard, like Gboard, etc. Its a fake device used for generating events and
     * for testing.
     *
     * We handle shift key in `commitText()` to convert codepoint to uppercase case there with a
     * call to {@link Character#toUpperCase(int)}, but here we instead rely on getUnicodeChar() for
     * conversion of keyCode, for both hardware keyboard shift key (via effectiveMetaState) and
     * `mClient.readShiftKey()`, based on value in kcm files.
     * This may result in different behaviour depending on keyboard and android kcm files set for the
     * InputDevice for the event passed to this function. This will likely be an issue for non-english
     * languages since `Virtual.kcm` in english only by default or at least in AOSP. For both hardware
     * shift key (via effectiveMetaState) and `mClient.readShiftKey()`, `getUnicodeChar()` is used
     * for shift specific behaviour which usually is to uppercase.
     *
     * For fn key on hardware keyboard, android checks kcm files for hardware keyboards, which is
     * `Generic.kcm` by default, unless a vendor specific one is defined. The event passed will have
     * {@link KeyEvent#META_FUNCTION_ON} set. If the kcm file only defines a single character or unicode
     * code point `\\uxxxx`, then only one event is passed with that value. However, if kcm defines
     * a `fallback` key for fn or others, like `key DPAD_UP { ... fn: fallback PAGE_UP }`, then
     * android will first pass an event with original key `DPAD_UP` and {@link KeyEvent#META_FUNCTION_ON}
     * set. But this function will not consume it and android will pass another event with `PAGE_UP`
     * and {@link KeyEvent#META_FUNCTION_ON} not set, which will be consumed.
     *
     * Now there are some other issues as well, firstly ctrl and alt flags are not passed to
     * `getUnicodeChar()`, so modified key values in kcm are not used. Secondly, if the kcm file
     * for other modifiers like shift or fn define a non-alphabet, like { fn: '\u0015' } to act as
     * DPAD_LEFT, the `getUnicodeChar()` will correctly return `21` as the code point but action will
     * not happen because the `handleKeyCode()` function that transforms DPAD_LEFT to `\033[D`
     * escape sequence for the terminal to perform the left action would not be called since its
     * called before `getUnicodeChar()` and terminal will instead get `21 0x15 Negative Acknowledgement`.
     * The solution to such issues is calling `getUnicodeChar()` before the call to `handleKeyCode()`
     * if user has defined a custom kcm file, like done in POC mentioned in #2237. Note that
     * Hacker's Keyboard calls `commitText()` so don't test fn/shift with it for this function.
     * https://github.com/termux/termux-app/pull/2237
     * https://github.com/agnostic-apollo/termux-app/blob/terminal-code-point-custom-mapping/terminal-view/src/main/java/com/termux/view/TerminalView.java
     *
     * Key Character Map (kcm) and Key Layout (kl) files info:
     * https://source.android.com/devices/input/key-character-map-files
     * https://source.android.com/devices/input/key-layout-files
     * https://source.android.com/devices/input/keyboard-devices
     * AOSP kcm and kl files:
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/base/data/keyboards
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/base/packages/InputDevices/res/raw
     *
     * KeyCodes:
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/base/core/java/android/view/KeyEvent.java
     * https://cs.android.com/android/platform/superproject/+/master:frameworks/native/include/android/keycodes.h
     *
     * `dumpsys input`:
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/native/services/inputflinger/reader/EventHub.cpp;l=1917
     *
     * Loading of keymap:
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/native/services/inputflinger/reader/EventHub.cpp;l=1644
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/native/libs/input/Keyboard.cpp;l=41
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/native/libs/input/InputDevice.cpp
     * OVERLAY keymaps for hardware keyboards may be combined as well:
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/native/libs/input/KeyCharacterMap.cpp;l=165
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/native/libs/input/KeyCharacterMap.cpp;l=831
     *
     * Parse kcm file:
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/native/libs/input/KeyCharacterMap.cpp;l=727
     * Parse key value:
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/native/libs/input/KeyCharacterMap.cpp;l=981
     *
     * `KeyEvent.getUnicodeChar()`
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/base/core/java/android/view/KeyEvent.java;l=2716
     * https://cs.android.com/android/platform/superproject/+/master:frameworks/base/core/java/android/view/KeyCharacterMap.java;l=368
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/base/core/jni/android_view_KeyCharacterMap.cpp;l=117
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/native/libs/input/KeyCharacterMap.cpp;l=231
     *
     * Keyboard layouts advertised by applications, like for hardware keyboards via #ACTION_QUERY_KEYBOARD_LAYOUTS
     * Config is stored in `/data/system/input-manager-state.xml`
     * https://github.com/ris58h/custom-keyboard-layout
     * Loading from apps:
     * https://cs.android.com/android/platform/superproject/+/master:frameworks/base/services/core/java/com/android/server/input/InputManagerService.java;l=1221
     * Set:
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/base/core/java/android/hardware/input/InputManager.java;l=89
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/base/core/java/android/hardware/input/InputManager.java;l=543
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:packages/apps/Settings/src/com/android/settings/inputmethod/KeyboardLayoutDialogFragment.java;l=167
     * https://cs.android.com/android/platform/superproject/+/master:frameworks/base/services/core/java/com/android/server/input/InputManagerService.java;l=1385
     * https://cs.android.com/android/platform/superproject/+/master:frameworks/base/services/core/java/com/android/server/input/PersistentDataStore.java
     * Get overlay keyboard layout
     * https://cs.android.com/android/platform/superproject/+/master:frameworks/base/services/core/java/com/android/server/input/InputManagerService.java;l=2158
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/base/services/core/jni/com_android_server_input_InputManagerService.cpp;l=616
     */
    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (TERMINAL_VIEW_KEY_LOGGING_ENABLED)
            mClient.logInfo(LOG_TAG, "onKeyDown(keyCode=" + keyCode + ", isSystem()=" + event.isSystem() + ", event=" + event + ")");
        if (mEmulator == null) return true;
        if (event.getAction() == KeyEvent.ACTION_MULTIPLE && keyCode == KeyEvent.KEYCODE_UNKNOWN)
            return onKeyMultiple(keyCode, event.getRepeatCount(), event);
        final long inputEpoch = mImeBridge.getSessionEpoch();
        final boolean isModifierKey = KeyEvent.isModifierKey(keyCode) || mClient.isVirtualModifierKey(keyCode, event);
        if (isSelectingText()) {
            // The client gets the key before any composing flush or selection clear, so Ctrl+C
            // copies the selection instead of committing pending IME text and sending SIGINT.
            if (mClient.onKeyDownWhileSelectingText(keyCode, event)) {
                invalidate();
                return true;
            }
            // Modifier keys do not produce input, so they must not clear the selection. Otherwise
            // the Ctrl of a hardware Ctrl+C (whose keydown arrives before the C keydown) would clear
            // the selection before the C key could copy it.
            if (SelectionKeyPolicy.shouldClearSelection(keyCode, isModifierKey, event.getUnicodeChar(0)))
                stopTextSelectionMode();
        }
        // Input from a hardware keyboard or the extra keys bar bypasses the IME, so commit an
        // in-progress composition first. Modifier keys must not, or pressing shift to compose a CJK
        // double consonant would commit the syllable in progress.
        if (!flushComposingForBypassInput(inputEpoch, !isModifierKey)) return true;

        if (mClient.onKeyDown(keyCode, event, mTermSession) || inputEpoch != mImeBridge.getSessionEpoch()) {
            invalidate();
            return true;
        } else if (event.isSystem() && (!mClient.shouldBackButtonBeMappedToEscape() || keyCode != KeyEvent.KEYCODE_BACK)) {
            return super.onKeyDown(keyCode, event);
        } else if (keyCode == KeyEvent.KEYCODE_LANGUAGE_SWITCH) {
            return super.onKeyDown(keyCode, event);
        } else if (isModifierKey) {
            // Bare modifier presses must not prematurely consume latched ExtraKeys modifiers.
            return false;
        }

        cancelFling();

        final int metaState = event.getMetaState();
        final boolean controlDown = event.isCtrlPressed() || mClient.readControlKey();
        final boolean leftAltDown = (metaState & KeyEvent.META_ALT_LEFT_ON) != 0 || mClient.readAltKey();
        final boolean shiftDown = event.isShiftPressed() || mClient.readShiftKey();
        final boolean rightAltDownFromEvent = (metaState & KeyEvent.META_ALT_RIGHT_ON) != 0;

        int keyMod = 0;
        if (controlDown) keyMod |= KeyHandler.KEYMOD_CTRL;
        if (event.isAltPressed() || leftAltDown) keyMod |= KeyHandler.KEYMOD_ALT;
        if (shiftDown) keyMod |= KeyHandler.KEYMOD_SHIFT;
        if (event.isNumLockOn()) keyMod |= KeyHandler.KEYMOD_NUM_LOCK;
        // https://github.com/termux/termux-app/issues/731
        if (!event.isFunctionPressed() && handleKeyCode(keyCode, keyMod, event)) {
            if (TERMINAL_VIEW_KEY_LOGGING_ENABLED) mClient.logInfo(LOG_TAG, "handleKeyCode() took key event");
            return true;
        }

        // Clear Ctrl since we handle that ourselves:
        int bitsToClear = KeyEvent.META_CTRL_MASK;
        if (rightAltDownFromEvent) {
            // Let right Alt/Alt Gr be used to compose characters.
        } else {
            // Use left alt to send to terminal (e.g. Left Alt+B to jump back a word), so remove:
            bitsToClear |= KeyEvent.META_ALT_ON | KeyEvent.META_ALT_LEFT_ON;
        }
        int effectiveMetaState = event.getMetaState() & ~bitsToClear;

        if (shiftDown) effectiveMetaState |= KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON;
        if (mClient.readFnKey()) effectiveMetaState |= KeyEvent.META_FUNCTION_ON;

        int result = event.getUnicodeChar(effectiveMetaState);
        if (TERMINAL_VIEW_KEY_LOGGING_ENABLED)
            mClient.logInfo(LOG_TAG, "KeyEvent#getUnicodeChar(" + effectiveMetaState + ") returned: " + result);
        if (result == 0) {
            return false;
        }

        int unshiftedCodePoint = event.getUnicodeChar(0) & KeyCharacterMap.COMBINING_ACCENT_MASK;

        final boolean hardwareCtrlFromEvent = event.isCtrlPressed();
        int oldCombiningAccent = mCombiningAccent;
        if ((result & KeyCharacterMap.COMBINING_ACCENT) != 0) {
            // If entered combining accent previously, write it out:
            if (mCombiningAccent != 0)
                inputCodePointInternal(event.getDeviceId(), mCombiningAccent, mCombiningAccent, controlDown, leftAltDown, shiftDown, false, hardwareCtrlFromEvent);
            mCombiningAccent = result & KeyCharacterMap.COMBINING_ACCENT_MASK;
        } else {
            if (mCombiningAccent != 0) {
                int combinedChar = KeyCharacterMap.getDeadChar(mCombiningAccent, result);
                if (combinedChar > 0) {
                    result = combinedChar;
                    unshiftedCodePoint = combinedChar;
                }
                mCombiningAccent = 0;
            }
            inputCodePointInternal(event.getDeviceId(), result, unshiftedCodePoint, controlDown, leftAltDown, shiftDown, false, hardwareCtrlFromEvent);
        }

        if (mCombiningAccent != oldCombiningAccent) invalidate();

        return true;
    }

    public void inputCodePoint(int eventSource, int codePoint, boolean controlDownFromEvent, boolean leftAltDownFromEvent) {
        inputCodePoint(eventSource, codePoint, codePoint, controlDownFromEvent, leftAltDownFromEvent, false);
    }

    public void inputCodePoint(int eventSource, int codePoint, int unshiftedCodePoint,
                               boolean controlDownFromEvent, boolean leftAltDownFromEvent, boolean shiftDownFromEvent) {
        inputCodePointInternal(eventSource, codePoint, unshiftedCodePoint,
            controlDownFromEvent, leftAltDownFromEvent, shiftDownFromEvent, !mImeBridge.isFinishingComposingText());
    }

    void inputCodePointInternal(int eventSource, int codePoint, int unshiftedCodePoint,
                                boolean controlDownFromEvent, boolean leftAltDownFromEvent,
                                boolean shiftDownFromEvent, boolean readClientModifiers) {
        inputCodePointInternal(eventSource, codePoint, unshiftedCodePoint,
            controlDownFromEvent, leftAltDownFromEvent, shiftDownFromEvent, readClientModifiers, false);
    }

    private void inputCodePointInternal(int eventSource, int codePoint, int unshiftedCodePoint,
                                        boolean controlDownFromEvent, boolean leftAltDownFromEvent,
                                        boolean shiftDownFromEvent, boolean readClientModifiers,
                                        boolean hardwareCtrlFromEvent) {
        if (TERMINAL_VIEW_KEY_LOGGING_ENABLED) {
            mClient.logInfo(LOG_TAG, "inputCodePoint(eventSource=" + eventSource + ", codePoint=" + codePoint + ", controlDownFromEvent=" + controlDownFromEvent + ", leftAltDownFromEvent="
                + leftAltDownFromEvent + ")");
        }

        if (mTermSession == null) return;
        cancelFling();
        // Character.isValidCodePoint() includes surrogate code units, which cannot be UTF-8 encoded.
        if (codePoint >= Character.MIN_SURROGATE && codePoint <= Character.MAX_SURROGATE)
            codePoint = TerminalEmulator.UNICODE_REPLACEMENT_CHAR;
        if (unshiftedCodePoint >= Character.MIN_SURROGATE && unshiftedCodePoint <= Character.MAX_SURROGATE)
            unshiftedCodePoint = TerminalEmulator.UNICODE_REPLACEMENT_CHAR;

        // Snapshot modifiers once before any selection shortcut or composition flush.
        final long inputEpoch = mImeBridge.getSessionEpoch();
        final boolean controlDown = controlDownFromEvent || (readClientModifiers && mClient.readControlKey());
        final boolean altDown = leftAltDownFromEvent || (readClientModifiers && mClient.readAltKey());
        final boolean shiftDown = shiftDownFromEvent || (readClientModifiers && mClient.readShiftKey());

        // Direct code-point input (e.g. ExtraKeys Ctrl+C) must check selection clipboard shortcuts
        // before flushing IME composition, which would clear selection and send SIGINT.
        if (readClientModifiers && isSelectingText() && Character.isValidCodePoint(codePoint)
            && mClient.onTextInputWhileSelectingText(new String(Character.toChars(codePoint)), controlDown, altDown, shiftDown)) {
            invalidate();
            return;
        }

        // Same as onKeyDown(), for input that does not go through a key event, like the extra keys bar.
        if (!flushComposingForBypassInput(inputEpoch, true)) return;
        if (isSelectingText()) {
            stopTextSelectionMode();
            if (inputEpoch != mImeBridge.getSessionEpoch()) return;
        }

        // Ensure cursor is shown when a key is pressed down like long hold on (arrow) keys
        if (mEmulator != null)
            mEmulator.setCursorBlinkState(true);

        if (mClient.onCodePoint(codePoint, controlDown, altDown, shiftDown, hardwareCtrlFromEvent, mTermSession)
            || inputEpoch != mImeBridge.getSessionEpoch()) return;

        if (!shiftDownFromEvent && shiftDown && codePoint >= 32) {
            codePoint = Character.toUpperCase(codePoint);
        }

        // Normalize bluetooth keyboard modifier characters before modern or legacy encoding.
        if (eventSource > KEY_EVENT_SOURCE_SOFT_KEYBOARD) {
            switch (codePoint) {
                case 0x02DC: // SMALL TILDE.
                    codePoint = 0x007E; // TILDE (~).
                    break;
                case 0x02CB: // MODIFIER LETTER GRAVE ACCENT.
                    codePoint = 0x0060; // GRAVE ACCENT (`).
                    break;
                case 0x02C6: // MODIFIER LETTER CIRCUMFLEX ACCENT.
                    codePoint = 0x005E; // CIRCUMFLEX ACCENT (^).
                    break;
            }
        }

        if (mEmulator != null) {
            String protocolEncoded = KeyboardProtocol.encodeCodePoint(
                codePoint, unshiftedCodePoint, controlDown, altDown, shiftDown,
                mEmulator.getKittyKeyboardFlags(), mEmulator.getModifyOtherKeysMode());
            if (protocolEncoded != null) {
                mEmulator.sendUserInput(protocolEncoded);
                return;
            }
        }

        if (controlDown) {
            if (codePoint >= 'a' && codePoint <= 'z') {
                codePoint = codePoint - 'a' + 1;
            } else if (codePoint >= 'A' && codePoint <= 'Z') {
                codePoint = codePoint - 'A' + 1;
            } else if (codePoint == ' ' || codePoint == '2') {
                codePoint = 0;
            } else if (codePoint == '[' || codePoint == '3') {
                codePoint = 27; // ^[ (Esc)
            } else if (codePoint == '\\' || codePoint == '4') {
                codePoint = 28;
            } else if (codePoint == ']' || codePoint == '5') {
                codePoint = 29;
            } else if (codePoint == '^' || codePoint == '6') {
                codePoint = 30; // control-^
            } else if (codePoint == '_' || codePoint == '7' || codePoint == '/') {
                // "Ctrl-/ sends 0x1f which is equivalent of Ctrl-_ since the days of VT102"
                // - http://apple.stackexchange.com/questions/24261/how-do-i-send-c-that-is-control-slash-to-the-terminal
                codePoint = 31;
            } else if (codePoint == '8') {
                codePoint = 127; // DEL
            }
        }

        if (codePoint > -1) {
            // If left alt, send escape before the code point to make e.g. Alt+B and Alt+F work in readline:
            mTermSession.writeCodePoint(altDown, codePoint);
        }
    }

    /** Input the specified keyCode if applicable and return if the input was consumed. */
    public boolean handleKeyCode(int keyCode, int keyMod) {
        return handleKeyCode(keyCode, keyMod, null);
    }

    private boolean handleKeyCode(int keyCode, int keyMod, @Nullable KeyEvent event) {
        if (mEmulator == null) return false;
        // Ensure cursor is shown when a key is pressed down like long hold on (arrow) keys
        mEmulator.setCursorBlinkState(true);

        if (handleKeyCodeAction(keyCode, keyMod, event))
            return true;

        TerminalEmulator term = mEmulator;
        String code = KeyHandler.getCode(keyCode, keyMod, term.isCursorKeysApplicationMode(), term.isKeypadApplicationMode(),
            term.getKittyKeyboardFlags(), term.getModifyOtherKeysMode());
        if (code == null) return false;
        term.sendUserInput(code);
        return true;
    }

    public boolean handleKeyCodeAction(int keyCode, int keyMod) {
        return handleKeyCodeAction(keyCode, keyMod, null);
    }

    private boolean handleKeyCodeAction(int keyCode, int keyMod, @Nullable KeyEvent event) {
        if (mEmulator == null || mEmulator.isAlternateBufferActive()) return false;
        int mods = keyMod & ~KeyHandler.KEYMOD_NUM_LOCK;
        boolean page = mods == KeyHandler.KEYMOD_SHIFT &&
            (keyCode == KeyEvent.KEYCODE_PAGE_UP || keyCode == KeyEvent.KEYCODE_PAGE_DOWN);
        boolean edge = (mods == KeyHandler.KEYMOD_SHIFT || mods == KeyHandler.KEYMOD_CTRL) &&
            (keyCode == KeyEvent.KEYCODE_MOVE_HOME || keyCode == KeyEvent.KEYCODE_MOVE_END);
        if (!page && !edge) return false;
        if (event != null && mClient.shouldBypassLocalScrollShortcut(keyCode, event, keyMod)) return false;
        if (edge) return scrollToHistoryEdge(keyCode == KeyEvent.KEYCODE_MOVE_HOME);
        cancelFling();
        scrollHistoryBy(keyCode == KeyEvent.KEYCODE_PAGE_UP ? -mEmulator.mRows : mEmulator.mRows);
        return true;
    }

    /**
     * Scroll the viewport to the oldest line ({@code top == true}) or bottom ({@code top == false})
     * of the main buffer transcript. Returns {@code false} when the alternate screen is active so
     * TUI applications keep receiving the key combination unchanged.
     */
    public boolean scrollToHistoryEdge(boolean top) {
        if (mEmulator == null || mEmulator.isAlternateBufferActive()) return false;
        cancelFling();
        int target = top ? -mEmulator.getScreen().getActiveTranscriptRows() : 0;
        int previous = mTopRow;
        setTopRow(target);
        if (mTopRow != previous && !awakenScrollBars()) invalidate();
        return true;
    }

    /**
     * Scroll the viewport to the previous or next {@code OSC 133;A} semantic shell prompt in the
     * main buffer transcript. Returns {@code false} when the alternate screen is active or when no
     * target prompt exists so TUI applications keep receiving the key combination unchanged.
     */
    public boolean jumpToPrompt(boolean previous) {
        if (mEmulator == null || mEmulator.isAlternateBufferActive()) return false;
        int rowsInHistory = mEmulator.getScreen().getActiveTranscriptRows();
        if (rowsInHistory <= 0) return false;
        cancelFling();

        if (previous) {
            Integer promptRow = mEmulator.getScreen().findPromptRow(mTopRow, true);
            if (promptRow == null) return false;
            int clamped = Math.max(-rowsInHistory, Math.min(0, promptRow));
            if (clamped == mTopRow) return false;
            setTopRow(clamped);
            if (!awakenScrollBars()) invalidate();
            return true;
        } else {
            if (mTopRow >= 0) return false;
            Integer promptRow = mEmulator.getScreen().findPromptRow(mTopRow, false);
            int target = (promptRow == null || promptRow > 0) ? 0 : Math.max(-rowsInHistory, promptRow);
            setTopRow(target);
            if (!awakenScrollBars()) invalidate();
            return true;
        }
    }

    /**
     * Called when a key is released in the view.
     *
     * @param keyCode The keycode of the key which was released.
     * @param event   A {@link KeyEvent} describing the event.
     * @return Whether the event was handled.
     */
    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (TERMINAL_VIEW_KEY_LOGGING_ENABLED)
            mClient.logInfo(LOG_TAG, "onKeyUp(keyCode=" + keyCode + ", event=" + event + ")");

        // Do not return for KEYCODE_BACK and send it to the client since user may be trying
        // to exit the activity.
        if (mEmulator == null && keyCode != KeyEvent.KEYCODE_BACK) return true;

        if (mClient.onKeyUp(keyCode, event)) {
            invalidate();
            return true;
        } else if (event.isSystem()) {
            // Let system key events through.
            return super.onKeyUp(keyCode, event);
        }

        return true;
    }

    /** Report window focus changes to the terminal for DECSET 1004 focus events. */
    @Override
    public void onWindowFocusChanged(boolean hasWindowFocus) {
        super.onWindowFocusChanged(hasWindowFocus);
        if (!hasWindowFocus) {
            mTouchController.onWindowFocusLost();
        }
        if (mEmulator != null) {
            mEmulator.reportFocusChange(hasWindowFocus);
        }
    }

    /**
     * This is called during layout when the size of this view has changed. If you were just added to the view
     * hierarchy, you're called with the old values of 0.
     */
    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        updateSize();
    }

    /** Check if the terminal size in rows and columns should be updated. */
    public void updateSize() {
        cancelFling();
        int viewWidth = getWidth();
        int viewHeight = getHeight();
        if (viewWidth == 0 || viewHeight == 0 || mTermSession == null || mRenderer == null) {
            if (mEmulator != null) setTopRow(mEmulator.getTopRow(), false);
            return;
        }

        // Set to 80 and 24 if you want to enable vttest.
        int newColumns = Math.max(4, (int) (viewWidth / mRenderer.mFontWidth));
        int cellWidthPixels = Math.max(1, Math.round(mRenderer.getFontWidth()));
        int cellHeightPixels = Math.max(1, mRenderer.getFontLineSpacing());
        int newRows = Math.max(4, (viewHeight - mRenderer.mFontLineSpacingAndAscent) / cellHeightPixels);

        TerminalEmulator target = mTermSession.getEmulator();
        boolean resize = target == null || newColumns != target.mColumns || newRows != target.mRows
            || cellWidthPixels != target.getCellWidthPixels() || cellHeightPixels != target.getCellHeightPixels();
        if (resize) {
            // Reflow synchronously clips any selection in onScreenResized() before the next draw.
            if (hasSelection()) observeViewport(target);
            mTermSession.updateSize(newColumns, newRows, cellWidthPixels, cellHeightPixels);
            target = mTermSession.getEmulator();
        }
        if (resize || target != mEmulator) {
            mEmulator = target;
            observeViewport(target);
            mClient.onEmulatorSet();
            if (target != null) target.reportFocusChange(hasWindowFocus());
        }
        // Resize/reflow already remapped the reading position along with the cursor.
        onScreenUpdated();
    }

    @Override
    public void draw(Canvas canvas) {
        super.draw(canvas);
        mTouchController.drawEdgeEffects(canvas);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (mEmulator == null) {
            canvas.drawColor(0XFF000000);
        } else {
            updateScrollbarColor();
            // render the terminal view and highlight any selected text
            int[] sel = mDefaultSelectors;
            if (mTextSelectionCursorController != null) {
                mTextSelectionCursorController.getSelectors(sel);
            }

            mRenderer.render(mEmulator, canvas, mTopRow, sel[0], sel[1], sel[2], sel[3]);

            // render the text selection handles
            renderTextSelection();
        }
    }

    public TerminalSession getCurrentSession() {
        return mTermSession;
    }

    /** Changes on session replacement or detach, even if the same session is later reattached. */
    public long getInputSessionEpoch() {
        return mImeBridge.getSessionEpoch();
    }

    CharSequence getText() {
        if (mEmulator == null) return "";
        return mEmulator.getScreen().getSelectedText(0, mTopRow, mEmulator.mColumns - 1, mTopRow + mEmulator.mRows - 1);
    }

    public int getCursorX(float x) {
        return pixelToCol(x);
    }

    public int getCursorY(float y) {
        return pixelToRow(y);
    }

    public int getPointX(int cx) {
        if (cx > mEmulator.mColumns) {
            cx = mEmulator.mColumns;
        }
        return Math.round(cx * mRenderer.mFontWidth);
    }

    public int getPointY(int cy) {
        return (cy - mTopRow) * mRenderer.mFontLineSpacing + mRenderer.mFontLineSpacingAndAscent;
    }

    public int getTopRow() {
        return mTopRow;
    }

    public void setTopRow(int topRow) {
        setTopRow(topRow, true);
    }

    public void setTopRow(int topRow, boolean updateEmulator) {
        if (mEmulator != null) {
            observeViewport(mEmulator);
            topRow = mEmulator.isAlternateBufferActive() ? 0 : mEmulator.getScreen().clampTopRow(topRow);
            if (updateEmulator) mEmulator.setTopRow(topRow);
        }
        if (mTopRow == topRow) return;
        mTopRow = topRow;
        mImeBridge.onScreenOrScrollUpdated();
        if (mAccessibilityEnabled) setContentDescription(getText());
        invalidate();
    }



    /**
     * Define functions required for AutoFill API
     */
    @RequiresApi(api = Build.VERSION_CODES.O)
    @Override
    public void autofill(AutofillValue value) {
        if (!mAutofillRequestActive) return;
        // Consume the request before writing, including on reentrant or invalid callbacks.
        boolean current = mAutofillRequestEpoch == mImeBridge.getSessionEpoch();
        resetAutoFill();
        if (current && mEmulator != null && value != null && value.isText()) {
            mEmulator.sendUserInput(value.getTextValue().toString());
        }
    }

    @RequiresApi(api = Build.VERSION_CODES.O)
    @Override
    public int getAutofillType() {
        return mAutoFillType;
    }

    @RequiresApi(api = Build.VERSION_CODES.O)
    @Override
    public String[] getAutofillHints() {
        return mAutoFillHints;
    }

    @RequiresApi(api = Build.VERSION_CODES.O)
    @Override
    public AutofillValue getAutofillValue() {
        return AutofillValue.forText("");
    }

    @RequiresApi(api = Build.VERSION_CODES.O)
    @Override
    public int getImportantForAutofill() {
        return mAutoFillImportance;
    }

    @RequiresApi(api = Build.VERSION_CODES.O)
    private synchronized void resetAutoFill() {
        mAutofillRequestActive = false;
        // Restore none type so that AutoFill UI isn't shown anymore.
        mAutoFillType = AUTOFILL_TYPE_NONE;
        mAutoFillImportance = IMPORTANT_FOR_AUTOFILL_NO;
        mAutoFillHints = new String[0];
    }

    public AutofillManager getAutoFillManagerService() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null;

        try {
            Context context = getContext();
            if (context == null) return null;
            return context.getSystemService(AutofillManager.class);
        } catch (Exception e) {
            mClient.logStackTraceWithMessage(LOG_TAG, "Failed to get AutofillManager service", e);
            return null;
        }
    }

    public boolean isAutoFillEnabled() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false;

        try {
            AutofillManager autofillManager = getAutoFillManagerService();
            return autofillManager != null && autofillManager.isEnabled();
        } catch (Exception e) {
            mClient.logStackTraceWithMessage(LOG_TAG, "Failed to check if Autofill is enabled", e);
            return false;
        }
    }

    public synchronized void requestAutoFillUsername() {
        requestAutoFill(
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O ? new String[]{View.AUTOFILL_HINT_USERNAME} :
                null);
    }

    public synchronized void requestAutoFillPassword() {
        requestAutoFill(
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O ? new String[]{View.AUTOFILL_HINT_PASSWORD} :
            null);
    }

    public synchronized void requestAutoFill(String[] autoFillHints) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        if (autoFillHints == null || autoFillHints.length < 1) return;

        try {
            AutofillManager autofillManager = getAutoFillManagerService();
            if (autofillManager != null && autofillManager.isEnabled()) {
                // Update type that will be returned by `getAutofillType()` so that AutoFill UI is shown.
                mAutoFillType = AUTOFILL_TYPE_TEXT;
                // Update importance that will be returned by `getImportantForAutofill()` so that
                // AutoFill considers the view as important.
                mAutoFillImportance = IMPORTANT_FOR_AUTOFILL_YES;
                // Update hints that will be returned by `getAutofillHints()` for which to show AutoFill UI.
                mAutoFillHints = autoFillHints;
                mAutofillRequestEpoch = mImeBridge.getSessionEpoch();
                mAutofillRequestActive = true;
                autofillManager.requestAutofill(this);
            }
        } catch (Exception e) {
            resetAutoFill();
            mClient.logStackTraceWithMessage(LOG_TAG, "Failed to request Autofill", e);
        }
    }

    public synchronized void cancelRequestAutoFill() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        if (!mAutofillRequestActive) return;
        mAutofillRequestActive = false;
        try {
            AutofillManager autofillManager = getAutoFillManagerService();
            if (autofillManager != null && autofillManager.isEnabled()) {
                autofillManager.cancel();
            }
        } catch (Exception e) {
            mClient.logStackTraceWithMessage(LOG_TAG, "Failed to cancel Autofill request", e);
        } finally {
            resetAutoFill();
        }
    }





    /**
     * Set terminal cursor blinker rate. It must be between {@link #TERMINAL_CURSOR_BLINK_RATE_MIN}
     * and {@link #TERMINAL_CURSOR_BLINK_RATE_MAX}, otherwise it will be disabled.
     *
     * The {@link #setTerminalCursorBlinkerState(boolean, boolean)} must be called after this
     * for changes to take effect if not disabling.
     *
     * @param blinkRate The value to set.
     * @return Returns {@code true} if setting blinker rate was successfully set, otherwise [@code false}.
     */
    public synchronized boolean setTerminalCursorBlinkerRate(int blinkRate) {
        boolean result;

        // If cursor blinking rate is not valid
        if (blinkRate != 0 && (blinkRate < TERMINAL_CURSOR_BLINK_RATE_MIN || blinkRate > TERMINAL_CURSOR_BLINK_RATE_MAX)) {
            mClient.logError(LOG_TAG, "The cursor blink rate must be in between " + TERMINAL_CURSOR_BLINK_RATE_MIN + "-" + TERMINAL_CURSOR_BLINK_RATE_MAX + ": " + blinkRate);
            mTerminalCursorBlinkerRate = 0;
            result = false;
        } else {
            mClient.logVerbose(LOG_TAG, "Setting cursor blinker rate to " + blinkRate);
            mTerminalCursorBlinkerRate = blinkRate;
            result = true;
        }

        if (mTerminalCursorBlinkerRate == 0) {
            mClient.logVerbose(LOG_TAG, "Cursor blinker disabled");
            stopTerminalCursorBlinker();
        }

        return result;
    }

    /**
     * Sets whether cursor blinker should be started or stopped. Cursor blinker will only be
     * started if {@link #mTerminalCursorBlinkerRate} does not equal 0 and is between
     * {@link #TERMINAL_CURSOR_BLINK_RATE_MIN} and {@link #TERMINAL_CURSOR_BLINK_RATE_MAX}.
     *
     * This should be called when the view holding this activity is resumed or stopped so that
     * cursor blinker does not run when activity is not visible. If you call this on onResume()
     * to start cursor blinking, then ensure that {@link #mEmulator} is set, otherwise wait for the
     * {@link TerminalViewClient#onEmulatorSet()} event after calling {@link #attachSession(TerminalSession)}
     * for the first session added in the activity since blinking will not start if {@link #mEmulator}
     * is not set, like if activity is started again after exiting it with double back press. Do not
     * call this directly after {@link #attachSession(TerminalSession)} since {@link #updateSize()}
     * may return without setting {@link #mEmulator} since width/height may be 0. Its called again in
     * {@link #onSizeChanged(int, int, int, int)}. Calling on onResume() if emulator is already set
     * is necessary, since onEmulatorSet() may not be called after activity is started after device
     * display timeout with double tap and not power button.
     *
     * It should also be called on the
     * {@link com.termux.terminal.TerminalSessionClient#onTerminalCursorStateChange(TerminalEmulator, boolean)}
     * callback when cursor is enabled or disabled so that blinker is disabled if cursor is not
     * to be shown. It should also be checked if activity is visible if blinker is to be started
     * before calling this.
     *
     * How cursor blinker starting works is by registering a {@link Runnable} with the looper of
     * the main thread of the app which when run, toggles the cursor blinking state and re-registers
     * itself to be called with the delay set by {@link #mTerminalCursorBlinkerRate}. When cursor
     * blinking needs to be disabled, we just cancel any callbacks registered. We don't run our own
     * "thread" and let the thread for the main looper do the work for us, whose usage is also
     * required to update the UI, since it also handles other calls to update the UI as well based
     * on a queue.
     *
     * Note that when moving cursor in text editors like nano, the cursor state is quickly
     * toggled `-> off -> on`, which would call this very quickly sequentially. So that if cursor
     * is moved 2 or more times quickly, like long hold on arrow keys, it would trigger
     * `-> off -> on -> off -> on -> ...`, and the "on" callback at index 2 is automatically
     * cancelled by next "off" callback at index 3 before getting a chance to be run. For this case
     * we log only if {@link #TERMINAL_VIEW_KEY_LOGGING_ENABLED} is enabled, otherwise would clutter
     * the log. We don't start the blinking with a delay to immediately show cursor in case it was
     * previously not visible.
     *
     * @param start If cursor blinker should be started or stopped.
     * @param startOnlyIfCursorEnabled If set to {@code true}, then it will also be checked if the
     *                                 cursor is even enabled by {@link TerminalEmulator} before
     *                                 starting the cursor blinker.
     */
    public synchronized void setTerminalCursorBlinkerState(boolean start, boolean startOnlyIfCursorEnabled) {
        // Stop any existing cursor blinker callbacks
        stopTerminalCursorBlinker();

        if (mEmulator == null) return;

        mEmulator.setCursorBlinkingEnabled(false);

        if (start) {
            // If cursor blinker is not enabled or is not valid
            if (mTerminalCursorBlinkerRate < TERMINAL_CURSOR_BLINK_RATE_MIN || mTerminalCursorBlinkerRate > TERMINAL_CURSOR_BLINK_RATE_MAX)
                return;
            // If cursor blinder is to be started only if cursor is enabled
            else if (startOnlyIfCursorEnabled && ! mEmulator.isCursorEnabled()) {
                if (TERMINAL_VIEW_KEY_LOGGING_ENABLED)
                    mClient.logVerbose(LOG_TAG, "Ignoring call to start cursor blinker since cursor is not enabled");
                return;
            }

            // Start cursor blinker runnable
            if (TERMINAL_VIEW_KEY_LOGGING_ENABLED)
                mClient.logVerbose(LOG_TAG, "Starting cursor blinker with the blink rate " + mTerminalCursorBlinkerRate);
            if (mTerminalCursorBlinkerHandler == null)
                mTerminalCursorBlinkerHandler = new Handler(Looper.getMainLooper());
            mTerminalCursorBlinkerRunnable = new TerminalCursorBlinkerRunnable();
            mEmulator.setCursorBlinkingEnabled(true);
            mTerminalCursorBlinkerRunnable.run();
        }
    }

    /**
     * Cancel the terminal cursor blinker callbacks for this view without altering {@link #mEmulator}.
     */
    public synchronized void stopTerminalCursorBlinker() {
        if (mTerminalCursorBlinkerHandler != null && mTerminalCursorBlinkerRunnable != null) {
            if (TERMINAL_VIEW_KEY_LOGGING_ENABLED)
                mClient.logVerbose(LOG_TAG, "Stopping cursor blinker");
            mTerminalCursorBlinkerHandler.removeCallbacks(mTerminalCursorBlinkerRunnable);
            mTerminalCursorBlinkerRunnable = null;
        }
    }

    private class TerminalCursorBlinkerRunnable implements Runnable {

        // Initialize with false so that initial blink state is visible after toggling
        private boolean mCursorVisible;

        @Override
        public void run() {
            if (this != mTerminalCursorBlinkerRunnable || mEmulator == null) return;
            mCursorVisible = !mCursorVisible;
            mEmulator.setCursorBlinkState(mCursorVisible);
            invalidate();
            mTerminalCursorBlinkerHandler.postDelayed(this, mTerminalCursorBlinkerRate);
        }
    }



    /**
     * Define functions required for text selection and its handles.
     */
    @Nullable
    TextSelectionCursorController peekTextSelectionCursorController() {
        return mTextSelectionCursorController;
    }

    TextSelectionCursorController getTextSelectionCursorController() {
        if (mTextSelectionCursorController == null) {
            mTextSelectionCursorController = new TextSelectionCursorController(this);

            final ViewTreeObserver observer = getViewTreeObserver();
            if (observer != null) {
                observer.addOnTouchModeChangeListener(mTextSelectionCursorController);
            }
        }

        return mTextSelectionCursorController;
    }

    private void showTextSelectionCursors(MotionEvent event) {
        getTextSelectionCursorController().show(event);
    }

    private boolean hideTextSelectionCursors() {
        return getTextSelectionCursorController().hide();
    }

    private void renderTextSelection() {
        if (mTextSelectionCursorController != null)
            mTextSelectionCursorController.render();
    }

    public boolean isSelectingText() {
        if (mTextSelectionCursorController != null) {
            return mTextSelectionCursorController.isActive();
        } else {
            return false;
        }
    }

    /** Get the currently selected text if selecting. */
    public String getSelectedText() {
        if (isSelectingText() && mTextSelectionCursorController != null)
            return mTextSelectionCursorController.getSelectedText();
        else
            return null;
    }

    /**
     * Copy the selected text to the clipboard and stop selecting, like the Copy action of the
     * selection menu does.
     *
     * @return {@code true} if text was selected, otherwise {@code false}.
     */
    public boolean copySelectionToClipboard() {
        if (!isSelectingText()) return false;
        String selectedText = getSelectedText();
        if (!TextUtils.isEmpty(selectedText)) {
            mTermSession.onCopyTextToClipboard(selectedText);
        }
        stopTextSelectionMode();
        return true;
    }

    /** Get the selected text stored before "MORE" button was pressed on the context menu. */
    @Nullable
    public String getStoredSelectedText() {
        return mTextSelectionCursorController != null ? mTextSelectionCursorController.getStoredSelectedText() : null;
    }

    /** Unset the selected text stored before "MORE" button was pressed on the context menu. */
    public void unsetStoredSelectedText() {
        if (mTextSelectionCursorController != null) mTextSelectionCursorController.unsetStoredSelectedText();
    }

    private ActionMode getTextSelectionActionMode() {
        if (mTextSelectionCursorController != null) {
            return mTextSelectionCursorController.getActionMode();
        } else {
            return null;
        }
    }

    public void startTextSelectionMode(MotionEvent event) {
        if (!requestFocus()) {
            return;
        }

        showTextSelectionCursors(event);
        mClient.copyModeChanged(isSelectingText());

        invalidate();
    }

    public void stopTextSelectionMode() {
        if (hideTextSelectionCursors()) {
            mClient.copyModeChanged(isSelectingText());
            invalidate();
        }
    }

    /** Called for both handle selections and the initial, handle-less part of a drag. */
    public void onTextSelectionStarted() {
        cancelFling();
        observeViewport(mEmulator);
    }

    private boolean hasSelection() {
        return mTextSelectionCursorController != null && mTextSelectionCursorController.hasSelection();
    }

    private void discardSelection() {
        mTouchController.cancelActiveSelectionDrags();
        if (!hasSelection()) return;
        if (mTextSelectionCursorController.hide()) {
            mClient.copyModeChanged(false);
            invalidate();
        } else {
            mTextSelectionCursorController.cancelDragSelection();
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (mEmulator != null) onScreenUpdated();

        if (mTextSelectionCursorController != null) {
            getViewTreeObserver().addOnTouchModeChangeListener(mTextSelectionCursorController);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();

        stopTerminalCursorBlinker();
        mTouchController.stopScrollingAndFling();
        observeViewport(null);
        mImeBridge.onDetached();
        cancelRequestAutoFill();
        mTouchController.onDetached();

        if (mTextSelectionCursorController != null) {
            // Might solve the following exception
            // android.view.WindowLeaked: Activity com.termux.app.TermuxActivity has leaked window android.widget.PopupWindow
            discardSelection();

            getViewTreeObserver().removeOnTouchModeChangeListener(mTextSelectionCursorController);
            mTextSelectionCursorController.onDetached();
        }
    }



    /**
     * Define functions required for long hold toolbar.
     */
    private final Runnable mShowFloatingToolbar = new Runnable() {
        @RequiresApi(api = Build.VERSION_CODES.M)
        @Override
        public void run() {
            if (getTextSelectionActionMode() != null) {
                getTextSelectionActionMode().hide(0);  // hide off.
            }
        }
    };

    @RequiresApi(api = Build.VERSION_CODES.M)
    private void showFloatingToolbar() {
        if (getTextSelectionActionMode() != null) {
            int delay = ViewConfiguration.getDoubleTapTimeout();
            postDelayed(mShowFloatingToolbar, delay);
        }
    }

    @RequiresApi(api = Build.VERSION_CODES.M)
    void hideFloatingToolbar() {
        if (getTextSelectionActionMode() != null) {
            removeCallbacks(mShowFloatingToolbar);
            getTextSelectionActionMode().hide(-1);
        }
    }

    public void updateFloatingToolbarVisibility(MotionEvent event) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && getTextSelectionActionMode() != null) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_MOVE:
                    hideFloatingToolbar();
                    break;
                case MotionEvent.ACTION_UP:  // fall through
                case MotionEvent.ACTION_CANCEL:
                    showFloatingToolbar();
            }
        }
    }

    /**
     * Restart the input connection so that the attributes returned by
     * {@link #onCreateInputConnection(EditorInfo)}, like the {@code inputType} defined by
     * {@link TerminalViewClient#getKeyboardMode()}, are reported to the IME again. Must be called
     * when the keyboard mode is changed.
     */
    public void restartInput() {
        InputMethodManager imm = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.restartInput(this);
    }

}
