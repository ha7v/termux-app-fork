package com.termux.app.terminal.io;

import android.os.Handler;
import android.os.Looper;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.termux.app.TermuxActivity;
import com.termux.app.terminal.TermuxTerminalSessionActivityClient;
import com.termux.app.terminal.TermuxTerminalViewClient;
import com.termux.shared.logger.Logger;
import com.termux.shared.termux.extrakeys.ExtraKeysConstants;
import com.termux.shared.termux.extrakeys.ExtraKeysInfo;
import com.termux.shared.termux.extrakeys.ExtraKeysView;
import com.termux.shared.termux.settings.properties.TermuxPropertyConstants;
import com.termux.shared.termux.settings.properties.TermuxSharedProperties;
import com.termux.shared.termux.terminal.io.TerminalExtraKeys;
import com.termux.terminal.TerminalSession;
import com.termux.view.TerminalView;

import org.json.JSONException;

public class TermuxTerminalExtraKeys extends TerminalExtraKeys {

    private ExtraKeysInfo mExtraKeysInfo;

    final TermuxActivity mActivity;
    final TermuxTerminalViewClient mTermuxTerminalViewClient;
    final TermuxTerminalSessionActivityClient mTermuxTerminalSessionActivityClient;

    private static final String LOG_TAG = "TermuxTerminalExtraKeys";
    private static final String KEY_NEW_SESSION = "NEW_SESSION";
    private static final String KEY_NEXT_SESSION = "NEXT_SESSION";
    private static final String KEY_PREV_SESSION = "PREV_SESSION";
    private static final String KEY_RENAME_SESSION = "RENAME_SESSION";
    private static final String KEY_KILL_SESSION = "KILL_SESSION";
    private static final long KILL_SESSION_ARM_TIMEOUT_MS = 2000L;

    private final Handler mKillArmHandler = new Handler(Looper.getMainLooper());
    @Nullable
    private TerminalSession mArmedKillSession;
    private final Runnable mDisarmKillRunnable = this::disarmKillSession;

    public TermuxTerminalExtraKeys(TermuxActivity activity, @NonNull TerminalView terminalView,
                                   TermuxTerminalViewClient termuxTerminalViewClient,
                                   TermuxTerminalSessionActivityClient termuxTerminalSessionActivityClient) {
        super(terminalView);

        mActivity = activity;
        mTermuxTerminalViewClient = termuxTerminalViewClient;
        mTermuxTerminalSessionActivityClient = termuxTerminalSessionActivityClient;

        setExtraKeys();
    }

    /** Reload extra-keys matrix and style from {@link TermuxSharedProperties}. */
    public void onReloadProperties() {
        disarmKillSession();
        setExtraKeys();
    }


    /**
     * Set the terminal extra keys and style.
     */
    private void setExtraKeys() {
        mExtraKeysInfo = null;

        try {
            // The mMap stores the extra key and style string values while loading properties
            // Check {@link #getExtraKeysInternalPropertyValueFromValue(String)} and
            // {@link #getExtraKeysStyleInternalPropertyValueFromValue(String)}
            String extrakeys = (String) mActivity.getProperties().getInternalPropertyValue(TermuxPropertyConstants.KEY_EXTRA_KEYS, true);
            String extraKeysStyle = (String) mActivity.getProperties().getInternalPropertyValue(TermuxPropertyConstants.KEY_EXTRA_KEYS_STYLE, true);

            ExtraKeysConstants.ExtraKeyDisplayMap extraKeyDisplayMap = ExtraKeysInfo.getCharDisplayMapForStyle(extraKeysStyle);
            if (ExtraKeysConstants.EXTRA_KEY_DISPLAY_MAPS.DEFAULT_CHAR_DISPLAY.equals(extraKeyDisplayMap) && !TermuxPropertyConstants.DEFAULT_IVALUE_EXTRA_KEYS_STYLE.equals(extraKeysStyle)) {
                Logger.logError(TermuxSharedProperties.LOG_TAG, "The style \"" + extraKeysStyle + "\" for the key \"" + TermuxPropertyConstants.KEY_EXTRA_KEYS_STYLE + "\" is invalid. Using default style instead.");
                extraKeysStyle = TermuxPropertyConstants.DEFAULT_IVALUE_EXTRA_KEYS_STYLE;
            }

            mExtraKeysInfo = new ExtraKeysInfo(extrakeys, extraKeysStyle, ExtraKeysConstants.CONTROL_CHARS_ALIASES);
        } catch (JSONException e) {
            Logger.showToast(mActivity, "Could not load and set the \"" + TermuxPropertyConstants.KEY_EXTRA_KEYS + "\" property from the properties file: " + e.toString(), true);
            Logger.logStackTraceWithMessage(LOG_TAG, "Could not load and set the \"" + TermuxPropertyConstants.KEY_EXTRA_KEYS + "\" property from the properties file: ", e);

            try {
                mExtraKeysInfo = new ExtraKeysInfo(TermuxPropertyConstants.DEFAULT_IVALUE_EXTRA_KEYS, TermuxPropertyConstants.DEFAULT_IVALUE_EXTRA_KEYS_STYLE, ExtraKeysConstants.CONTROL_CHARS_ALIASES);
            } catch (JSONException e2) {
                Logger.showToast(mActivity, "Can't create default extra keys",true);
                Logger.logStackTraceWithMessage(LOG_TAG, "Could create default extra keys: ", e);
                mExtraKeysInfo = null;
            }
        }
    }

