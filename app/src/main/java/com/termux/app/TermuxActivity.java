package com.termux.app;

import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.content.res.ColorStateList;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.view.ContextMenu;
import android.view.ContextMenu.ContextMenuInfo;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ListView;
import android.widget.RelativeLayout;
import android.widget.Toast;

import com.termux.R;
import com.termux.app.notification.TerminalNotificationController;
import com.termux.app.api.file.FileReceiverActivity;
import com.termux.app.terminal.TermuxActivityRootView;
import com.termux.app.terminal.TermuxTerminalSessionActivityClient;
import com.termux.app.terminal.io.TermuxTerminalExtraKeys;
import com.termux.shared.activities.ReportActivity;
import com.termux.shared.activity.ActivityUtils;
import com.termux.shared.activity.media.AppCompatActivityUtils;
import com.termux.shared.data.IntentUtils;
import com.termux.shared.android.PermissionUtils;
import com.termux.shared.data.DataUtils;
import com.termux.shared.termux.TermuxConstants;
import com.termux.shared.termux.TermuxConstants.TERMUX_APP.TERMUX_ACTIVITY;
import com.termux.app.activities.HelpActivity;
import com.termux.app.activities.SettingsActivity;
import com.termux.shared.termux.crash.TermuxCrashUtils;
import com.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences;
import com.termux.app.terminal.TermuxSessionsListViewController;
import com.termux.app.terminal.io.TerminalToolbarViewPager;
import com.termux.app.terminal.TermuxTerminalViewClient;
import com.termux.shared.termux.extrakeys.ExtraKeysView;
import com.termux.shared.termux.terminal.io.BellHandler;
import com.termux.shared.termux.interact.TextInputDialogUtils;
import com.termux.shared.logger.Logger;
import com.termux.shared.termux.TermuxUtils;
import com.termux.shared.termux.settings.properties.TermuxAppSharedProperties;
import com.termux.shared.termux.theme.TermuxThemeUtils;
import com.termux.shared.theme.NightMode;
import com.termux.shared.view.KeyboardUtils;
import com.termux.shared.view.ViewUtils;
import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalSessionClient;
import com.termux.view.TerminalView;
import com.termux.view.TerminalViewClient;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;
import androidx.drawerlayout.widget.DrawerLayout;

import java.util.Arrays;
import java.util.Collections;

/**
 * A terminal emulator activity.
 * <p/>
 * See
 * <ul>
 * <li>http://www.mongrel-phones.com.au/default/how_to_make_a_local_service_and_bind_to_it_in_android</li>
 * <li>https://code.google.com/p/android/issues/detail?id=6426</li>
 * </ul>
 * about memory leaks.
 */
public final class TermuxActivity extends AppCompatActivity implements ServiceConnection {

    /**
     * The connection to the {@link TermuxService}. Requested in {@link #onCreate(Bundle)} with a call to
     * {@link #bindService(Intent, ServiceConnection, int)}, and obtained and stored in
     * {@link #onServiceConnected(ComponentName, IBinder)}.
     */
    TermuxService mTermuxService;

    /**
     * The {@link TerminalView} shown in  {@link TermuxActivity} that displays the terminal.
     */
    TerminalView mTerminalView;

    /**
     *  The {@link TerminalViewClient} interface implementation to allow for communication between
     *  {@link TerminalView} and {@link TermuxActivity}.
     */
    TermuxTerminalViewClient mTermuxTerminalViewClient;

    /**
     *  The {@link TerminalSessionClient} interface implementation to allow for communication between
     *  {@link TerminalSession} and {@link TermuxActivity}.
     */
    TermuxTerminalSessionActivityClient mTermuxTerminalSessionActivityClient;

    /**
     * Termux app shared preferences manager.
     */
    private TermuxAppSharedPreferences mPreferences;

    /**
     * Termux app SharedProperties loaded from termux.properties
     */
    private TermuxAppSharedProperties mProperties;

    /**
     * The root view of the {@link TermuxActivity}.
     */
    TermuxActivityRootView mTermuxActivityRootView;

    /**
     * The space at the bottom of {@link @mTermuxActivityRootView} of the {@link TermuxActivity}.
     */
    View mTermuxActivityBottomSpaceView;

    /**
     * The terminal extra keys view.
     */
    ExtraKeysView mExtraKeysView;

    /**
     * The client for the {@link #mExtraKeysView}.
     */
    TermuxTerminalExtraKeys mTermuxTerminalExtraKeys;

    /**
     * The termux sessions list controller.
     */
    TermuxSessionsListViewController mTermuxSessionListViewController;

    /**
     * The {@link TermuxActivity} broadcast receiver for various things like terminal style configuration changes.
     */
    private final BroadcastReceiver mTermuxActivityBroadcastReceiver = new TermuxActivityBroadcastReceiver();

    /** The last message shown by this activity. Session hints can be dismissed on the next input. */
    Toast mLastToast;
    private boolean mIsSessionToast;

    /**
     * If between onStart() and onStop(). Note that only one session is in the foreground of the terminal view at the
     * time, so if the session causing a change is not in the foreground it should probably be treated as background.
     */
    private boolean mIsVisible;

    /**
     * Foreground/focus tracking for OSC 99 notification suppression: {@link #mIsResumed} and
     * {@link #mIsTopResumed} bridge the window between {@code onStart()}/{@code onResume()} and
     * {@link #onWindowFocusChanged(boolean)} while preserving split-screen unfocused detection.
     */
    private boolean mIsResumed;
    private boolean mIsTopResumed;
    private boolean mHasTopResumedState;
    private boolean mHasWindowFocus;

    /**
     * Whether {@link #mTermuxActivityBroadcastReceiver} is currently registered.
     */
    private boolean mIsBroadcastReceiverRegistered = false;

    /**
     * Pending {@link TERMUX_ACTIVITY#ACTION_RELOAD_STYLE} received while the activity was stopped,
     * applied once the activity returns to the foreground in {@link #onStart()}.
     */
    private boolean mPendingReloadStyle = false;
    private boolean mPendingReloadStyleRecreate = false;

    /**
     * If onResume() was called after onCreate().
     */
    private boolean mIsOnResumeAfterOnCreate = false;

    /**
     * If activity was restarted like due to call to {@link #recreate()} after receiving
     * {@link TERMUX_ACTIVITY#ACTION_RELOAD_STYLE}, system dark night mode was changed or activity
     * was killed by android.
     */
    private boolean mIsActivityRecreated = false;

    /**
     * The {@link TermuxActivity} is in an invalid state and must not be run.
     */
    private boolean mIsInvalidState;

    private int mNavBarHeight;

    private float mTerminalToolbarDefaultHeight;

    /**
     * The terminal foreground color used for the terminal toolbar text, or 0 if not set yet by
     * {@link #updateTerminalToolbarTextColor(int)}.
     */
    private int mTerminalToolbarTextColor;

    private boolean mHasDrawerColors;
    private int mLastDrawerBackgroundColor;
    private int mLastDrawerTextColor;

    private boolean mHasEdgeGestureExclusion;
    private int mLastEdgeExclusionRootWidth;
    @Nullable
    private int[] mLastEdgeExclusionBounds;


