package com.termux.app.terminal;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.media.AudioManager;
import android.os.Environment;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.Toast;

import com.termux.R;
import com.termux.app.TermuxActivity;
import com.termux.shared.file.FileUtils;
import com.termux.shared.interact.MessageDialogUtils;
import com.termux.shared.interact.ShareUtils;
import com.termux.shared.shell.ShellUtils;
import com.termux.shared.termux.TermuxBootstrap;
import com.termux.shared.termux.terminal.TermuxTerminalViewClientBase;
import com.termux.shared.termux.extrakeys.SpecialButton;
import com.termux.shared.android.AndroidUtils;
import com.termux.shared.termux.TermuxConstants;
import com.termux.shared.activities.ReportActivity;
import com.termux.shared.models.ReportInfo;
import com.termux.app.models.UserAction;
import com.termux.app.terminal.io.KeyboardShortcut;
import com.termux.shared.termux.settings.properties.TermuxPropertyConstants;
import com.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences;
import com.termux.shared.termux.settings.preferences.TermuxPreferenceConstants;
import com.termux.shared.data.DataUtils;
import com.termux.shared.logger.Logger;
import com.termux.shared.markdown.MarkdownUtils;
import com.termux.shared.termux.TermuxUtils;
import com.termux.shared.termux.data.TermuxUrlUtils;
import com.termux.shared.view.KeyboardUtils;
import com.termux.shared.view.ViewUtils;
import com.termux.terminal.KeyHandler;
import com.termux.terminal.TerminalBuffer;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalSession;
import com.termux.view.ClipboardShortcut;
import com.termux.view.TerminalView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import androidx.drawerlayout.widget.DrawerLayout;

public class TermuxTerminalViewClient extends TermuxTerminalViewClientBase {

    final TermuxActivity mActivity;

    final TermuxTerminalSessionActivityClient mTermuxTerminalSessionActivityClient;

    /** Keeping track of the special keys acting as Ctrl and Fn for the soft keyboard and other hardware keys. */
    boolean mVirtualControlKeyDown, mVirtualFnKeyDown;

    private Runnable mShowSoftKeyboardRunnable;

    private boolean mShowSoftKeyboardIgnoreOnce;
    private boolean mShowSoftKeyboardWithDelayOnce;

    private boolean mTerminalCursorBlinkerStateAlreadySet;

    private static final int KEYBOARD_MODE_UNSET = -1;
    private int mLastKeyboardMode = KEYBOARD_MODE_UNSET;

    private List<KeyboardShortcut> mSessionShortcuts;

    private static final String LOG_TAG = "TermuxTerminalViewClient";

    public TermuxTerminalViewClient(TermuxActivity activity, TermuxTerminalSessionActivityClient termuxTerminalSessionActivityClient) {
        this.mActivity = activity;
        this.mTermuxTerminalSessionActivityClient = termuxTerminalSessionActivityClient;
    }

    public TermuxActivity getActivity() {
        return mActivity;
    }

    /**
     * Should be called when mActivity.onCreate() is called
     */
    public void onCreate() {
        onReloadProperties();

        mActivity.getTerminalView().setTextSize(mActivity.getPreferences().getFontSize());
        mActivity.getTerminalView().setKeepScreenOn(mActivity.getPreferences().shouldKeepScreenOn());
    }

    /**
     * Should be called when mActivity.onStart() is called
     */
    public void onStart() {
        // Set {@link TerminalView#TERMINAL_VIEW_KEY_LOGGING_ENABLED} value
        // Also required if user changed the preference from {@link TermuxSettings} activity and returns
        boolean isTerminalViewKeyLoggingEnabled = mActivity.getPreferences().isTerminalViewKeyLoggingEnabled();
        mActivity.getTerminalView().setIsTerminalViewKeyLoggingEnabled(isTerminalViewKeyLoggingEnabled);

        // Piggyback on the terminal view key logging toggle for now, should add a separate toggle in future
        mActivity.getTermuxActivityRootView().setIsRootViewLoggingEnabled(isTerminalViewKeyLoggingEnabled);
        ViewUtils.setIsViewUtilsLoggingEnabled(isTerminalViewKeyLoggingEnabled);
    }

    /**
     * Should be called when mActivity.onResume() is called
     */
    public void onResume() {
        // Show the soft keyboard if required
        setSoftKeyboardState(true, mActivity.isActivityRecreated());

        mTerminalCursorBlinkerStateAlreadySet = false;

        if (mActivity.getTerminalView().mEmulator != null) {
            // Start terminal cursor blinking if enabled
            // If emulator is already set, then start blinker now, otherwise wait for onEmulatorSet()
            // event to start it. This is needed since onEmulatorSet() may not be called after
            // TermuxActivity is started after device display timeout with double tap and not power button.
            setTerminalCursorBlinkerState(true);
            mTerminalCursorBlinkerStateAlreadySet = true;
        }

        // Restart the input connection only when the effective keyboard mode changed (e.g. in
        // settings), so resuming from another app does not reset an in-progress IME composition.
        restartInputIfKeyboardModeChanged();
    }

    /**
     * Should be called when mActivity.onStop() is called
     */
    public void onStop() {
        // Stop terminal cursor blinking if enabled. If a newer TermuxActivity has already claimed
        // the service session client before our deferred onStop() runs, only cancel this view's
        // local handler callbacks so we do not disable cursor blinking on the shared emulator.
        if (mActivity.getTermuxService() != null &&
            mActivity.getTermuxService().getTermuxTerminalSessionClient() != mTermuxTerminalSessionActivityClient) {
            mActivity.getTerminalView().stopTerminalCursorBlinker();
        } else {
            setTerminalCursorBlinkerState(false);
        }
    }

    /**
     * Should be called when mActivity.reloadProperties() is called
     */
    public void onReloadProperties() {
        setSessionShortcuts();
        restartInputIfKeyboardModeChanged();
    }

    private void restartInputIfKeyboardModeChanged() {
        if (shouldRestartInputForKeyboardMode(getKeyboardMode())) {
            TerminalView terminalView = mActivity.getTerminalView();
            if (terminalView != null) terminalView.restartInput();
        }
    }

    boolean shouldRestartInputForKeyboardMode(int currentKeyboardMode) {
        boolean changed = mLastKeyboardMode != KEYBOARD_MODE_UNSET && mLastKeyboardMode != currentKeyboardMode;
        mLastKeyboardMode = currentKeyboardMode;
        return changed;
    }