    public ExtraKeysInfo getExtraKeysInfo() {
        return mExtraKeysInfo;
    }

    @Override
    public void onTerminalExtraKeyButtonClick(View view, String key, boolean ctrlDown, boolean altDown, boolean shiftDown, boolean fnDown) {
        if (!KEY_KILL_SESSION.equals(key)) {
            disarmKillSession();
        }
        int shortcutAction = resolveExtraKeyShortcutAction(key);
        if (shortcutAction != 0) {
            if (mTermuxTerminalViewClient != null) {
                mTermuxTerminalViewClient.performShortcutAction(shortcutAction, mActivity != null ? mActivity.getCurrentSession() : null);
            }
            return;
        }
        if ("SCROLL".equals(key)) {
            TerminalView terminalView = mTermuxTerminalViewClient != null ? mTermuxTerminalViewClient.getActivity().getTerminalView() : null;
            if (terminalView != null && terminalView.mEmulator != null) {
                terminalView.mEmulator.toggleAutoScrollDisabled();
                if (mActivity != null) {
                    boolean locked = terminalView.mEmulator.isAutoScrollDisabled();
                    mActivity.showToast(mActivity.getString(
                        locked ? com.termux.R.string.msg_terminal_autoscroll_locked
                            : com.termux.R.string.msg_terminal_autoscroll_resumed), false);
                }
            }
        } else if (KEY_KILL_SESSION.equals(key)) {
            handleKillSessionKey();
        } else {
            super.onTerminalExtraKeyButtonClick(view, key, ctrlDown, altDown, shiftDown, fnDown);
        }
    }

    static int resolveExtraKeyShortcutAction(@Nullable String key) {
        if (key == null) return 0;
        switch (key) {
            case "KEYBOARD":
                return TermuxPropertyConstants.ACTION_SHORTCUT_TOGGLE_KEYBOARD;
            case "TEXT_INPUT":
                return TermuxPropertyConstants.ACTION_SHORTCUT_TOGGLE_TEXT_INPUT;
            case "DRAWER":
                return TermuxPropertyConstants.ACTION_SHORTCUT_TOGGLE_DRAWER;
            case "PASTE":
                return TermuxPropertyConstants.ACTION_SHORTCUT_PASTE;
            case KEY_NEW_SESSION:
                return TermuxPropertyConstants.ACTION_SHORTCUT_CREATE_SESSION;
            case KEY_NEXT_SESSION:
                return TermuxPropertyConstants.ACTION_SHORTCUT_NEXT_SESSION;
            case KEY_PREV_SESSION:
                return TermuxPropertyConstants.ACTION_SHORTCUT_PREVIOUS_SESSION;
            case KEY_RENAME_SESSION:
                return TermuxPropertyConstants.ACTION_SHORTCUT_RENAME_SESSION;
            case "SCROLL_TOP":
                return TermuxPropertyConstants.ACTION_SHORTCUT_SCROLL_TOP;
            case "SCROLL_BOTTOM":
                return TermuxPropertyConstants.ACTION_SHORTCUT_SCROLL_BOTTOM;
            default:
                return 0;
        }
    }

    private void handleKillSessionKey() {
        TerminalSession session = mActivity.getCurrentSession();
        if (session == null) {
            disarmKillSession();
            return;
        }
        if (!session.hasChildProcess()) {
            disarmKillSession();
            if (session.hasExited() && mTermuxTerminalSessionActivityClient != null)
                mTermuxTerminalSessionActivityClient.removeFinishedSession(session);
            return;
        }
        if (mArmedKillSession == session) {
            disarmKillSession();
            session.requestGracefulExit();
        } else {
            armKillSession(session);
        }
    }

    private void armKillSession(@NonNull TerminalSession session) {
        mKillArmHandler.removeCallbacks(mDisarmKillRunnable);
        mArmedKillSession = session;
        ExtraKeysView extraKeysView = mActivity.getExtraKeysView();
        if (extraKeysView != null) {
            extraKeysView.setDangerKey(KEY_KILL_SESSION);
        }
        mKillArmHandler.postDelayed(mDisarmKillRunnable, KILL_SESSION_ARM_TIMEOUT_MS);
    }

    public void disarmKillSession() {
        mKillArmHandler.removeCallbacks(mDisarmKillRunnable);
        if (mArmedKillSession != null) {
            mArmedKillSession = null;
            ExtraKeysView extraKeysView = mActivity.getExtraKeysView();
            if (extraKeysView != null) {
                extraKeysView.setDangerKey(null);
            }
        }
    }

}