    private static final int CONTEXT_MENU_SELECT_URL_ID = 0;
    private static final int CONTEXT_MENU_SHARE_TRANSCRIPT_ID = 1;
    private static final int CONTEXT_MENU_SHARE_SELECTED_TEXT = 10;
    private static final int CONTEXT_MENU_AUTOFILL_USERNAME = 11;
    private static final int CONTEXT_MENU_AUTOFILL_PASSWORD = 2;
    private static final int CONTEXT_MENU_RESET_TERMINAL_ID = 3;
    private static final int CONTEXT_MENU_KILL_PROCESS_ID = 4;
    private static final int CONTEXT_MENU_STYLING_ID = 5;
    private static final int CONTEXT_MENU_TOGGLE_KEEP_SCREEN_ON = 6;
    private static final int CONTEXT_MENU_HELP_ID = 7;
    private static final int CONTEXT_MENU_SETTINGS_ID = 8;
    private static final int CONTEXT_MENU_REPORT_ID = 9;
    private static final int CONTEXT_MENU_PASTE_ID = 12;
    private static final int CONTEXT_MENU_COPY_COMMAND_OUTPUT_ID = 13;

    private static final String ARG_TERMINAL_TOOLBAR_TEXT_INPUT = "terminal_toolbar_text_input";
    private static final String ARG_ACTIVITY_RECREATED = "activity_recreated";

    private static final String LOG_TAG = "TermuxActivity";

    /**
     * The maximum total height of the system gesture exclusion rects that the system honours, in dp.
     * Rects that are taller than this are ignored as a whole, see
     * https://developer.android.com/develop/ui/views/touch-and-input/gestures/gesturenav
     */
    private static final int SYSTEM_GESTURE_EXCLUSION_MAX_HEIGHT_DP = 200;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        Logger.logDebug(LOG_TAG, "onCreate");
        mIsOnResumeAfterOnCreate = true;

        if (savedInstanceState != null)
            mIsActivityRecreated = savedInstanceState.getBoolean(ARG_ACTIVITY_RECREATED, false);

        // Delete ReportInfo serialized object files from cache older than 14 days
        ReportActivity.deleteReportInfoFilesOlderThanXDays(this, 14, false);

        // Load Termux app SharedProperties from disk
        mProperties = TermuxAppSharedProperties.getProperties();
        reloadProperties();

        setActivityTheme();

        super.onCreate(savedInstanceState);