    /**
     * Should be called when mActivity.reloadActivityStyling() is called
     */
    public void onReloadActivityStyling() {
        // Show the soft keyboard if required
        setSoftKeyboardState(false, true);

        // Start terminal cursor blinking if enabled
        setTerminalCursorBlinkerState(true);
    }

    /**
     * Should be called when {@link com.termux.view.TerminalView#mEmulator} is set
     */
    @Override
    public void onEmulatorSet() {
        if (mTermuxTerminalSessionActivityClient != null) {
            mTermuxTerminalSessionActivityClient.updateBackgroundColor();
        }
        if (!mTerminalCursorBlinkerStateAlreadySet) {
            // Start terminal cursor blinking if enabled
            // We need to wait for the first session to be attached that's set in
            // TermuxActivity.onServiceConnected() and then the multiple calls to TerminalView.updateSize()
            // where the final one eventually sets the mEmulator when width/height is not 0. Otherwise
            // blinker will not start again if TermuxActivity is started again after exiting it with
            // double back press. Check TerminalView.setTerminalCursorBlinkerState().
            setTerminalCursorBlinkerState(true);
            mTerminalCursorBlinkerStateAlreadySet = true;
        }
    }



    @Override
    public float onScale(float scale) {
        if (scale < 0.85f || scale > 1.15f) {
            boolean increase = scale > 1.f;
            changeFontSize(increase);
            return 1.0f;
        }
        return scale;
    }



    @Override
    public boolean shouldInterceptModifiedTap(MotionEvent e) {
        return isControlModifierActive(e) && extractUrlAt(e) != null;
    }

    @Override
    public boolean onModifiedSingleTap(MotionEvent e) {
        if (!isControlModifierActive(e)) return false;
        String url = extractUrlAt(e);
        if (url == null) return false;

        // Consume any latched ExtraKeys CTRL/SHIFT now that a URL tap actually matched.
        readControlKey();
        boolean copyOnly = (e.getMetaState() & KeyEvent.META_SHIFT_ON) != 0 || readShiftKey();
        if (copyOnly) {
            ShareUtils.copyUrlToClipboard(mActivity, url);
        } else {
            ShareUtils.openUrl(mActivity, url);
        }
        return true;
    }

    @Override
    public boolean isClickableUrlAt(MotionEvent e) {
        boolean singleClickOpen = mActivity.getProperties() != null
            && mActivity.getProperties().shouldOpenTerminalTranscriptURLOnClick();
        return (isControlModifierActive(e) || singleClickOpen) && extractUrlAt(e) != null;
    }

    @Override
    public void onSingleTapUp(MotionEvent e) {
        TerminalSession session = mActivity.getCurrentSession();
        if (session == null) return;
        TerminalEmulator term = session.getEmulator();
        if (term == null) return;

        if (mActivity.getProperties().shouldOpenTerminalTranscriptURLOnClick()) {
            String url = extractUrlAt(e);
            if (url != null) {
                ShareUtils.openUrl(mActivity, url);
                return;
            }
        }

        if (!term.isMouseTrackingActive() && !e.isFromSource(InputDevice.SOURCE_MOUSE)) {
            if (shouldShowSoftKeyboardOnSingleTap(
                KeyboardUtils.areDisableSoftKeyboardFlagsSet(mActivity),
                getKeyboardMode() == KEYBOARD_MODE_IME,
                isSoftKeyboardDisabledByConfig()))
                KeyboardUtils.showSoftKeyboard(mActivity, mActivity.getTerminalView());
            else
                Logger.logVerbose(LOG_TAG, "Not showing soft keyboard onSingleTapUp since its disabled");
        }
    }

    @Override
    public boolean isShiftModifierActive(MotionEvent e) {
        return (e.getMetaState() & KeyEvent.META_SHIFT_ON) != 0 ||
            peekExtraKeysSpecialButton(SpecialButton.SHIFT);
    }

    private boolean isControlModifierActive(MotionEvent e) {
        return (e.getMetaState() & KeyEvent.META_CTRL_ON) != 0 ||
            mVirtualControlKeyDown ||
            peekExtraKeysSpecialButton(SpecialButton.CTRL);
    }

    private String extractUrlAt(MotionEvent e) {
        TerminalSession session = mActivity.getCurrentSession();
        TerminalView terminalView = mActivity.getTerminalView();
        if (session == null || terminalView == null) return null;
        TerminalEmulator term = session.getEmulator();
        if (term == null) return null;

        int[] columnAndRow = terminalView.getColumnAndRow(e, true);
        int col = columnAndRow[0];
        int row = columnAndRow[1];
        if (col < 0 || col >= term.mColumns || row < -term.getScreen().getActiveTranscriptRows() || row >= term.mRows) {
            return null;
        }
        String osc8Url = term.getScreen().getHyperlinkAt(col, row);
        if (osc8Url != null) {
            return osc8Url;
        }
        int[] offsetInWord = new int[1];
        String wordAtTap = term.getScreen().getWordAtLocation(col, row, offsetInWord);
        return TermuxUrlUtils.extractUrlAtOffset(wordAtTap, offsetInWord[0]);
    }

    @Override
    public boolean shouldBackButtonBeMappedToEscape() {
        return mActivity.getProperties().isBackKeyTheEscapeKey();
    }

    @Override
    public boolean shouldEnforceCharBasedInput() {
        return mActivity.getProperties().isEnforcingCharBasedInput();
    }

    @Override
    public int getKeyboardMode() {
        TermuxAppSharedPreferences preferences = mActivity.getPreferences();

        // An explicitly set preference wins, so that the mode shown in the settings is the mode that
        // is actually used. The `enforce-char-based-input` property is only used as the fallback for
        // users that have set it and have not touched the preference.
        boolean enforceCharBasedInput = mActivity.getProperties() != null && shouldEnforceCharBasedInput();
        String keyboardMode = preferences != null
            ? preferences.getKeyboardMode(enforceCharBasedInput)
            : (enforceCharBasedInput
                ? TermuxPreferenceConstants.TERMUX_APP.VALUE_KEYBOARD_MODE_SECURE
                : TermuxPreferenceConstants.TERMUX_APP.VALUE_KEYBOARD_MODE_STANDARD);

        if (TermuxPreferenceConstants.TERMUX_APP.VALUE_KEYBOARD_MODE_IME.equals(keyboardMode))
            return KEYBOARD_MODE_IME;
        if (TermuxPreferenceConstants.TERMUX_APP.VALUE_KEYBOARD_MODE_SECURE.equals(keyboardMode))
            return KEYBOARD_MODE_SECURE;
        return KEYBOARD_MODE_STANDARD;
    }