        setContentView(R.layout.activity_termux);

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @SuppressLint("RtlHardcoded")
            @Override
            public void handleOnBackPressed() {
                DrawerLayout drawer = getDrawer();
                if (drawer != null && drawer.isDrawerOpen(Gravity.LEFT)) {
                    drawer.closeDrawers();
                } else {
                    finishActivityIfNotFinishing();
                }
            }
        });

        // Load termux shared preferences
        // This will also fail if TermuxConstants.TERMUX_PACKAGE_NAME does not equal applicationId
        mPreferences = TermuxAppSharedPreferences.build(this, true);
        if (mPreferences == null) {
            // An AlertDialog should have shown to kill the app, so we don't continue running activity code
            mIsInvalidState = true;
            return;
        }

        setMargins();

        mTermuxActivityRootView = findViewById(R.id.activity_termux_root_view);
        mTermuxActivityRootView.setActivity(this);
        mTermuxActivityBottomSpaceView = findViewById(R.id.activity_termux_bottom_space_view);
        mTermuxActivityRootView.setOnApplyWindowInsetsListener(new TermuxActivityRootView.WindowInsetsListener());

        setEdgeGestureExclusion();

        View content = findViewById(android.R.id.content);
        content.setOnApplyWindowInsetsListener((v, insets) -> {
            mNavBarHeight = insets.getSystemWindowInsetBottom();
            return insets;
        });

        if (mProperties.isUsingFullScreen()) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        }

        setTermuxTerminalViewAndClients();

        setTerminalToolbarView(savedInstanceState);

        setSettingsButtonView();

        setNewSessionButtonView();

        setToggleKeyboardView();

        registerForContextMenu(mTerminalView);

        FileReceiverActivity.updateFileReceiverActivityComponentsState(this);

        try {
            // Start the {@link TermuxService} and make it run regardless of who is bound to it
            Intent serviceIntent = new Intent(this, TermuxService.class);
            startService(serviceIntent);

            // Attempt to bind to the service, this will call the {@link #onServiceConnected(ComponentName, IBinder)}
            // callback if it succeeds.
            if (!bindService(serviceIntent, this, 0))
                throw new RuntimeException("bindService() failed");
        } catch (Exception e) {
            Logger.logStackTraceWithMessage(LOG_TAG,"TermuxActivity failed to start TermuxService", e);
            Logger.showToast(this,
                getString(e.getMessage() != null && e.getMessage().contains("app is in background") ?
                    R.string.error_termux_service_start_failed_bg : R.string.error_termux_service_start_failed_general),
                true);
            mIsInvalidState = true;
            return;
        }

        // Register for the full activity lifetime so broadcasts like termux-reload-settings sent
        // while Termux is in the background are queued and applied on return to foreground.
        registerTermuxActivityBroadcastReceiver();

        // Send the {@link TermuxConstants#BROADCAST_TERMUX_OPENED} broadcast to notify apps that Termux
        // app has been opened.
        TermuxUtils.sendTermuxOpenedBroadcast(this);
    }

    @Override
    public void onStart() {
        super.onStart();

        Logger.logDebug(LOG_TAG, "onStart");

        if (mIsInvalidState) return;

        mIsVisible = true;

        if (mTermuxTerminalSessionActivityClient != null)
            mTermuxTerminalSessionActivityClient.onStart();

        if (mTermuxTerminalViewClient != null)
            mTermuxTerminalViewClient.onStart();

        if (mPreferences.isTerminalMarginAdjustmentEnabled())
            addTermuxActivityRootViewGlobalLayoutListener();

        if (mPendingReloadStyle) {
            boolean recreate = mPendingReloadStyleRecreate;
            mPendingReloadStyle = false;
            mPendingReloadStyleRecreate = false;
            reloadActivityStyling(recreate);
        }
        updateTerminalNotificationWindowState();
    }

    @Override
    public void onResume() {
        super.onResume();

        Logger.logVerbose(LOG_TAG, "onResume");

        if (mIsInvalidState) return;

        mIsResumed = true;
        updateTerminalNotificationWindowState();

        if (mTermuxTerminalSessionActivityClient != null)
            mTermuxTerminalSessionActivityClient.onResume();

        if (mTermuxTerminalViewClient != null)
            mTermuxTerminalViewClient.onResume();

        // The edge gesture exclusion width may have been changed in the settings.
        updateEdgeGestureExclusion();

        // Check if a crash happened on last run of the app or if a plugin crashed and show a
        // notification with the crash details if it did
        TermuxCrashUtils.notifyAppCrashFromCrashLogFile(this, LOG_TAG);

        mIsOnResumeAfterOnCreate = false;
    }

    @Override
    protected void onPause() {
        super.onPause();

        Logger.logVerbose(LOG_TAG, "onPause");

        cancelExtraKeysActiveTouches();
        if (mIsInvalidState) return;

        mIsResumed = false;
        mIsTopResumed = false;
        mHasTopResumedState = false;
        if (ownsServiceSessionClient()) BellHandler.cancelPendingBell();
        updateTerminalNotificationWindowState();
    }

    @Override
    public void onTopResumedActivityChanged(boolean isTopResumedActivity) {
        super.onTopResumedActivityChanged(isTopResumedActivity);

        if (!isTopResumedActivity) cancelExtraKeysActiveTouches();
        if (mIsInvalidState) return;

        mHasTopResumedState = true;
        mIsTopResumed = isTopResumedActivity;
        if (!isTopResumedActivity && ownsServiceSessionClient()) BellHandler.cancelPendingBell();
        updateTerminalNotificationWindowState();
    }

    @Override
    protected void onStop() {
        super.onStop();

        Logger.logDebug(LOG_TAG, "onStop");

        cancelExtraKeysActiveTouches();
        if (mIsInvalidState) return;

        mIsVisible = false;
        mIsResumed = false;
        mIsTopResumed = false;
        mHasTopResumedState = false;
        mHasWindowFocus = false;
        dismissSessionToast();
        updateTerminalNotificationWindowState();

        if (mTermuxTerminalSessionActivityClient != null)
            mTermuxTerminalSessionActivityClient.onStop();

        if (mTermuxTerminalViewClient != null)
            mTermuxTerminalViewClient.onStop();

        removeTermuxActivityRootViewGlobalLayoutListener();

        getDrawer().closeDrawers();
    }

    @Override
    public void onDestroy() {
        super.onDestroy();

        Logger.logDebug(LOG_TAG, "onDestroy");

        unregisterTermuxActivityBroadcastReceiver();

        if (mIsInvalidState) return;

        if (mTermuxTerminalExtraKeys != null) {
            mTermuxTerminalExtraKeys.disarmKillSession();
        }

        if (mTermuxService != null) {
            // Do not leave service and session clients with references to activity, without
            // clobbering a newer TermuxActivity that connected before our deferred onDestroy().
            mTermuxService.unsetTermuxTerminalSessionClient(mTermuxTerminalSessionActivityClient);
            mTermuxService = null;
        }

        try {
            unbindService(this);
        } catch (Exception e) {
            // ignore.
        }
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle savedInstanceState) {
        Logger.logVerbose(LOG_TAG, "onSaveInstanceState");

        super.onSaveInstanceState(savedInstanceState);
        saveTerminalToolbarTextInput(savedInstanceState);
        savedInstanceState.putBoolean(ARG_ACTIVITY_RECREATED, true);
    }





    /**
     * Part of the {@link ServiceConnection} interface. The service is bound with
     * {@link #bindService(Intent, ServiceConnection, int)} in {@link #onCreate(Bundle)} which will cause a call to this
     * callback method.
     */
    @Override
    public void onServiceConnected(ComponentName componentName, IBinder service) {
        Logger.logDebug(LOG_TAG, "onServiceConnected");

        mTermuxService = ((TermuxService.LocalBinder) service).service;

        setTermuxSessionsListView();

        final Intent intent = getIntent();
        setIntent(null);

        if (handleTerminalNotificationIntent(intent)) {
            if (!isFinishing()) {
                mTermuxService.setTermuxTerminalSessionClient(mTermuxTerminalSessionActivityClient);
                updateTerminalNotificationWindowState();
            }
            return;
        }

        if (mTermuxService.isTermuxSessionsEmpty()) {
            if (mIsVisible) {
                TermuxInstaller.setupBootstrapIfNeeded(TermuxActivity.this, () -> {
                    if (mTermuxService == null) return; // Activity might have been destroyed.
                    try {
                        boolean launchFailsafe = false;
                        if (intent != null && intent.getExtras() != null) {
                            launchFailsafe = intent.getExtras().getBoolean(TERMUX_ACTIVITY.EXTRA_FAILSAFE_SESSION, false);
                        }
                        mTermuxTerminalSessionActivityClient.addNewSession(launchFailsafe, null);
                    } catch (WindowManager.BadTokenException e) {
                        // Activity finished - ignore.
                    }
                });
            } else {
                // The service connected while not in foreground - just bail out.
                finishActivityIfNotFinishing();
                return;
            }
        } else {
            // If termux was started from launcher "New session" shortcut and activity is recreated,
            // then the original intent will be re-delivered, resulting in a new session being re-added
            // each time.
            if (!mIsActivityRecreated && intent != null && Intent.ACTION_RUN.equals(intent.getAction())) {
                // Android 7.1 app shortcut from res/xml/shortcuts.xml.
                boolean isFailSafe = intent.getBooleanExtra(TERMUX_ACTIVITY.EXTRA_FAILSAFE_SESSION, false);
                mTermuxTerminalSessionActivityClient.addNewSession(isFailSafe, null);
            } else {
                mTermuxTerminalSessionActivityClient.setCurrentSession(mTermuxTerminalSessionActivityClient.getCurrentStoredSessionOrLast());
            }
        }

        // Update the {@link TerminalSession} and {@link TerminalEmulator} clients.
        mTermuxService.setTermuxTerminalSessionClient(mTermuxTerminalSessionActivityClient);
        updateTerminalNotificationWindowState();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (mTermuxService != null && handleTerminalNotificationIntent(intent)) setIntent(null);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        mHasWindowFocus = hasFocus;
        if (!hasFocus) {
            if (mTermuxTerminalViewClient != null) mTermuxTerminalViewClient.resetVirtualVolumeKeys();
            if (ownsServiceSessionClient()) BellHandler.cancelPendingBell();
        }
        updateTerminalNotificationWindowState();
    }

    private void cancelExtraKeysActiveTouches() {
        if (mExtraKeysView != null) mExtraKeysView.cancelActiveTouches();
    }

    private boolean ownsServiceSessionClient() {
        return mTermuxService == null || mTermuxService.getTermuxTerminalSessionClient() == mTermuxTerminalSessionActivityClient;
    }

    /** Publish only from the Activity that currently owns the service client. */
    public void updateTerminalNotificationWindowState() {
        if (mTermuxService == null || mTermuxService.getTerminalNotifications() == null
            || mTermuxService.getTermuxTerminalSessionClient() != mTermuxTerminalSessionActivityClient) return;
        TerminalSession session = getCurrentSession();
        boolean topResumed = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
            && (mHasTopResumedState || isInMultiWindowMode())
            ? mIsTopResumed : mIsResumed;
        boolean focused = mIsVisible && mIsResumed && (mHasWindowFocus || topResumed);
        mTermuxService.getTerminalNotifications().setWindowState(session == null ? null : session.mHandle,
            mIsVisible, focused);
    }

    /** A notification intent is consumed once, after the service is available. Never create a shell for it. */
    private boolean handleTerminalNotificationIntent(Intent intent) {
        if (!TerminalNotificationController.isActivation(intent)) return false;
        TerminalNotificationController notifications = mTermuxService.getTerminalNotifications();
        TerminalSession session = notifications == null ? null : notifications.activate(intent);
        if (session != null) {
            mTermuxTerminalSessionActivityClient.setCurrentSession(session);
            mTermuxTerminalSessionActivityClient.setCurrentStoredSession();
        } else {
            showToast(getString(R.string.terminal_notification_session_closed), true);
            if (mTermuxService.isTermuxSessionsEmpty()) {
                finishActivityIfNotFinishing();
            } else if (getCurrentSession() == null) {
                mTermuxTerminalSessionActivityClient.setCurrentSession(
                    mTermuxTerminalSessionActivityClient.getCurrentStoredSessionOrLast());
            }
        }
        return true;
    }

    @Override
    public void onServiceDisconnected(ComponentName name) {
        Logger.logDebug(LOG_TAG, "onServiceDisconnected");

        // Respect being stopped from the {@link TermuxService} notification action.
        finishActivityIfNotFinishing();
    }






    private void reloadProperties() {
        mProperties.loadTermuxPropertiesFromDisk();

        if (mTermuxTerminalViewClient != null)
            mTermuxTerminalViewClient.onReloadProperties();

        if (mTermuxTerminalExtraKeys != null)
            mTermuxTerminalExtraKeys.onReloadProperties();
    }



    private void setActivityTheme() {
        // Update NightMode.APP_NIGHT_MODE
        TermuxThemeUtils.setAppNightMode(mProperties.getNightMode());

        // Set activity night mode. If NightMode.SYSTEM is set, then android will automatically
        // trigger recreation of activity when uiMode/dark mode configuration is changed so that
        // day or night theme takes affect.
        AppCompatActivityUtils.setNightMode(this, NightMode.getAppNightMode().getName(), true);
    }

    private void setMargins() {
        RelativeLayout relativeLayout = findViewById(R.id.activity_termux_root_relative_layout);
        int marginHorizontal = mProperties.getTerminalMarginHorizontal();
        int marginVertical = mProperties.getTerminalMarginVertical();
        ViewUtils.setLayoutMarginsInDp(relativeLayout, marginHorizontal, marginVertical, marginHorizontal, marginVertical);
    }



    public void addTermuxActivityRootViewGlobalLayoutListener() {
        getTermuxActivityRootView().getViewTreeObserver().addOnGlobalLayoutListener(getTermuxActivityRootView());
    }

    public void removeTermuxActivityRootViewGlobalLayoutListener() {
        if (getTermuxActivityRootView() != null)
            getTermuxActivityRootView().getViewTreeObserver().removeOnGlobalLayoutListener(getTermuxActivityRootView());
    }



    private void setTermuxTerminalViewAndClients() {
        // Set termux terminal view and session clients
        mTermuxTerminalSessionActivityClient = new TermuxTerminalSessionActivityClient(this);
        mTermuxTerminalViewClient = new TermuxTerminalViewClient(this, mTermuxTerminalSessionActivityClient);

        // Set termux terminal view
        mTerminalView = findViewById(R.id.terminal_view);
        mTerminalView.setTerminalViewClient(mTermuxTerminalViewClient);

        if (mTermuxTerminalViewClient != null)
            mTermuxTerminalViewClient.onCreate();

        if (mTermuxTerminalSessionActivityClient != null)
            mTermuxTerminalSessionActivityClient.onCreate();
    }

    private void setTermuxSessionsListView() {
        ListView termuxSessionsListView = findViewById(R.id.terminal_sessions_list);
        mTermuxSessionListViewController = new TermuxSessionsListViewController(this, mTermuxService.getTermuxSessions());
        termuxSessionsListView.setAdapter(mTermuxSessionListViewController);
        termuxSessionsListView.setOnItemClickListener(mTermuxSessionListViewController);
        termuxSessionsListView.setOnItemLongClickListener(mTermuxSessionListViewController);
    }



    private void setTerminalToolbarView(Bundle savedInstanceState) {
        mTermuxTerminalExtraKeys = new TermuxTerminalExtraKeys(this, mTerminalView,
            mTermuxTerminalViewClient, mTermuxTerminalSessionActivityClient);

        final TerminalToolbarViewPager terminalToolbarViewPager = getTerminalToolbarViewPager();
        if (mPreferences.shouldShowTerminalToolbar()) terminalToolbarViewPager.setVisibility(View.VISIBLE);

        ViewGroup.LayoutParams layoutParams = terminalToolbarViewPager.getLayoutParams();
        mTerminalToolbarDefaultHeight = layoutParams.height;

        setTerminalToolbarHeight();

        String savedTextInput = null;
        if (savedInstanceState != null)
            savedTextInput = savedInstanceState.getString(ARG_TERMINAL_TOOLBAR_TEXT_INPUT);

        terminalToolbarViewPager.setAdapter(new TerminalToolbarViewPager.PageAdapter(this, savedTextInput));
        terminalToolbarViewPager.addOnPageChangeListener(new TerminalToolbarViewPager.OnPageChangeListener(this, terminalToolbarViewPager));
    }

    private void setTerminalToolbarHeight() {
        final TerminalToolbarViewPager terminalToolbarViewPager = getTerminalToolbarViewPager();
        if (terminalToolbarViewPager == null) return;

        ViewGroup.LayoutParams layoutParams = terminalToolbarViewPager.getLayoutParams();
        layoutParams.height = Math.round(mTerminalToolbarDefaultHeight *
            (mTermuxTerminalExtraKeys == null || mTermuxTerminalExtraKeys.getExtraKeysInfo() == null ? 0 : mTermuxTerminalExtraKeys.getExtraKeysInfo().getMatrix().length) *
            mProperties.getTerminalToolbarHeightScaleFactor());
        terminalToolbarViewPager.setLayoutParams(layoutParams);
    }

    public void toggleTerminalToolbar() {
        final TerminalToolbarViewPager terminalToolbarViewPager = getTerminalToolbarViewPager();
        if (terminalToolbarViewPager == null) return;

        final boolean showNow = mPreferences.toogleShowTerminalToolbar();
        Logger.showToast(this, (showNow ? getString(R.string.msg_enabling_terminal_toolbar) : getString(R.string.msg_disabling_terminal_toolbar)), true);
        terminalToolbarViewPager.setVisibility(showNow ? View.VISIBLE : View.GONE);
        if (terminalToolbarViewPager.getCurrentItem() == 1) {
            if (showNow) {
                focusTerminalToolbarTextInput(terminalToolbarViewPager);
            } else if (mTermuxTerminalViewClient != null) {
                // Hiding page 1 returns focus to the terminal view; re-apply soft-keyboard disable flags if configured.
                mTermuxTerminalViewClient.onTerminalViewSelected();
            }
        }
        updateEdgeGestureExclusion();
    }

    /** Switch between extra keys and the draft, revealing a hidden toolbar directly on the draft. */
    public boolean toggleTerminalToolbarTextInput() {
        TerminalToolbarViewPager pager = getTerminalToolbarViewPager();
        if (pager == null || pager.getAdapter() == null) return false;
        if (pager.getVisibility() == View.VISIBLE) {
            pager.setCurrentItem(pager.getCurrentItem() == 0 ? 1 : 0, true);
        } else {
            if (!mPreferences.shouldShowTerminalToolbar()) mPreferences.setShowTerminalToolbar(true);
            pager.setVisibility(View.VISIBLE);
            if (pager.getCurrentItem() != 1) {
                pager.setCurrentItem(1, false);
            } else {
                // No page change callback when revealing an already selected draft.
                focusTerminalToolbarTextInput(pager);
            }
            updateEdgeGestureExclusion();
        }
        return true;
    }

    private void focusTerminalToolbarTextInput(TerminalToolbarViewPager pager) {
        KeyboardUtils.clearDisableSoftKeyboardFlags(this);
        if (mTermuxTerminalViewClient != null) mTermuxTerminalViewClient.cancelPendingShowSoftKeyboard();
        View textInput = pager.findViewById(R.id.terminal_toolbar_text_input);
        if (textInput != null) textInput.requestFocus();
    }

    private void saveTerminalToolbarTextInput(Bundle savedInstanceState) {
        if (savedInstanceState == null) return;

        TerminalToolbarViewPager pager = getTerminalToolbarViewPager();
        String textInput;
        if (pager != null && pager.getAdapter() instanceof TerminalToolbarViewPager.PageAdapter) {
            textInput = ((TerminalToolbarViewPager.PageAdapter) pager.getAdapter()).snapshotDraft(pager);
        } else {
            EditText input = findViewById(R.id.terminal_toolbar_text_input);
            textInput = input != null ? input.getText().toString() : null;
        }
        if (textInput != null && !textInput.isEmpty())
            savedInstanceState.putString(ARG_TERMINAL_TOOLBAR_TEXT_INPUT, textInput);
    }



    private void setSettingsButtonView() {
        ImageButton settingsButton = findViewById(R.id.settings_button);
        settingsButton.setOnClickListener(v -> {
            ActivityUtils.startActivity(this, new Intent(this, SettingsActivity.class));
        });
    }

    private void setNewSessionButtonView() {
        View newSessionButton = findViewById(R.id.new_session_button);
        newSessionButton.setOnClickListener(v -> mTermuxTerminalSessionActivityClient.addNewSession(false, null));
        newSessionButton.setOnLongClickListener(v -> {
            TextInputDialogUtils.textInput(TermuxActivity.this, R.string.title_create_named_session, null,
                R.string.action_create_named_session_confirm, text -> mTermuxTerminalSessionActivityClient.addNewSession(false, text),
                R.string.action_new_session_failsafe, text -> mTermuxTerminalSessionActivityClient.addNewSession(true, text),
                -1, null, null);
            return true;
        });
    }

    private void setToggleKeyboardView() {
        findViewById(R.id.toggle_keyboard_button).setOnClickListener(v -> {
            mTermuxTerminalViewClient.onToggleSoftKeyboardRequest();
            getDrawer().closeDrawers();
        });

        findViewById(R.id.toggle_keyboard_button).setOnLongClickListener(v -> {
            toggleTerminalToolbar();
            return true;
        });
    }





    public void finishActivityIfNotFinishing() {
        // prevent duplicate calls to finish() if called from multiple places
        if (!TermuxActivity.this.isFinishing()) {
            finish();
        }
    }

    /** Show a toast and dismiss the last one if still visible. */
    public void showToast(String text, boolean longDuration) {
        showToast(text, longDuration, false);
    }

    public void showSessionToast(String text, boolean longDuration) {
        if (!isVisible() || mProperties.areTerminalSessionChangeToastsDisabled()) return;
        showToast(text, longDuration, true);
    }

    private void showToast(String text, boolean longDuration, boolean sessionToast) {
        if (text == null || text.isEmpty()) return;
        if (mLastToast != null) mLastToast.cancel();
        mIsSessionToast = sessionToast;
        mLastToast = Toast.makeText(TermuxActivity.this, text, longDuration ? Toast.LENGTH_LONG : Toast.LENGTH_SHORT);
        mLastToast.setGravity(Gravity.TOP, 0, 0);
        mLastToast.show();
    }

    private void dismissSessionToast() {
        if (!mIsSessionToast) return;
        if (mLastToast != null) mLastToast.cancel();
        mLastToast = null;
        mIsSessionToast = false;
    }

    // Only dismiss on a new input, not the key-up or touch-up that finishes the switch itself.
    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) dismissSessionToast();
        return super.dispatchTouchEvent(event);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            dismissSessionToast();
            View focus = getCurrentFocus();
            if (focus != null && focus.getId() == R.id.terminal_toolbar_text_input && isTerminalToolbarTextInputViewSelected()
                && mTermuxTerminalViewClient != null && mTermuxTerminalViewClient.onToolbarTextInputKeyDown(event)) {
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }



    @Override
    public void onCreateContextMenu(ContextMenu menu, View v, ContextMenuInfo menuInfo) {
        TerminalSession currentSession = getCurrentSession();
        if (currentSession == null) return;

        boolean autoFillEnabled = mTerminalView.isAutoFillEnabled();
        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        boolean canPaste = currentSession.hasChildProcess() && clipboard != null && clipboard.hasPrimaryClip();

        menu.add(Menu.NONE, CONTEXT_MENU_PASTE_ID, Menu.NONE, R.string.action_paste_text).setEnabled(canPaste);
        if (currentSession.getEmulator() != null && currentSession.getEmulator().getScreen().hasSemanticCommandOutput())
            menu.add(Menu.NONE, CONTEXT_MENU_COPY_COMMAND_OUTPUT_ID, Menu.NONE, R.string.action_copy_command_output);
        menu.add(Menu.NONE, CONTEXT_MENU_SELECT_URL_ID, Menu.NONE, R.string.action_select_url);
        menu.add(Menu.NONE, CONTEXT_MENU_SHARE_TRANSCRIPT_ID, Menu.NONE, R.string.action_share_transcript);
        if (!DataUtils.isNullOrEmpty(mTerminalView.getStoredSelectedText()))
            menu.add(Menu.NONE, CONTEXT_MENU_SHARE_SELECTED_TEXT, Menu.NONE, R.string.action_share_selected_text);
        if (autoFillEnabled)
            menu.add(Menu.NONE, CONTEXT_MENU_AUTOFILL_USERNAME, Menu.NONE, R.string.action_autofill_username);
        if (autoFillEnabled)
            menu.add(Menu.NONE, CONTEXT_MENU_AUTOFILL_PASSWORD, Menu.NONE, R.string.action_autofill_password);
        menu.add(Menu.NONE, CONTEXT_MENU_RESET_TERMINAL_ID, Menu.NONE, R.string.action_reset_terminal);
        menu.add(Menu.NONE, CONTEXT_MENU_KILL_PROCESS_ID, Menu.NONE, getResources().getString(R.string.action_kill_process, currentSession.getPid())).setEnabled(currentSession.hasChildProcess());
        menu.add(Menu.NONE, CONTEXT_MENU_STYLING_ID, Menu.NONE, R.string.action_style_terminal);
        menu.add(Menu.NONE, CONTEXT_MENU_TOGGLE_KEEP_SCREEN_ON, Menu.NONE, R.string.action_toggle_keep_screen_on).setCheckable(true).setChecked(mPreferences.shouldKeepScreenOn());
        menu.add(Menu.NONE, CONTEXT_MENU_HELP_ID, Menu.NONE, R.string.action_open_help);
        menu.add(Menu.NONE, CONTEXT_MENU_SETTINGS_ID, Menu.NONE, R.string.action_open_settings);
        menu.add(Menu.NONE, CONTEXT_MENU_REPORT_ID, Menu.NONE, R.string.action_report_issue);
    }

    /** Hook system menu to show context menu instead. */
    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        mTerminalView.showContextMenu();
        return false;
    }

    @Override
    public boolean onContextItemSelected(MenuItem item) {
        TerminalSession session = getCurrentSession();

        switch (item.getItemId()) {
            case CONTEXT_MENU_PASTE_ID:
                mTermuxTerminalViewClient.doPaste();
                return true;
            case CONTEXT_MENU_COPY_COMMAND_OUTPUT_ID:
                mTermuxTerminalViewClient.copyLastCommandOutput();
                return true;
            case CONTEXT_MENU_SELECT_URL_ID:
                mTermuxTerminalViewClient.showUrlSelection();
                return true;
            case CONTEXT_MENU_SHARE_TRANSCRIPT_ID:
                mTermuxTerminalViewClient.shareSessionTranscript();
                return true;
            case CONTEXT_MENU_SHARE_SELECTED_TEXT:
                mTermuxTerminalViewClient.shareSelectedText();
                return true;
            case CONTEXT_MENU_AUTOFILL_USERNAME:
                mTerminalView.requestAutoFillUsername();
                return true;
            case CONTEXT_MENU_AUTOFILL_PASSWORD:
                mTerminalView.requestAutoFillPassword();
                return true;
            case CONTEXT_MENU_RESET_TERMINAL_ID:
                onResetTerminalSession(session);
                return true;
            case CONTEXT_MENU_KILL_PROCESS_ID:
                showKillSessionDialog(session);
                return true;
            case CONTEXT_MENU_STYLING_ID:
                showStylingDialog();
                return true;
            case CONTEXT_MENU_TOGGLE_KEEP_SCREEN_ON:
                toggleKeepScreenOn();
                return true;
            case CONTEXT_MENU_HELP_ID:
                ActivityUtils.startActivity(this, new Intent(this, HelpActivity.class));
                return true;
            case CONTEXT_MENU_SETTINGS_ID:
                ActivityUtils.startActivity(this, new Intent(this, SettingsActivity.class));
                return true;
            case CONTEXT_MENU_REPORT_ID:
                mTermuxTerminalViewClient.reportIssueFromTranscript();
                return true;
            default:
                return super.onContextItemSelected(item);
        }
    }

    @Override
    public void onContextMenuClosed(Menu menu) {
        super.onContextMenuClosed(menu);
        // onContextMenuClosed() is triggered twice if back button is pressed to dismiss instead of tap for some reason
        mTerminalView.onContextMenuClosed(menu);
    }

    private void showKillSessionDialog(TerminalSession session) {
        if (session == null) return;

        final AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setIcon(android.R.drawable.ic_dialog_alert);
        b.setMessage(R.string.title_confirm_kill_process);
        b.setPositiveButton(android.R.string.yes, (dialog, id) -> {
            dialog.dismiss();
            session.finishIfRunning();
        });
        b.setNegativeButton(android.R.string.no, null);
        b.show();
    }

    private void onResetTerminalSession(TerminalSession session) {
        if (session != null) {
            session.reset();
            showToast(getResources().getString(R.string.msg_terminal_reset), true);
        }
    }

    private void showStylingDialog() {
        Intent stylingIntent = new Intent();
        stylingIntent.setClassName(TermuxConstants.TERMUX_STYLING_PACKAGE_NAME, TermuxConstants.TERMUX_STYLING_APP.TERMUX_STYLING_ACTIVITY_NAME);
        try {
            startActivity(stylingIntent);
        } catch (ActivityNotFoundException | IllegalArgumentException e) {
            // The startActivity() call is not documented to throw IllegalArgumentException.
            // However, crash reporting shows that it sometimes does, so catch it here.
            new AlertDialog.Builder(this).setMessage(getString(R.string.error_styling_not_installed))
                .setPositiveButton(R.string.action_styling_install,
                    (dialog, which) -> ActivityUtils.startActivity(this, new Intent(Intent.ACTION_VIEW, Uri.parse(TermuxConstants.TERMUX_STYLING_FDROID_PACKAGE_URL))))
                .setNegativeButton(android.R.string.cancel, null).show();
        }
    }
    private void toggleKeepScreenOn() {
        if (mTerminalView.getKeepScreenOn()) {
            mTerminalView.setKeepScreenOn(false);
            mPreferences.setKeepScreenOn(false);
        } else {
            mTerminalView.setKeepScreenOn(true);
            mPreferences.setKeepScreenOn(true);
        }
    }



    /**
     * For processes to access primary external storage (/sdcard, /storage/emulated/0, ~/storage/shared),
     * termux needs to be granted legacy WRITE_EXTERNAL_STORAGE or MANAGE_EXTERNAL_STORAGE permissions
     * if targeting targetSdkVersion 30 (android 11) and running on sdk 30 (android 11) and higher.
     */
    public void requestStoragePermission(boolean isPermissionCallback) {
        new Thread() {
            @Override
            public void run() {
                // Do not ask for permission again
                int requestCode = isPermissionCallback ? -1 : PermissionUtils.REQUEST_GRANT_STORAGE_PERMISSION;

                // If permission is granted, then also setup storage symlinks.
                if(PermissionUtils.checkAndRequestLegacyOrManageExternalStoragePermission(
                    TermuxActivity.this, requestCode, !isPermissionCallback)) {
                    if (isPermissionCallback)
                        Logger.logInfoAndShowToast(TermuxActivity.this, LOG_TAG,
                            getString(com.termux.shared.R.string.msg_storage_permission_granted_on_request));

                    TermuxInstaller.setupStorageSymlinks(TermuxActivity.this);
                } else {
                    if (isPermissionCallback)
                        Logger.logInfoAndShowToast(TermuxActivity.this, LOG_TAG,
                            getString(com.termux.shared.R.string.msg_storage_permission_not_granted_on_request));
                }
            }
        }.start();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        Logger.logVerbose(LOG_TAG, "onActivityResult: requestCode: " + requestCode + ", resultCode: "  + resultCode + ", data: "  + IntentUtils.getIntentString(data));
        if (requestCode == PermissionUtils.REQUEST_GRANT_STORAGE_PERMISSION) {
            requestStoragePermission(true);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        Logger.logVerbose(LOG_TAG, "onRequestPermissionsResult: requestCode: " + requestCode + ", permissions: "  + Arrays.toString(permissions) + ", grantResults: "  + Arrays.toString(grantResults));
        if (requestCode == PermissionUtils.REQUEST_GRANT_STORAGE_PERMISSION) {
            requestStoragePermission(true);
        }
    }



    public int getNavBarHeight() {
        return mNavBarHeight;
    }

    public TermuxActivityRootView getTermuxActivityRootView() {
        return mTermuxActivityRootView;
    }

    public View getTermuxActivityBottomSpaceView() {
        return mTermuxActivityBottomSpaceView;
    }

    public ExtraKeysView getExtraKeysView() {
        return mExtraKeysView;
    }

    public TermuxTerminalExtraKeys getTermuxTerminalExtraKeys() {
        return mTermuxTerminalExtraKeys;
    }

    public void setExtraKeysView(ExtraKeysView extraKeysView) {
        mExtraKeysView = extraKeysView;
    }

    /** Apply current toolbar styling properties and reload {@code extraKeysView}. */
    public void configureAndReloadExtraKeysView(@NonNull ExtraKeysView extraKeysView) {
        if (mProperties != null) {
            extraKeysView.setButtonTextAllCaps(mProperties.shouldExtraKeysTextBeAllCaps());
            extraKeysView.setSubLabelCornerSpread(mProperties.getExtraKeysCornerSpread());
        }
        if (mTerminalToolbarTextColor != 0) {
            extraKeysView.setButtonTextColor(mTerminalToolbarTextColor);
        }
        if (mTermuxTerminalExtraKeys != null) {
            extraKeysView.reload(mTermuxTerminalExtraKeys.getExtraKeysInfo(), mTerminalToolbarDefaultHeight);
        }
    }

    public DrawerLayout getDrawer() {
        return (DrawerLayout) findViewById(R.id.drawer_layout);
    }

    /**
     * Exclude the bottom 200dp band on both the left and right edges of the full-width root view
     * from system edge-back gestures. Since Android 10 caps gesture exclusion to 200dp vertically
     * per side, anchoring the rects to the visible content bottom on {@link #mTermuxActivityRootView}
     * avoids the horizontal margin gap around {@link DrawerLayout} and keeps the entire extra-keys
     * toolbar (plus the lower drawer drag zone) protected whether or not the soft keyboard is open.
     */
    private void setEdgeGestureExclusion() {
        if (mTermuxActivityRootView == null) return;

        // Recompute whenever the root view bounds or insets padding change (initial layout,
        // rotation, soft keyboard resize/padding, or margin changes).
        mTermuxActivityRootView.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) ->
            updateEdgeGestureExclusion());
        updateEdgeGestureExclusion();
    }

    /**
     * Computes left/right edge exclusion bounds {@code [leftEndX, rightStartX, topY, bottomY]} in
     * root-view coordinates, or {@code null} when exclusion should be cleared.
     */
    @Nullable
    static int[] computeEdgeGestureExclusionBounds(int rootWidth, int rootHeight,
                                                   int paddingTop, int paddingBottom,
                                                   int exclusionWidthPx, int exclusionMaxHeightPx) {
        if (rootWidth <= 0 || rootHeight <= 0 || exclusionWidthPx <= 0 || exclusionMaxHeightPx <= 0) {
            return null;
        }
        int clampedWidth = Math.min(rootWidth / 2, exclusionWidthPx);
        if (clampedWidth <= 0) {
            return null;
        }
        int contentBottom = Math.max(0, Math.min(rootHeight, rootHeight - Math.max(0, paddingBottom)));
        int contentTop = Math.max(0, Math.min(contentBottom, paddingTop));
        int exclusionTop = Math.max(contentTop, contentBottom - exclusionMaxHeightPx);
        if (contentBottom <= exclusionTop) {
            return null;
        }
        return new int[]{clampedWidth, rootWidth - clampedWidth, exclusionTop, contentBottom};
    }

    /**
     * Exclude the configured width of the bottom 200dp along both screen edges from system back
     * gestures. Also called on resume and reload so preference or layout changes apply immediately.
     */
    private void updateEdgeGestureExclusion() {
        if (mPreferences == null || mTermuxActivityRootView == null) return;

        final float density = getResources().getDisplayMetrics().density;
        final int exclusionWidthPx = (int) (mPreferences.getDrawerGestureExclusionWidth() * density);
        final int exclusionMaxHeightPx = (int) (SYSTEM_GESTURE_EXCLUSION_MAX_HEIGHT_DP * density);
        final int rootWidth = mTermuxActivityRootView.getWidth();

        int[] bounds = computeEdgeGestureExclusionBounds(
            rootWidth,
            mTermuxActivityRootView.getHeight(),
            mTermuxActivityRootView.getPaddingTop(),
            mTermuxActivityRootView.getPaddingBottom(),
            exclusionWidthPx,
            exclusionMaxHeightPx);

        if (mHasEdgeGestureExclusion
            && mLastEdgeExclusionRootWidth == rootWidth
            && Arrays.equals(mLastEdgeExclusionBounds, bounds)) {
            return;
        }
        mHasEdgeGestureExclusion = true;
        mLastEdgeExclusionRootWidth = rootWidth;
        mLastEdgeExclusionBounds = bounds;

        if (bounds == null) {
            ViewCompat.setSystemGestureExclusionRects(mTermuxActivityRootView, Collections.emptyList());
            return;
        }

        ViewCompat.setSystemGestureExclusionRects(mTermuxActivityRootView, Arrays.asList(
            new Rect(0, bounds[2], bounds[0], bounds[3]),
            new Rect(bounds[1], bounds[2], rootWidth, bounds[3])));
    }


    public TerminalToolbarViewPager getTerminalToolbarViewPager() {
        return findViewById(R.id.terminal_toolbar_view_pager);
    }

    public float getTerminalToolbarDefaultHeight() {
        return mTerminalToolbarDefaultHeight;
    }

    public int getTerminalToolbarTextColor() {
        return mTerminalToolbarTextColor;
    }

    /**
     * Use the terminal foreground color for the extra keys and text input of the terminal toolbar,
     * so that they stay readable with light terminal color schemes. The toolbar background is
     * transparent and shows the terminal background color set on the window decor view.
     */
    public void updateTerminalToolbarTextColor(int textColor) {
        if (mTerminalToolbarTextColor == textColor) return;
        mTerminalToolbarTextColor = textColor;

        if (mExtraKeysView != null) {
            mExtraKeysView.updateButtonTextColorInPlace(textColor);
        }

        EditText textInput = findViewById(R.id.terminal_toolbar_text_input);
        if (textInput != null)
            textInput.setTextColor(textColor);
    }

    /**
     * Use the terminal background and foreground colors for the session drawer, so that it matches
     * the terminal color scheme instead of the app day/night theme. The rows of the session list are
     * transparent, so that the terminal background color shows through everywhere in the drawer.
     */
    public void updateTerminalDrawerColors(int backgroundColor, int textColor) {
        if (mHasDrawerColors && mLastDrawerBackgroundColor == backgroundColor && mLastDrawerTextColor == textColor) {
            return;
        }
        mHasDrawerColors = true;
        mLastDrawerBackgroundColor = backgroundColor;
        mLastDrawerTextColor = textColor;

        View drawer = findViewById(R.id.left_drawer);
        if (drawer != null) drawer.setBackgroundColor(backgroundColor);

        ImageButton settingsButton = findViewById(R.id.settings_button);
        if (settingsButton != null)
            settingsButton.setImageTintList(ColorStateList.valueOf(textColor));

        Button toggleKeyboardButton = findViewById(R.id.toggle_keyboard_button);
        if (toggleKeyboardButton != null)
            toggleKeyboardButton.setTextColor(textColor);

        Button newSessionButton = findViewById(R.id.new_session_button);
        if (newSessionButton != null)
            newSessionButton.setTextColor(textColor);

        if (mTermuxSessionListViewController != null)
            mTermuxSessionListViewController.setTextColor(textColor);
    }

    public boolean isTerminalViewSelected() {
        TerminalToolbarViewPager pager = getTerminalToolbarViewPager();
        return pager == null || pager.getVisibility() != View.VISIBLE || pager.getCurrentItem() == 0;
    }

    public boolean isTerminalToolbarTextInputViewSelected() {
        TerminalToolbarViewPager pager = getTerminalToolbarViewPager();
        return pager != null && pager.getVisibility() == View.VISIBLE && pager.getCurrentItem() == 1;
    }


    public void termuxSessionListNotifyUpdated() {
        if (mTermuxSessionListViewController != null)
            mTermuxSessionListViewController.notifyDataSetChanged();
    }

    public void onSessionTitleChanged() {
        if (mTermuxSessionListViewController != null)
            mTermuxSessionListViewController.onTitleChanged();
    }

    public boolean isVisible() {
        return mIsVisible;
    }

    public boolean isOnResumeAfterOnCreate() {
        return mIsOnResumeAfterOnCreate;
    }

    public boolean isActivityRecreated() {
        return mIsActivityRecreated;
    }



    public TermuxService getTermuxService() {
        return mTermuxService;
    }

    public TerminalView getTerminalView() {
        return mTerminalView;
    }

    public TermuxTerminalViewClient getTermuxTerminalViewClient() {
        return mTermuxTerminalViewClient;
    }

    public TermuxTerminalSessionActivityClient getTermuxTerminalSessionClient() {
        return mTermuxTerminalSessionActivityClient;
    }

    @Nullable
    public TerminalSession getCurrentSession() {
        if (mTerminalView != null)
            return mTerminalView.getCurrentSession();
        else
            return null;
    }

    public TermuxAppSharedPreferences getPreferences() {
        return mPreferences;
    }

    public TermuxAppSharedProperties getProperties() {
        return mProperties;
    }




    public static void updateTermuxActivityStyling(Context context, boolean recreateActivity) {
        // Make sure that terminal styling is always applied.
        Intent stylingIntent = new Intent(TERMUX_ACTIVITY.ACTION_RELOAD_STYLE);
        stylingIntent.setPackage(context.getPackageName());
        stylingIntent.putExtra(TERMUX_ACTIVITY.EXTRA_RECREATE_ACTIVITY, recreateActivity);
        context.sendBroadcast(stylingIntent);
    }

    private void registerTermuxActivityBroadcastReceiver() {
        if (mIsBroadcastReceiverRegistered) return;

        IntentFilter intentFilter = new IntentFilter();
        intentFilter.addAction(TERMUX_ACTIVITY.ACTION_NOTIFY_APP_CRASH);
        intentFilter.addAction(TERMUX_ACTIVITY.ACTION_RELOAD_STYLE);
        intentFilter.addAction(TERMUX_ACTIVITY.ACTION_REQUEST_PERMISSIONS);

        ContextCompat.registerReceiver(this, mTermuxActivityBroadcastReceiver, intentFilter, ContextCompat.RECEIVER_EXPORTED);
        mIsBroadcastReceiverRegistered = true;
    }

    private void unregisterTermuxActivityBroadcastReceiver() {
        if (!mIsBroadcastReceiverRegistered) return;

        unregisterReceiver(mTermuxActivityBroadcastReceiver);
        mIsBroadcastReceiverRegistered = false;
    }

    private void fixTermuxActivityBroadcastReceiverIntent(Intent intent) {
        if (intent == null) return;

        String extraReloadStyle = intent.getStringExtra(TERMUX_ACTIVITY.EXTRA_RELOAD_STYLE);
        if ("storage".equals(extraReloadStyle)) {
            intent.removeExtra(TERMUX_ACTIVITY.EXTRA_RELOAD_STYLE);
            intent.setAction(TERMUX_ACTIVITY.ACTION_REQUEST_PERMISSIONS);
        }
    }

    class TermuxActivityBroadcastReceiver extends BroadcastReceiver {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;

            fixTermuxActivityBroadcastReceiverIntent(intent);
            String action = intent.getAction();
            if (action == null) return;

            if (TERMUX_ACTIVITY.ACTION_RELOAD_STYLE.equals(action)) {
                boolean recreate = intent.getBooleanExtra(TERMUX_ACTIVITY.EXTRA_RECREATE_ACTIVITY, true);
                Logger.logDebug(LOG_TAG, "Received intent to reload styling (visible=" + mIsVisible + ", recreate=" + recreate + ")");
                if (mIsVisible) {
                    reloadActivityStyling(recreate);
                } else {
                    mPendingReloadStyle = true;
                    mPendingReloadStyleRecreate |= recreate;
                }
                return;
            }

            if (mIsVisible) {
                switch (action) {
                    case TERMUX_ACTIVITY.ACTION_NOTIFY_APP_CRASH:
                        Logger.logDebug(LOG_TAG, "Received intent to notify app crash");
                        TermuxCrashUtils.notifyAppCrashFromCrashLogFile(context, LOG_TAG);
                        return;
                    case TERMUX_ACTIVITY.ACTION_REQUEST_PERMISSIONS:
                        Logger.logDebug(LOG_TAG, "Received intent to request storage permissions");
                        requestStoragePermission(false);
                        return;
                    default:
                }
            }
        }
    }

    private void reloadActivityStyling(boolean recreateActivity) {
        if (mProperties != null) {
            reloadProperties();

            // Update NightMode.APP_NIGHT_MODE
            TermuxThemeUtils.setAppNightMode(mProperties.getNightMode());
        }

        setMargins();
        setTerminalToolbarHeight();

        if (mExtraKeysView != null) {
            configureAndReloadExtraKeysView(mExtraKeysView);
            mExtraKeysView.requestLayout();
        }

        updateEdgeGestureExclusion();

        FileReceiverActivity.updateFileReceiverActivityComponentsState(this);

        if (mTermuxTerminalSessionActivityClient != null)
            mTermuxTerminalSessionActivityClient.onReloadActivityStyling();

        if (mTermuxTerminalViewClient != null)
            mTermuxTerminalViewClient.onReloadActivityStyling();

        // To change the activity and drawer theme, activity needs to be recreated.
        // It will destroy the activity, including all stored variables and views, and onCreate()
        // will be called again. Extra keys input text, terminal sessions and transcripts will be preserved.
        if (recreateActivity) {
            Logger.logDebug(LOG_TAG, "Recreating activity");
            TermuxActivity.this.recreate();
        }
    }



    public static void startTermuxActivity(@NonNull final Context context) {
        ActivityUtils.startActivity(context, newInstance(context));
    }

    public static Intent newInstance(@NonNull final Context context) {
        Intent intent = new Intent(context, TermuxActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return intent;
    }

}