    @Override
    public boolean shouldUseCtrlSpaceWorkaround() {
        return mActivity.getProperties().isUsingCtrlSpaceWorkaround();
    }

    @Override
    public boolean isTerminalViewSelected() {
        return mActivity.getTerminalToolbarViewPager() == null || mActivity.isTerminalViewSelected() || mActivity.getTerminalView().hasFocus();
    }



    @Override
    public void copyModeChanged(boolean copyMode) {
        // Disable drawer while copying.
        mActivity.getDrawer().setDrawerLockMode(copyMode ? DrawerLayout.LOCK_MODE_LOCKED_CLOSED : DrawerLayout.LOCK_MODE_UNLOCKED);
    }



    /**
     * Handle the desktop clipboard shortcuts while text is selected, instead of letting the terminal
     * send the raw control character (e.g. `SIGINT` for `Ctrl+C`). Called before {@link TerminalView}
     * clears the selection, which is why it cannot be done in
     * {@link #onKeyDown(int, KeyEvent, TerminalSession)}.
     */
    @Override
    public boolean onKeyDownWhileSelectingText(int keyCode, KeyEvent e) {
        if (mActivity.getProperties().areHardwareKeyboardShortcutsDisabled()) return false;
        return performClipboardAction(resolveClipboardShortcut(
            e.getUnicodeChar(0), e.isCtrlPressed(), e.isShiftPressed(), e.isAltPressed()));
    }

    @Override
    public boolean onTextInputWhileSelectingText(CharSequence text, boolean controlDown) {
        return onTextInputWhileSelectingText(text, controlDown, false, false);
    }

    @Override
    public boolean onTextInputWhileSelectingText(CharSequence text, boolean controlDown, boolean altDown, boolean shiftDown) {
        if (!controlDown || text.length() != 1) return false;
        return handleVirtualClipboardShortcut(text.charAt(0), controlDown, altDown, shiftDown);
    }

    @SuppressLint("RtlHardcoded")
    @Override
    public boolean onThreeFingerTap() {
        mActivity.getDrawer().openDrawer(Gravity.LEFT);
        return true;
    }

    @Override
    public boolean onSessionSwipe(boolean forward) {
        TermuxAppSharedPreferences preferences = mActivity.getPreferences();
        if (preferences != null && preferences.isSessionSwipeReversed()) {
            forward = !forward;
        }
        mTermuxTerminalSessionActivityClient.switchToSession(forward);
        return true;
    }

    @SuppressLint("RtlHardcoded")
    @Override
    public boolean onKeyDown(int keyCode, KeyEvent e, TerminalSession currentSession) {
        if (handleVirtualKeys(keyCode, e, true)) return true;

        final boolean hardwareShortcutsEnabled = !mActivity.getProperties().areHardwareKeyboardShortcutsDisabled();

        if (keyCode == KeyEvent.KEYCODE_ENTER && !currentSession.isRunning()) {
            mTermuxTerminalSessionActivityClient.removeFinishedSession(currentSession);
            return true;
        } else if (hardwareShortcutsEnabled &&
            e.isCtrlPressed() && e.isAltPressed()) {
            // Get the unmodified code point:
            int unicodeChar = e.getUnicodeChar(0);

            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN || unicodeChar == 'n'/* next */) {
                mTermuxTerminalSessionActivityClient.switchToSession(true);
            } else if (keyCode == KeyEvent.KEYCODE_DPAD_UP || unicodeChar == 'p' /* previous */) {
                mTermuxTerminalSessionActivityClient.switchToSession(false);
            } else if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                mActivity.getDrawer().openDrawer(Gravity.LEFT);
            } else if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                mActivity.getDrawer().closeDrawers();
            } else if (unicodeChar == 'k'/* keyboard */) {
                onToggleSoftKeyboardRequest();
            } else if (unicodeChar == 'm'/* menu */) {
                mActivity.getTerminalView().showContextMenu();
            } else if (unicodeChar == 'r'/* rename */) {
                mTermuxTerminalSessionActivityClient.renameSession(currentSession);
            } else if (unicodeChar == 'c'/* create */) {
                mTermuxTerminalSessionActivityClient.addNewSession(false, null);
            } else if (unicodeChar == 'u' /* urls */) {
                showUrlSelection();
            } else if (unicodeChar == 'v') {
                doPaste();
            } else if (unicodeChar == '+' || e.getUnicodeChar(KeyEvent.META_SHIFT_ON) == '+') {
                // We also check for the shifted char here since shift may be required to produce '+',
                // see https://github.com/termux/termux-api/issues/2
                changeFontSize(true);
            } else if (unicodeChar == '-') {
                changeFontSize(false);
            } else if (unicodeChar >= '1' && unicodeChar <= '9') {
                int index = unicodeChar - '1';
                mTermuxTerminalSessionActivityClient.switchToSession(index);
            } else if (unicodeChar == '[') {
                return mActivity.getTerminalView().jumpToPrompt(true);
            } else if (unicodeChar == ']') {
                return mActivity.getTerminalView().jumpToPrompt(false);
            } else if (unicodeChar == 'o') {
                copyLastCommandOutput();
            } else {
                return false;
            }
            return true;
        }

        if (hardwareShortcutsEnabled &&
            e.isCtrlPressed() && e.isShiftPressed() && !e.isAltPressed()) {
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP && mActivity.getTerminalView().jumpToPrompt(true)) {
                return true;
            } else if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN && mActivity.getTerminalView().jumpToPrompt(false)) {
                return true;
            }
        }

        // Paste on `Ctrl+Shift+V`, and on bare `Ctrl+V` when the preference allows it, instead of
        // letting the terminal send `SYN`. `Ctrl+Alt+V` is handled above. Copy is handled by
        // `onKeyDownWhileSelectingText()` before the selection is cleared. This runs before the key
        // is mapped to a control character below.
        if (hardwareShortcutsEnabled &&
            resolveClipboardShortcut(e.getUnicodeChar(0), e.isCtrlPressed(), e.isShiftPressed(), e.isAltPressed()) == ClipboardShortcut.Action.PASTE) {
            doPaste();
            return true;
        }

        return false;

    }



    @Override
    public boolean onKeyUp(int keyCode, KeyEvent e) {
        // If emulator is not set, like if bootstrap installation failed and user dismissed the error
        // dialog, then just exit the activity, otherwise they will be stuck in a broken state.
        if (keyCode == KeyEvent.KEYCODE_BACK && mActivity.getTerminalView().mEmulator == null) {
            mActivity.finishActivityIfNotFinishing();
            return true;
        }

        return handleVirtualKeys(keyCode, e, false);
    }

    /** Handle dedicated volume buttons as virtual keys if applicable. */
    private boolean handleVirtualKeys(int keyCode, KeyEvent event, boolean down) {
        InputDevice inputDevice = event.getDevice();
        if (mActivity.getProperties().areVirtualVolumeKeysDisabled()) {
            return false;
        } else if (inputDevice != null && inputDevice.getKeyboardType() == InputDevice.KEYBOARD_TYPE_ALPHABETIC) {
            // Do not steal dedicated buttons from a full external keyboard.
            return false;
        } else if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            mVirtualControlKeyDown = down;
            return true;
        } else if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            mVirtualFnKeyDown = down;
            return true;
        }
        return false;
    }



    @Override
    public boolean readControlKey() {
        return readExtraKeysSpecialButton(SpecialButton.CTRL) || mVirtualControlKeyDown;
    }

    @Override
    public boolean readAltKey() {
        return readExtraKeysSpecialButton(SpecialButton.ALT);
    }

    @Override
    public boolean readShiftKey() {
        return readExtraKeysSpecialButton(SpecialButton.SHIFT);
    }

    @Override
    public boolean readFnKey() {
        return readExtraKeysSpecialButton(SpecialButton.FN);
    }

    public boolean readExtraKeysSpecialButton(SpecialButton specialButton) {
        return readExtraKeysSpecialButton(specialButton, true);
    }

    private boolean peekExtraKeysSpecialButton(SpecialButton specialButton) {
        return readExtraKeysSpecialButton(specialButton, false);
    }

    private boolean readExtraKeysSpecialButton(SpecialButton specialButton, boolean autoSetInActive) {
        if (mActivity.getExtraKeysView() == null) return false;
        Boolean state = mActivity.getExtraKeysView().readSpecialButton(specialButton, autoSetInActive);
        if (state == null) {
            Logger.logError(LOG_TAG,"Failed to read an unregistered " + specialButton + " special button value from extra keys.");
            return false;
        }
        return state;
    }

    @Override
    public boolean onLongPress(MotionEvent event) {
        return false;
    }



    @Override
    public boolean onCodePoint(final int codePoint, boolean ctrlDown, TerminalSession session) {
        return onCodePoint(codePoint, ctrlDown, false, false, session);
    }

    @Override
    public boolean onCodePoint(final int codePoint, boolean ctrlDown, boolean altDown, boolean shiftDown, TerminalSession session) {
        // The extra keys bar and soft keyboard deliver code points instead of KeyEvents, so
        // clipboard shortcuts are resolved here using the exact modifier snapshot from TerminalView.
        if (handleVirtualClipboardShortcut(codePoint, ctrlDown, altDown, shiftDown))
            return true;

        if (mVirtualFnKeyDown) {
            int resultingKeyCode = -1;
            int resultingCodePoint = -1;
            boolean virtualFnAltDown = false;
            int lowerCase = Character.toLowerCase(codePoint);
            switch (lowerCase) {
                // Arrow keys.
                case 'w':
                    resultingKeyCode = KeyEvent.KEYCODE_DPAD_UP;
                    break;
                case 'a':
                    resultingKeyCode = KeyEvent.KEYCODE_DPAD_LEFT;
                    break;
                case 's':
                    resultingKeyCode = KeyEvent.KEYCODE_DPAD_DOWN;
                    break;
                case 'd':
                    resultingKeyCode = KeyEvent.KEYCODE_DPAD_RIGHT;
                    break;

                // Page up and down.
                case 'p':
                    resultingKeyCode = KeyEvent.KEYCODE_PAGE_UP;
                    break;
                case 'n':
                    resultingKeyCode = KeyEvent.KEYCODE_PAGE_DOWN;
                    break;

                // Some special keys:
                case 't':
                    resultingKeyCode = KeyEvent.KEYCODE_TAB;
                    break;
                case 'i':
                    resultingKeyCode = KeyEvent.KEYCODE_INSERT;
                    break;
                case 'h':
                    resultingCodePoint = '~';
                    break;

                // Special characters to input.
                case 'u':
                    resultingCodePoint = '_';
                    break;
                case 'l':
                    resultingCodePoint = '|';
                    break;

                // Function keys.
                case '1':
                case '2':
                case '3':
                case '4':
                case '5':
                case '6':
                case '7':
                case '8':
                case '9':
                    resultingKeyCode = (codePoint - '1') + KeyEvent.KEYCODE_F1;
                    break;
                case '0':
                    resultingKeyCode = KeyEvent.KEYCODE_F10;
                    break;

                // Other special keys.
                case 'e':
                    resultingCodePoint = /*Escape*/ 27;
                    break;
                case '.':
                    resultingCodePoint = /*^.*/ 28;
                    break;

                case 'b': // alt+b, jumping backward in readline.
                case 'f': // alf+f, jumping forward in readline.
                case 'x': // alt+x, common in emacs.
                    resultingCodePoint = lowerCase;
                    virtualFnAltDown = true;
                    break;

                // Volume control.
                case 'v':
                    resultingCodePoint = -1;
                    AudioManager audio = (AudioManager) mActivity.getSystemService(Context.AUDIO_SERVICE);
                    audio.adjustSuggestedStreamVolume(AudioManager.ADJUST_SAME, AudioManager.USE_DEFAULT_STREAM_TYPE, AudioManager.FLAG_SHOW_UI);
                    break;

                // Writing mode:
                case 'q':
                case 'k':
                    mActivity.toggleTerminalToolbar();
                    mVirtualFnKeyDown=false; // force disable fn key down to restore keyboard input into terminal view, fixes termux/termux-app#1420
                    break;
            }

            if (resultingKeyCode != -1) {
                TerminalEmulator term = session.getEmulator();
                session.write(KeyHandler.getCode(resultingKeyCode, 0, term.isCursorKeysApplicationMode(), term.isKeypadApplicationMode()));
            } else if (resultingCodePoint != -1) {
                session.writeCodePoint(virtualFnAltDown, resultingCodePoint);
            }
            return true;
        } else if (ctrlDown) {
            if (codePoint == 106 /* Ctrl+j or \n */ && !session.isRunning()) {
                mTermuxTerminalSessionActivityClient.removeFinishedSession(session);
                return true;
            }

            List<KeyboardShortcut> shortcuts = mSessionShortcuts;
            if (shortcuts != null && !shortcuts.isEmpty()) {
                int codePointLowerCase = Character.toLowerCase(codePoint);
                for (int i = shortcuts.size() - 1; i >= 0; i--) {
                    KeyboardShortcut shortcut = shortcuts.get(i);
                    if (codePointLowerCase == shortcut.codePoint) {
                        switch (shortcut.shortcutAction) {
                            case TermuxPropertyConstants.ACTION_SHORTCUT_CREATE_SESSION:
                                mTermuxTerminalSessionActivityClient.addNewSession(false, null);
                                return true;
                            case TermuxPropertyConstants.ACTION_SHORTCUT_NEXT_SESSION:
                                mTermuxTerminalSessionActivityClient.switchToSession(true);
                                return true;
                            case TermuxPropertyConstants.ACTION_SHORTCUT_PREVIOUS_SESSION:
                                mTermuxTerminalSessionActivityClient.switchToSession(false);
                                return true;
                            case TermuxPropertyConstants.ACTION_SHORTCUT_RENAME_SESSION:
                                mTermuxTerminalSessionActivityClient.renameSession(mActivity.getCurrentSession());
                                return true;
                        }
                    }
                }
            }
        }

        return false;
    }

    /**
     * Set the terminal sessions shortcuts.
     */
    private void setSessionShortcuts() {
        mSessionShortcuts = new ArrayList<>();

        // The {@link TermuxPropertyConstants#MAP_SESSION_SHORTCUTS} stores the session shortcut key and action pair
        for (Map.Entry<String, Integer> entry : TermuxPropertyConstants.MAP_SESSION_SHORTCUTS.entrySet()) {
            // The mMap stores the code points for the session shortcuts while loading properties
            Integer codePoint = (Integer) mActivity.getProperties().getInternalPropertyValue(entry.getKey(), true);
            // If codePoint is null, then session shortcut did not exist in properties or was invalid
            // as parsed by {@link #getCodePointForSessionShortcuts(String,String)}
            // If codePoint is not null, then get the action for the MAP_SESSION_SHORTCUTS key and
            // add the code point to sessionShortcuts
            if (codePoint != null)
                mSessionShortcuts.add(new KeyboardShortcut(codePoint, entry.getValue()));
        }
    }





    public void changeFontSize(boolean increase) {
        mActivity.getPreferences().changeFontSize(increase);
        mActivity.getTerminalView().setTextSize(mActivity.getPreferences().getFontSize());
    }



    /**
     * Called when user requests the soft keyboard to be toggled via "KEYBOARD" toggle button in
     * drawer or extra keys, or with ctrl+alt+k hardware keyboard shortcut.
     */
    public void onToggleSoftKeyboardRequest() {
        final boolean imeKeyboardMode = getKeyboardMode() == KEYBOARD_MODE_IME;
        // If soft keyboard toggle behaviour is enable/disabled
        if (mActivity.getProperties().shouldEnableDisableSoftKeyboardOnToggle()) {
            boolean isCurrentlyDisabled = imeKeyboardMode
                ? isSoftKeyboardDisabledByConfig()
                : KeyboardUtils.areDisableSoftKeyboardFlagsSet(mActivity);
            if (!isCurrentlyDisabled) {
                Logger.logVerbose(LOG_TAG, "Disabling soft keyboard on toggle");
                mActivity.getPreferences().setSoftKeyboardEnabled(false);
                if (imeKeyboardMode) {
                    KeyboardUtils.hideSoftKeyboard(mActivity, mActivity.getTerminalView());
                } else {
                    KeyboardUtils.disableSoftKeyboard(mActivity, mActivity.getTerminalView());
                }
            } else {
                // Show with a delay, otherwise pressing keyboard toggle won't show the keyboard after
                // switching back from another app if keyboard was previously disabled by user.
                // Also request focus, since it wouldn't have been requested at startup by
                // setSoftKeyboardState if keyboard was disabled. #2112
                Logger.logVerbose(LOG_TAG, "Enabling soft keyboard on toggle");
                mActivity.getPreferences().setSoftKeyboardEnabled(true);
                KeyboardUtils.clearDisableSoftKeyboardFlags(mActivity);
                if (mShowSoftKeyboardWithDelayOnce) {
                    mShowSoftKeyboardWithDelayOnce = false;
                    mActivity.getTerminalView().postDelayed(getShowSoftKeyboardRunnable(), 500);
                    mActivity.getTerminalView().requestFocus();
                } else {
                    KeyboardUtils.showSoftKeyboard(mActivity, mActivity.getTerminalView());
                }
            }
        }
        // If soft keyboard toggle behaviour is show/hide
        else {
            // If soft keyboard is disabled by user for Termux
            if (!mActivity.getPreferences().isSoftKeyboardEnabled()) {
                Logger.logVerbose(LOG_TAG, "Maintaining disabled soft keyboard on toggle");
                if (imeKeyboardMode) {
                    KeyboardUtils.hideSoftKeyboard(mActivity, mActivity.getTerminalView());
                } else {
                    KeyboardUtils.disableSoftKeyboard(mActivity, mActivity.getTerminalView());
                }
            } else {
                Logger.logVerbose(LOG_TAG, "Showing/Hiding soft keyboard on toggle");
                KeyboardUtils.clearDisableSoftKeyboardFlags(mActivity);
                KeyboardUtils.toggleSoftKeyboard(mActivity);
            }
        }
    }

    private boolean isSoftKeyboardDisabledByConfig() {
        TermuxAppSharedPreferences preferences = mActivity.getPreferences();
        return preferences != null && KeyboardUtils.shouldSoftKeyboardBeDisabled(mActivity,
            preferences.isSoftKeyboardEnabled(),
            preferences.isSoftKeyboardEnabledOnlyIfNoHardware());
    }

    static boolean shouldShowSoftKeyboardOnSingleTap(boolean disableFlagsSet,
                                                     boolean imeKeyboardMode,
                                                     boolean softKeyboardDisabledByConfig) {
        return !disableFlagsSet && !(imeKeyboardMode && softKeyboardDisabledByConfig);
    }

    public void setSoftKeyboardState(boolean isStartup, boolean isReloadTermuxProperties) {
        boolean noShowKeyboard = false;

        // Requesting terminal view focus is necessary regardless of if soft keyboard is to be
        // disabled or hidden at startup, otherwise if hardware keyboard is attached and user
        // starts typing on hardware keyboard without tapping on the terminal first, then a colour
        // tint will be added to the terminal as highlight for the focussed view. Test with a light
        // theme. For android 8.+, the "defaultFocusHighlightEnabled" attribute is also set to false
        // in TerminalView layout to fix the issue.

        final boolean textInputViewSelected = mActivity.isTerminalToolbarTextInputViewSelected();
        final boolean imeKeyboardMode = getKeyboardMode() == KEYBOARD_MODE_IME;
        final boolean softKeyboardDisabledByConfig = isSoftKeyboardDisabledByConfig();

        // The terminal view must not be made non IME focusable if the toolbar text input view is
        // selected or if the keyboard mode is `ime`, since the IME must be able to attach to the
        // terminal view for text to be committed to it.

        // If soft keyboard is disabled by user for Termux (check function docs for Termux behaviour info)
        if (!textInputViewSelected && !imeKeyboardMode && softKeyboardDisabledByConfig) {
            Logger.logVerbose(LOG_TAG, "Maintaining disabled soft keyboard");
            KeyboardUtils.disableSoftKeyboard(mActivity, mActivity.getTerminalView());
            mActivity.getTerminalView().requestFocus();
            noShowKeyboard = true;
            // Delay is only required if onCreate() is called like when Termux app is exited with
            // double back press, not when Termux app is switched back from another app and keyboard
            // toggle is pressed to enable keyboard
            if (isStartup && mActivity.isOnResumeAfterOnCreate())
                mShowSoftKeyboardWithDelayOnce = true;
        } else {
            // Set flag to automatically push up TerminalView when keyboard is opened instead of showing over it
            KeyboardUtils.setSoftInputModeAdjustResize(mActivity);

            // Clear any previous flags to disable soft keyboard in case setting updated
            KeyboardUtils.clearDisableSoftKeyboardFlags(mActivity);

            // The flags that disable the soft keyboard cannot be set in `ime` keyboard mode, since
            // that would also make the terminal view non IME focusable. Hide the soft keyboard
            // instead if the user does not want it shown.
            if (!textInputViewSelected && imeKeyboardMode && softKeyboardDisabledByConfig) {
                Logger.logVerbose(LOG_TAG, "Hiding soft keyboard for ime keyboard mode");
                KeyboardUtils.hideSoftKeyboard(mActivity, mActivity.getTerminalView());
                mActivity.getTerminalView().requestFocus();
                noShowKeyboard = true;
            }
            // If soft keyboard is to be hidden on startup
            else if (isStartup && mActivity.getProperties().shouldSoftKeyboardBeHiddenOnStartup()) {
                Logger.logVerbose(LOG_TAG, "Hiding soft keyboard on startup");
                // Required to keep keyboard hidden when Termux app is switched back from another app
                KeyboardUtils.setSoftKeyboardAlwaysHiddenFlags(mActivity);

                KeyboardUtils.hideSoftKeyboard(mActivity, mActivity.getTerminalView());
                if (!textInputViewSelected) mActivity.getTerminalView().requestFocus();
                noShowKeyboard = true;
                // Required to keep keyboard hidden on app startup
                mShowSoftKeyboardIgnoreOnce = true;
            }
        }

        mActivity.getTerminalView().setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View view, boolean hasFocus) {
                // Force show soft keyboard if TerminalView or toolbar text input view has
                // focus and close it if they don't
                boolean textInputViewHasFocus = false;
                final EditText textInputView =  mActivity.findViewById(R.id.terminal_toolbar_text_input);
                if (textInputView != null) textInputViewHasFocus = textInputView.hasFocus();

                // Do not request the soft keyboard while it is disabled for the window, otherwise an
                // empty IME window may be created and left behind as a blurred overlay. This is the
                // same check that `onSingleTapUp()` uses before showing the soft keyboard. Also keep
                // the soft keyboard hidden when the terminal view regains focus in `ime` mode while
                // soft keyboard is disabled.
                final boolean shouldShow = shouldShowSoftKeyboardOnFocusChange(
                    hasFocus,
                    textInputViewHasFocus,
                    KeyboardUtils.areDisableSoftKeyboardFlagsSet(mActivity),
                    getKeyboardMode() == KEYBOARD_MODE_IME,
                    isSoftKeyboardDisabledByConfig());

                if (shouldShow) {
                    if (mShowSoftKeyboardIgnoreOnce) {
                        mShowSoftKeyboardIgnoreOnce = false; return;
                    }
                    Logger.logVerbose(LOG_TAG, "Showing soft keyboard on focus change");
                } else {
                    Logger.logVerbose(LOG_TAG, "Hiding soft keyboard on focus change");
                }

                KeyboardUtils.setSoftKeyboardVisibility(getShowSoftKeyboardRunnable(), mActivity, mActivity.getTerminalView(), shouldShow);
            }
        });

        // Do not force show soft keyboard if termux-reload-settings command was run with hardware keyboard
        // or soft keyboard is to be hidden or is disabled
        if (!isReloadTermuxProperties && !noShowKeyboard) {
            // Request focus for TerminalView
            // Also show the keyboard, since onFocusChange will not be called if TerminalView already
            // had focus on startup to show the keyboard, like when opening url with context menu
            // "Select URL" long press and returning to Termux app with back button. This
            // will also show keyboard even if it was closed before opening url. #2111
            Logger.logVerbose(LOG_TAG, "Requesting TerminalView focus and showing soft keyboard");
            mActivity.getTerminalView().requestFocus();
            mActivity.getTerminalView().postDelayed(getShowSoftKeyboardRunnable(), 300);
        }
    }

    static boolean shouldShowSoftKeyboardOnFocusChange(boolean terminalViewHasFocus,
                                                       boolean textInputViewHasFocus,
                                                       boolean disableFlagsSet,
                                                       boolean imeKeyboardMode,
                                                       boolean softKeyboardDisabledByConfig) {
        if (textInputViewHasFocus) {
            return !disableFlagsSet;
        }
        return terminalViewHasFocus && !disableFlagsSet && !(imeKeyboardMode && softKeyboardDisabledByConfig);
    }

    /**
     * Called when the terminal toolbar switches back from the text input page to the extra keys
     * page. Re-applies the soft keyboard disabled state before returning focus to the terminal
     * view, since selecting the text input page clears {@code FLAG_ALT_FOCUSABLE_IM}.
     */
    public void onTerminalViewSelected() {
        TerminalView terminalView = mActivity.getTerminalView();
        if (terminalView == null) return;

        restoreSoftKeyboardStateForTerminalView(mActivity, terminalView, getShowSoftKeyboardRunnable(),
            getKeyboardMode(), isSoftKeyboardDisabledByConfig());
    }

    static void restoreSoftKeyboardStateForTerminalView(Activity activity, View terminalView,
                                                        Runnable showSoftKeyboardRunnable,
                                                        int keyboardMode, boolean shouldDisable) {
        if (shouldDisable) {
            if (showSoftKeyboardRunnable != null) {
                terminalView.removeCallbacks(showSoftKeyboardRunnable);
            }
            if (keyboardMode == KEYBOARD_MODE_IME) {
                Logger.logVerbose(LOG_TAG, "Hiding soft keyboard on returning to terminal view for ime keyboard mode");
                KeyboardUtils.hideSoftKeyboard(activity, terminalView);
            } else {
                Logger.logVerbose(LOG_TAG, "Restoring disabled soft keyboard on returning to terminal view");
                KeyboardUtils.disableSoftKeyboard(activity, terminalView);
            }
        }
        terminalView.requestFocus();
    }

    private Runnable getShowSoftKeyboardRunnable() {
        if (mShowSoftKeyboardRunnable == null) {
            mShowSoftKeyboardRunnable = () -> {
                KeyboardUtils.showSoftKeyboard(mActivity, mActivity.getTerminalView());
            };
        }
        return mShowSoftKeyboardRunnable;
    }



    public void setTerminalCursorBlinkerState(boolean start) {
        if (start) {
            // If set/update the cursor blinking rate is successful, then enable cursor blinker
            if (mActivity.getTerminalView().setTerminalCursorBlinkerRate(mActivity.getProperties().getTerminalCursorBlinkRate()))
                mActivity.getTerminalView().setTerminalCursorBlinkerState(true, true);
            else
                Logger.logError(LOG_TAG,"Failed to start cursor blinker");
        } else {
            // Disable cursor blinker
            mActivity.getTerminalView().setTerminalCursorBlinkerState(false, true);
        }
    }



    public void shareSessionTranscript() {
        TerminalSession session = mActivity.getCurrentSession();
        if (session == null) return;

        String transcriptText = ShellUtils.getTerminalSessionTranscriptText(session, false, true);
        if (transcriptText == null) return;

        // See https://github.com/termux/termux-app/issues/1166.
        transcriptText = DataUtils.getTruncatedCommandOutput(transcriptText, DataUtils.TRANSACTION_SIZE_LIMIT_IN_BYTES, false, true, false).trim();
        ShareUtils.shareText(mActivity, mActivity.getString(R.string.title_share_transcript),
            transcriptText, mActivity.getString(R.string.title_share_transcript_with));
    }

    public void shareSelectedText() {
        String selectedText = mActivity.getTerminalView().getStoredSelectedText();
        if (DataUtils.isNullOrEmpty(selectedText)) return;
        ShareUtils.shareText(mActivity, mActivity.getString(R.string.title_share_selected_text),
            selectedText, mActivity.getString(R.string.title_share_selected_text_with));
    }

    public void copyLastCommandOutput() {
        TerminalSession session = mActivity.getCurrentSession();
        if (session == null || session.getEmulator() == null) return;
        String output = session.getEmulator().getScreen().getLastCommandOutput();
        if (DataUtils.isNullOrEmpty(output)) {
            mActivity.showToast(mActivity.getString(R.string.msg_command_output_none_found), false);
            return;
        }
        ShareUtils.copyTextToClipboard(mActivity, output,
            mActivity.getString(R.string.msg_command_output_copied_to_clipboard));
    }

    /**
     * Collect plain-text URLs and {@code OSC 8} hyperlinks in true chronological (oldest-to-newest)
     * screen order across wrapped logical lines, refreshing duplicates to their latest appearance.
     */
    static LinkedHashSet<CharSequence> collectUrlsChronologically(TerminalEmulator emulator) {
        LinkedHashSet<CharSequence> urlSet = new LinkedHashSet<>();
        if (emulator == null) return urlSet;
        TerminalBuffer screen = emulator.getScreen();
        if (screen == null) return urlSet;

        int minRow = -screen.getActiveTranscriptRows();
        int maxRow = emulator.mRows - 1;
        int columns = emulator.mColumns;
        LinkedHashSet<CharSequence> rowOsc8 = new LinkedHashSet<>();

        int row = minRow;
        while (row <= maxRow) {
            int endRow = row;
            while (endRow < maxRow && screen.isRowJoinedWithNext(endRow)) {
                endRow++;
            }
            String lineText = screen.getSelectedText(0, row, columns, endRow, true, true);
            if (lineText != null && lineText.contains("://")) {
                for (CharSequence url : TermuxUrlUtils.extractUrls(lineText)) {
                    urlSet.remove(url);
                    urlSet.add(url);
                }
            }
            rowOsc8.clear();
            for (int r = row; r <= endRow; r++) {
                screen.collectRowHyperlinks(r, rowOsc8);
            }
            for (CharSequence url : rowOsc8) {
                urlSet.remove(url);
                urlSet.add(url);
            }
            row = endRow + 1;
        }
        return urlSet;
    }

    public void showUrlSelection() {
        TerminalSession session = mActivity.getCurrentSession();
        if (session == null) return;

        LinkedHashSet<CharSequence> urlSet = collectUrlsChronologically(session.getEmulator());
        if (urlSet.isEmpty()) {
            new AlertDialog.Builder(mActivity).setMessage(R.string.title_select_url_none_found).show();
            return;
        }

        final CharSequence[] urls = urlSet.toArray(new CharSequence[0]);
        Collections.reverse(Arrays.asList(urls)); // Latest first.

        // Click to copy url (or pure path for file://) to clipboard:
        final AlertDialog dialog = new AlertDialog.Builder(mActivity).setItems(urls, (di, which) -> {
            String url = (String) urls[which];
            ShareUtils.copyUrlToClipboard(mActivity, url);
        }).setTitle(R.string.title_select_url_dialog).create();

        // Long press to open URL:
        dialog.setOnShowListener(di -> {
            ListView lv = dialog.getListView(); // this is a ListView with your "buds" in it
            lv.setOnItemLongClickListener((parent, view, position, id) -> {
                dialog.dismiss();
                String url = (String) urls[position];
                ShareUtils.openUrl(mActivity, url);
                return true;
            });
        });

        dialog.show();
    }

    public void reportIssueFromTranscript() {
        TerminalSession session = mActivity.getCurrentSession();
        if (session == null) return;

        final String transcriptText = ShellUtils.getTerminalSessionTranscriptText(session, false, true);
        if (transcriptText == null) return;

        MessageDialogUtils.showMessage(mActivity, TermuxConstants.TERMUX_APP_NAME + " Report Issue",
            mActivity.getString(R.string.msg_add_termux_debug_info),
            mActivity.getString(com.termux.shared.R.string.action_yes), (dialog, which) -> reportIssueFromTranscript(transcriptText, true),
            mActivity.getString(com.termux.shared.R.string.action_no), (dialog, which) -> reportIssueFromTranscript(transcriptText, false),
            null);
    }

    private void reportIssueFromTranscript(String transcriptText, boolean addTermuxDebugInfo) {
        Logger.showToast(mActivity, mActivity.getString(R.string.msg_generating_report), true);

        new Thread() {
            @Override
            public void run() {
                StringBuilder reportString = new StringBuilder();

                String title = TermuxConstants.TERMUX_APP_NAME + " Report Issue";

                reportString.append("## Transcript\n");
                reportString.append("\n").append(MarkdownUtils.getMarkdownCodeForString(transcriptText, true));
                reportString.append("\n##\n");

                if (addTermuxDebugInfo) {
                    reportString.append("\n\n").append(TermuxUtils.getAppInfoMarkdownString(mActivity, TermuxUtils.AppInfoMode.TERMUX_AND_PLUGIN_PACKAGES));
                } else {
                    reportString.append("\n\n").append(TermuxUtils.getAppInfoMarkdownString(mActivity, TermuxUtils.AppInfoMode.TERMUX_PACKAGE));
                }

                reportString.append("\n\n").append(AndroidUtils.getDeviceInfoMarkdownString(mActivity, true));

                if (TermuxBootstrap.isAppPackageManagerAPT()) {
                    String termuxAptInfo = TermuxUtils.geAPTInfoMarkdownString(mActivity);
                    if (termuxAptInfo != null)
                        reportString.append("\n\n").append(termuxAptInfo);
                }

                if (addTermuxDebugInfo) {
                    String termuxDebugInfo = TermuxUtils.getTermuxDebugMarkdownString(mActivity);
                    if (termuxDebugInfo != null)
                        reportString.append("\n\n").append(termuxDebugInfo);
                }

                String userActionName = UserAction.REPORT_ISSUE_FROM_TRANSCRIPT.getName();

                ReportInfo reportInfo = new ReportInfo(userActionName,
                    TermuxConstants.TERMUX_APP.TERMUX_ACTIVITY_NAME, title);
                reportInfo.setReportString(reportString.toString());
                reportInfo.setReportStringSuffix("\n\n" + TermuxUtils.getReportIssueMarkdownString(mActivity));
                reportInfo.setReportSaveFileLabelAndPath(userActionName,
                    Environment.getExternalStorageDirectory() + "/" +
                        FileUtils.sanitizeFileName(TermuxConstants.TERMUX_APP_NAME + "-" + userActionName + ".log", true, true));

                ReportActivity.startReportActivity(mActivity, reportInfo);
            }
        }.start();
    }

    public void doPaste() {
        TerminalSession session = mActivity.getCurrentSession();
        if (session == null || !session.isRunning()) return;
        TerminalEmulator emulator = session.getEmulator();
        if (emulator == null) return;

        String text = ShareUtils.getTextStringFromClipboardIfSet(mActivity, true);
        if (text != null)
            emulator.paste(text);
    }

    /**
     * Resolve and execute a clipboard shortcut coming from virtual input (soft keyboard or extra
     * keys bar) using the exact modifier snapshot already read by {@link TerminalView}.
     */
    private boolean handleVirtualClipboardShortcut(int codePoint, boolean ctrlDown, boolean altDown, boolean shiftDown) {
        if (!ctrlDown || altDown || (codePoint != 'c' && codePoint != 'C' && codePoint != 'v' && codePoint != 'V')) {
            return false;
        }
        return performClipboardAction(resolveClipboardShortcut(codePoint, ctrlDown, shiftDown, altDown));
    }

    /**
     * Resolve what the given key means for the clipboard, using the current selection, the current
     * session's bracketed paste mode and the {@code Ctrl+V Paste} preference. Centralising the
     * decision here keeps the hardware keyboard, the extra keys bar and the soft keyboard consistent.
     */
    private ClipboardShortcut.Action resolveClipboardShortcut(int codePoint, boolean ctrl, boolean shift, boolean alt) {
        // Avoid gathering selection/session/preference state for the vast majority of keys.
        if (!ctrl || alt) return ClipboardShortcut.Action.NONE;
        TerminalView view = mActivity.getTerminalView();
        boolean hasSelection = view != null && view.isSelectingText();
        TerminalSession session = mActivity.getCurrentSession();
        boolean bracketedPaste = session != null && session.getEmulator() != null &&
            session.getEmulator().isBracketedPasteEnabled();
        return ClipboardShortcut.resolve(codePoint, ctrl, shift, alt, hasSelection, bracketedPaste, getBareCtrlVPasteMode());
    }

    /** Map the {@link TermuxPreferenceConstants.TERMUX_APP#KEY_CTRL_V_PASTE} preference to the resolver's mode. */
    private int getBareCtrlVPasteMode() {
        TermuxAppSharedPreferences preferences = mActivity.getPreferences();
        String mode = preferences != null
            ? preferences.getCtrlVPasteMode()
            : TermuxPreferenceConstants.TERMUX_APP.DEFAULT_VALUE_KEY_CTRL_V_PASTE;
        switch (mode) {
            case TermuxPreferenceConstants.TERMUX_APP.VALUE_CTRL_V_PASTE_ALWAYS:
                return ClipboardShortcut.BARE_CTRL_V_ALWAYS;
            case TermuxPreferenceConstants.TERMUX_APP.VALUE_CTRL_V_PASTE_BRACKETED:
                return ClipboardShortcut.BARE_CTRL_V_BRACKETED;
            default:
                return ClipboardShortcut.BARE_CTRL_V_OFF;
        }
    }

    /**
     * Perform a resolved clipboard action.
     *
     * @return {@code true} if the key was consumed.
     */
    private boolean performClipboardAction(ClipboardShortcut.Action action) {
        switch (action) {
            case COPY:
                return mActivity.getTerminalView().copySelectionToClipboard();
            case PASTE:
                doPaste();
                return true;
            default:
                return false;
        }
    }

}
