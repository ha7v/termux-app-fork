package com.termux.app.terminal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.graphics.Color;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.EditText;

import androidx.drawerlayout.widget.DrawerLayout;

import com.termux.R;
import com.termux.app.TermuxActivity;
import com.termux.app.terminal.io.TerminalToolbarViewPager;
import com.termux.app.terminal.io.TermuxTerminalExtraKeys;
import com.termux.shared.settings.properties.SharedProperties;
import com.termux.shared.termux.extrakeys.ExtraKeysConstants;
import com.termux.shared.termux.extrakeys.ExtraKeysInfo;
import com.termux.shared.termux.extrakeys.ExtraKeysView;
import com.termux.shared.termux.extrakeys.SpecialButton;
import com.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences;
import com.termux.shared.termux.settings.preferences.TermuxPreferenceConstants.TERMUX_APP;
import com.termux.shared.termux.settings.properties.TermuxAppSharedProperties;
import com.termux.shared.termux.settings.properties.TermuxPropertyConstants;
import com.termux.shared.termux.terminal.TermuxTerminalSessionClientBase;
import com.termux.shared.view.KeyboardUtils;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalViewTestSession;
import com.termux.view.TerminalView;
import com.termux.view.textselection.TextSelectionCursorController;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.util.ReflectionHelpers;

import java.io.File;
import java.io.FileWriter;
import java.util.ArrayList;
import java.util.List;

/**
 * End-to-end tests for unified custom shortcut dispatch, sticky ExtraKeys modifier zero-side-effect
 * peeking/consuming, {@code disable-hardware-keyboard-shortcuts} orthogonality, selection-copy
 * priority, property hot-reload, and toolbar extra-key session actions.
 */
@RunWith(RobolectricTestRunner.class)
@Config(
    application = Application.class,
    sdk = 28,
    shadows = UnifiedShortcutDispatchTest.TestPropertiesShadow.class,
    instrumentedPackages = "com.termux.shared.settings.properties"
)
public class UnifiedShortcutDispatchTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Implements(SharedProperties.class)
    public static class TestPropertiesShadow {
        static File file;

        @Implementation
        protected static File getPropertiesFileFromList(List<String> paths, String tag) {
            return file;
        }
    }

    private static final class RecordingSessionClient extends TermuxTerminalSessionActivityClient {
        final List<String> events = new ArrayList<>();

        RecordingSessionClient(TermuxActivity activity) {
            super(activity);
        }

        @Override
        public void addNewSession(boolean isFailSafe, String sessionName) {
            events.add("create");
        }

        @Override
        public void switchToSession(boolean forward) {
            events.add(forward ? "next" : "prev");
        }

        @Override
        public void switchToSession(int index) {
            events.add("switch:" + index);
        }

        @Override
        public void renameSession(TerminalSession sessionToRename) {
            events.add("rename");
        }

        @Override
        public void onPasteTextFromClipboard(TerminalSession session) {
            events.add("paste");
        }

        @Override
        public void removeFinishedSession(TerminalSession finishedSession) {
            events.add("remove-finished");
        }
    }

    private static final class RecordingViewClient extends TermuxTerminalViewClient {
        final List<String> actions = new ArrayList<>();
        boolean forceSelectingText;
        int copySelectionCount;
        int cancelledKeyboardShows;

        RecordingViewClient(TermuxActivity activity, TermuxTerminalSessionActivityClient sessionClient) {
            super(activity, sessionClient);
        }

        @Override
        public void cancelPendingShowSoftKeyboard() {
            cancelledKeyboardShows++;
            super.cancelPendingShowSoftKeyboard();
        }

        @Override
        public void onToggleSoftKeyboardRequest() {
            actions.add("toggle-keyboard");
        }

        @Override
        public void showUrlSelection() {
            actions.add("select-url");
        }

        @Override
        public void copyLastCommandOutput() {
            actions.add("copy-last-output");
        }

        @Override
        public void changeFontSize(boolean increase) {
            actions.add(increase ? "font+" : "font-");
        }

        @Override
        public boolean onKeyDownWhileSelectingText(int keyCode, KeyEvent e) {
            return super.onKeyDownWhileSelectingText(keyCode, e);
        }
    }

    private File propsFile;
    private TermuxActivity activity;
    private TermuxAppSharedProperties properties;
    private TerminalView terminalView;
    private ExtraKeysView extraKeysView;
    private RecordingSessionClient sessionClient;
    private RecordingViewClient viewClient;
    private TerminalSession session;
    private DrawerLayout drawerLayout;
    private boolean drawerOpen;

    @Before
    public void setUp() throws Exception {
        propsFile = folder.newFile("termux.properties");
        TestPropertiesShadow.file = propsFile;
        Application app = RuntimeEnvironment.getApplication();
        TermuxAppSharedProperties.init(app);
        properties = TermuxAppSharedProperties.getProperties();

        activity = Robolectric.buildActivity(TermuxActivity.class).get();
        TermuxAppSharedPreferences prefs = TermuxAppSharedPreferences.build(app);
        assertNotNull(prefs);
        prefs.setCtrlVPasteMode(TERMUX_APP.VALUE_CTRL_V_PASTE_ALWAYS);

        terminalView = new TerminalView(activity, null);
        terminalView.setFocusable(true);
        terminalView.setFocusableInTouchMode(true);
        terminalView.setTextSize(20);
        ReflectionHelpers.setField(terminalView.mRenderer, "mFontLineSpacing", 20);
        ReflectionHelpers.setField(terminalView.mRenderer, "mFontLineSpacingAndAscent", 4);
        ReflectionHelpers.setField(terminalView.mRenderer, "mFontWidth", 10f);

        extraKeysView = new ExtraKeysView(activity, null);
        extraKeysView.setButtonColors(Color.WHITE, Color.CYAN, Color.BLACK, Color.DKGRAY);
        extraKeysView.reload(
            new ExtraKeysInfo("[[\"CTRL\",\"ALT\",\"SHIFT\",\"NEXT_SESSION\",\"PREV_SESSION\",\"RENAME_SESSION\"]]",
                "default", ExtraKeysConstants.CONTROL_CHARS_ALIASES),
            40f);

        drawerOpen = false;
        drawerLayout = new DrawerLayout(activity) {
            @Override
            public boolean isDrawerOpen(int drawerGravity) {
                return drawerOpen;
            }

            @Override
            public void openDrawer(int gravity) {
                drawerOpen = true;
            }

            @Override
            public void closeDrawer(int gravity) {
                drawerOpen = false;
            }

            @Override
            public void closeDrawers() {
                drawerOpen = false;
            }
        };
        drawerLayout.setId(R.id.drawer_layout);
        drawerLayout.addView(terminalView);
        activity.setContentView(drawerLayout);

        sessionClient = new RecordingSessionClient(activity);
        viewClient = new RecordingViewClient(activity, sessionClient);
        terminalView.setTerminalViewClient(viewClient);

        TermuxTerminalSessionClientBase baseClient = new TermuxTerminalSessionClientBase();
        session = new TerminalSession("/unused", "/", new String[0], new String[0], 100, baseClient);
        ReflectionHelpers.setField(session, "mShellPid", 424242);
        ReflectionHelpers.setField(session, "mEmulator", new TerminalEmulator(session, 40, 10, 10, 20, 100, baseClient));
        terminalView.attachSession(session);
        terminalView.mEmulator = session.getEmulator();

        ReflectionHelpers.setField(activity, "mProperties", properties);
        ReflectionHelpers.setField(activity, "mPreferences", prefs);
        ReflectionHelpers.setField(activity, "mTerminalView", terminalView);
        ReflectionHelpers.setField(activity, "mExtraKeysView", extraKeysView);
        ReflectionHelpers.setField(activity, "mTermuxTerminalViewClient", viewClient);
        ReflectionHelpers.setField(activity, "mTermuxTerminalSessionActivityClient", sessionClient);
    }

    @After
    public void tearDown() {
        TestPropertiesShadow.file = null;
    }

    private void applyProperties(String content) throws Exception {
        try (FileWriter fw = new FileWriter(propsFile, false)) {
            fw.write(content);
        }
        properties.loadTermuxPropertiesFromDisk();
        viewClient.onReloadProperties();
    }

    private static KeyEvent keyDown(int keyCode, int metaState) {
        return new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, keyCode, 0, metaState);
    }

    private void latchExtraKey(SpecialButton button) {
        extraKeysView.getSpecialButtons().get(button).setIsActive(true);
    }

    private boolean isExtraKeyActive(SpecialButton button) {
        Boolean state = extraKeysView.readSpecialButton(button, false);
        return Boolean.TRUE.equals(state);
    }

    @Test
    public void exactModifierIsolationPreventsMisfireOnExtraModifiers() throws Exception {
        applyProperties("shortcut.create-session = ctrl+n\n");

        // Exact Ctrl+N hits custom create-session.
        assertTrue(viewClient.onKeyDown(KeyEvent.KEYCODE_N,
            keyDown(KeyEvent.KEYCODE_N, KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON), session));
        assertEquals(1, sessionClient.events.size());
        assertEquals("create", sessionClient.events.get(0));
        sessionClient.events.clear();

        // Ctrl+Shift+N must NOT trigger ctrl+n.
        assertFalse(viewClient.onKeyDown(KeyEvent.KEYCODE_N,
            keyDown(KeyEvent.KEYCODE_N, KeyEvent.META_CTRL_ON | KeyEvent.META_SHIFT_ON), session));
        assertTrue(sessionClient.events.isEmpty());

        // Ctrl+Alt+N must NOT trigger custom ctrl+n; it falls back to built-in Ctrl+Alt+N (next session).
        assertTrue(viewClient.onKeyDown(KeyEvent.KEYCODE_N,
            keyDown(KeyEvent.KEYCODE_N, KeyEvent.META_CTRL_ON | KeyEvent.META_ALT_ON), session));
        assertEquals(1, sessionClient.events.size());
        assertEquals("next", sessionClient.events.get(0));
    }

    @Test
    public void stickyExtraKeysCtrlPreservedOnMissAndConsumedOnlyOnMatch() throws Exception {
        applyProperties("shortcut.create-session = ctrl+t\n");

        // Latch CTRL, press an unbound key 'X': must return false and NOT clear the latch!
        latchExtraKey(SpecialButton.CTRL);
        assertTrue(isExtraKeyActive(SpecialButton.CTRL));
        assertFalse(viewClient.onKeyDown(KeyEvent.KEYCODE_X, keyDown(KeyEvent.KEYCODE_X, 0), session));
        assertTrue("Sticky CTRL latch must remain intact when no shortcut matched", isExtraKeyActive(SpecialButton.CTRL));
        assertTrue(sessionClient.events.isEmpty());

        // Now press bound key 'T' with the still-active sticky CTRL: must match and clear latch!
        assertTrue(viewClient.onKeyDown(KeyEvent.KEYCODE_T, keyDown(KeyEvent.KEYCODE_T, 0), session));
        assertEquals(1, sessionClient.events.size());
        assertEquals("create", sessionClient.events.get(0));
        assertFalse("Sticky CTRL latch must be cleared after matching a shortcut", isExtraKeyActive(SpecialButton.CTRL));

        // Unbound arrow key with sticky CTRL passes through TerminalView.onKeyDown cleanly and
        // TerminalView itself consumes the latch (proving zero side-effect interference).
        latchExtraKey(SpecialButton.CTRL);
        assertTrue(terminalView.onKeyDown(KeyEvent.KEYCODE_DPAD_LEFT, keyDown(KeyEvent.KEYCODE_DPAD_LEFT, 0)));
        assertFalse("TerminalView should have consumed the untouched CTRL latch", isExtraKeyActive(SpecialButton.CTRL));
    }

    @Test
    public void disableHardwareKeyboardShortcutsGatesBuiltInsButAllowsCustomShortcuts() throws Exception {
        applyProperties(
            "disable-hardware-keyboard-shortcuts = true\n" +
            "shortcut.create-session = ctrl+shift+t\n" +
            "shortcut.switch-session-3 = alt+3\n" +
            "shortcut.rename-session = f5\n" +
            "shortcut.next-session = ctrl+j\n"
        );

        // Built-in Ctrl+Alt+C, Ctrl+Alt+N, Ctrl+Shift+V are all blocked when disabled.
        assertFalse(viewClient.onKeyDown(KeyEvent.KEYCODE_C,
            keyDown(KeyEvent.KEYCODE_C, KeyEvent.META_CTRL_ON | KeyEvent.META_ALT_ON), session));
        assertFalse(viewClient.onKeyDown(KeyEvent.KEYCODE_N,
            keyDown(KeyEvent.KEYCODE_N, KeyEvent.META_CTRL_ON | KeyEvent.META_ALT_ON), session));
        assertFalse(viewClient.onKeyDown(KeyEvent.KEYCODE_V,
            keyDown(KeyEvent.KEYCODE_V, KeyEvent.META_CTRL_ON | KeyEvent.META_SHIFT_ON), session));
        assertTrue(sessionClient.events.isEmpty());

        // Explicit user shortcuts work across both hardware onKeyDown and soft/extra-keys onCodePoint!
        assertTrue(viewClient.onKeyDown(KeyEvent.KEYCODE_T,
            keyDown(KeyEvent.KEYCODE_T, KeyEvent.META_CTRL_ON | KeyEvent.META_SHIFT_ON), session));
        assertTrue(viewClient.onKeyDown(KeyEvent.KEYCODE_3,
            keyDown(KeyEvent.KEYCODE_3, KeyEvent.META_ALT_ON), session));
        assertTrue(viewClient.onKeyDown(KeyEvent.KEYCODE_F5, keyDown(KeyEvent.KEYCODE_F5, 0), session));
        assertTrue(viewClient.onCodePoint('j', true, false, false, session));

        assertEquals(4, sessionClient.events.size());
        assertEquals("create", sessionClient.events.get(0));
        assertEquals("switch:2", sessionClient.events.get(1));
        assertEquals("rename", sessionClient.events.get(2));
        assertEquals("next", sessionClient.events.get(3));
    }

    @Test
    public void leavingTouchModeBeforeHardwareCtrlCCopiesHoldSelectionWithoutSendingSigint() {
        List<String> copies = new ArrayList<>();
        session.updateTerminalSessionClient(new TermuxTerminalSessionClientBase() {
            @Override public void onCopyTextToClipboard(TerminalSession session, String text) {
                copies.add(text);
            }
        });
        byte[] content = "hello selection".getBytes();
        session.getEmulator().append(content, content.length);
        MotionEvent down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 15, 10, 0);
        MotionEvent up = MotionEvent.obtain(0, 500, MotionEvent.ACTION_UP, 15, 10, 0);
        try {
            terminalView.onTouchEvent(down);
            // This fixture has no attached window to service View.postDelayed.
            Object touchController = ReflectionHelpers.getField(terminalView, "mTouchController");
            Runnable hold = ReflectionHelpers.getField(touchController, "mHoldStage1Runnable");
            hold.run();
            terminalView.onTouchEvent(up);
        } finally {
            down.recycle();
            up.recycle();
        }
        assertEquals("hello", terminalView.getSelectedText());
        TextSelectionCursorController controller = ReflectionHelpers.getField(terminalView, "mTextSelectionCursorController");
        controller.onTouchModeChanged(false);
        int ctrl = KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON;
        terminalView.onKeyDown(KeyEvent.KEYCODE_CTRL_LEFT, keyDown(KeyEvent.KEYCODE_CTRL_LEFT, ctrl));
        assertTrue(terminalView.isSelectingText());
        assertTrue(terminalView.onKeyDown(KeyEvent.KEYCODE_C, keyDown(KeyEvent.KEYCODE_C, ctrl)));
        assertEquals(1, copies.size());
        assertEquals("hello", copies.get(0));
        assertFalse(terminalView.isSelectingText());
        assertEquals("", TerminalViewTestSession.drain(session));
    }

    @Test
    public void virtualCtrlCCopiesBeforeCompositionFlushAndLeavesTheWordPending() throws Exception {
        applyProperties("volume-keys = virtual\n");
        List<String> copies = new ArrayList<>();
        session.updateTerminalSessionClient(new TermuxTerminalSessionClientBase() {
            @Override public void onCopyTextToClipboard(TerminalSession session, String text) {
                copies.add(text);
            }
        });
        byte[] content = "hello selection".getBytes();
        session.getEmulator().append(content, content.length);
        InputConnection connection = terminalView.onCreateInputConnection(new EditorInfo());
        assertTrue(connection.setComposingText("ni", 1));
        MotionEvent down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 15, 10, 0);
        terminalView.startTextSelectionMode(down);
        down.recycle();
        assertEquals("hello", terminalView.getSelectedText());

        int volume = KeyEvent.KEYCODE_VOLUME_DOWN;
        assertTrue(terminalView.onKeyDown(volume, keyDown(volume, 0)));
        assertTrue(terminalView.isSelectingText());
        assertTrue(terminalView.onKeyDown(KeyEvent.KEYCODE_C, keyDown(KeyEvent.KEYCODE_C, 0)));
        assertTrue(terminalView.onKeyUp(volume, new KeyEvent(KeyEvent.ACTION_UP, volume)));
        assertEquals(1, copies.size());
        assertEquals("hello", copies.get(0));
        assertFalse(terminalView.isSelectingText());
        assertEquals("", TerminalViewTestSession.drain(session));
        assertTrue(connection.finishComposingText());
        assertEquals("ni", TerminalViewTestSession.drain(session));

        applyProperties("volume-keys = volume\n");
        assertFalse(viewClient.isVirtualModifierKey(volume, keyDown(volume, 0)));
        assertFalse(viewClient.isVirtualModifierKey(KeyEvent.KEYCODE_VOLUME_UP, keyDown(KeyEvent.KEYCODE_VOLUME_UP, 0)));
    }

    @Test
    public void selectionCopyTakesPriorityOverCustomCtrlCBinding() throws Exception {
        applyProperties(
            "disable-hardware-keyboard-shortcuts = true\n" +
            "shortcut.create-session = ctrl+c\n"
        );

        // Put text on screen and enter text selection mode.
        byte[] content = "hello selection\r\n".getBytes();
        session.getEmulator().append(content, content.length);
        terminalView.startTextSelectionMode(
            android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_DOWN, 10f, 10f, 0));
        assertTrue(terminalView.isSelectingText());

        // Hardware Ctrl+C while selecting must copy selection, NOT trigger custom create-session.
        assertTrue(terminalView.onKeyDown(KeyEvent.KEYCODE_C,
            keyDown(KeyEvent.KEYCODE_C, KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON)));
        assertTrue("Custom shortcut must not fire when selection copy handles Ctrl+C", sessionClient.events.isEmpty());
        assertFalse("Selection should finish after copy", terminalView.isSelectingText());

        // Also verify onCodePoint path when selecting text.
        terminalView.startTextSelectionMode(
            android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_DOWN, 10f, 10f, 0));
        assertTrue(terminalView.isSelectingText());
        assertTrue(viewClient.onCodePoint('c', true, false, false, session));
        assertTrue(sessionClient.events.isEmpty());
        assertFalse(terminalView.isSelectingText());
    }

    @Test
    public void hotReloadUpdatesAndClearsShortcutsAtomically() throws Exception {
        applyProperties("shortcut.create-session = ctrl+t\n");
        assertTrue(viewClient.onKeyDown(KeyEvent.KEYCODE_T, keyDown(KeyEvent.KEYCODE_T, KeyEvent.META_CTRL_ON), session));
        assertEquals(1, sessionClient.events.size());
        sessionClient.events.clear();

        // Rebind to alt+n and disable via none on subsequent reload.
        applyProperties("shortcut.create-session = alt+n\n");
        assertFalse(viewClient.onKeyDown(KeyEvent.KEYCODE_T, keyDown(KeyEvent.KEYCODE_T, KeyEvent.META_CTRL_ON), session));
        assertTrue(viewClient.onKeyDown(KeyEvent.KEYCODE_N, keyDown(KeyEvent.KEYCODE_N, KeyEvent.META_ALT_ON), session));
        assertEquals(1, sessionClient.events.size());
        sessionClient.events.clear();

        applyProperties("shortcut.create-session = none\n");
        assertFalse(viewClient.onKeyDown(KeyEvent.KEYCODE_N, keyDown(KeyEvent.KEYCODE_N, KeyEvent.META_ALT_ON), session));
        assertTrue(sessionClient.events.isEmpty());
    }

    @Test
    public void extendedActionsAndExtraKeysToolbarShareUnifiedDispatch() throws Exception {
        applyProperties(
            "shortcut.toggle-keyboard = f2\n" +
            "shortcut.toggle-drawer = f3\n" +
            "shortcut.paste = f4\n" +
            "shortcut.copy-last-output = f6\n" +
            "shortcut.select-url = f7\n" +
            "shortcut.font-size-increase = ctrl++\n" +
            "shortcut.font-size-decrease = ctrl+-\n" +
            "shortcut.switch-session-8 = alt+8\n" +
            "shortcut.previous-prompt = ctrl+alt+p\n"
        );

        assertTrue(viewClient.onKeyDown(KeyEvent.KEYCODE_F2, keyDown(KeyEvent.KEYCODE_F2, 0), session));
        assertTrue(viewClient.onKeyDown(KeyEvent.KEYCODE_F3, keyDown(KeyEvent.KEYCODE_F3, 0), session));
        assertTrue(drawerOpen);
        assertTrue(viewClient.onKeyDown(KeyEvent.KEYCODE_F3, keyDown(KeyEvent.KEYCODE_F3, 0), session));
        assertFalse(drawerOpen);
        assertTrue(viewClient.onKeyDown(KeyEvent.KEYCODE_F4, keyDown(KeyEvent.KEYCODE_F4, 0), session));
        assertTrue(viewClient.onKeyDown(KeyEvent.KEYCODE_F6, keyDown(KeyEvent.KEYCODE_F6, 0), session));
        assertTrue(viewClient.onKeyDown(KeyEvent.KEYCODE_F7, keyDown(KeyEvent.KEYCODE_F7, 0), session));
        // US keyboard Shift+= produces '+' under Ctrl+Shift+= -> matches ctrl++ via shifted-symbol fallback.
        KeyEvent ctrlShiftEquals = new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_EQUALS, 0,
            KeyEvent.META_CTRL_ON | KeyEvent.META_SHIFT_ON) {
            @Override
            public int getUnicodeChar(int metaState) {
                return (metaState & KeyEvent.META_SHIFT_ON) != 0 ? '+' : '=';
            }
        };
        assertTrue(viewClient.onKeyDown(KeyEvent.KEYCODE_EQUALS, ctrlShiftEquals, session));
        assertTrue(viewClient.onKeyDown(KeyEvent.KEYCODE_MINUS,
            keyDown(KeyEvent.KEYCODE_MINUS, KeyEvent.META_CTRL_ON), session));
        assertTrue(viewClient.onKeyDown(KeyEvent.KEYCODE_8,
            keyDown(KeyEvent.KEYCODE_8, KeyEvent.META_ALT_ON), session));

        // Custom previous-prompt bound to ctrl+alt+p with no prompts: must return false and NOT
        // fall through to built-in Ctrl+Alt+P (previous session)!
        assertFalse(viewClient.onKeyDown(KeyEvent.KEYCODE_P,
            keyDown(KeyEvent.KEYCODE_P, KeyEvent.META_CTRL_ON | KeyEvent.META_ALT_ON), session));

        assertEquals(5, viewClient.actions.size());
        assertEquals("toggle-keyboard", viewClient.actions.get(0));
        assertEquals("copy-last-output", viewClient.actions.get(1));
        assertEquals("select-url", viewClient.actions.get(2));
        assertEquals("font+", viewClient.actions.get(3));
        assertEquals("font-", viewClient.actions.get(4));
        assertEquals(2, sessionClient.events.size());
        assertEquals("paste", sessionClient.events.get(0));
        assertEquals("switch:7", sessionClient.events.get(1));

        // Verify ExtraKeys display labels and unified toolbar dispatch for NEXT/PREV/RENAME_SESSION and SCROLL_TOP/SCROLL_BOTTOM.
        ExtraKeysInfo info = new ExtraKeysInfo(
            "[[\"NEXT_SESSION\",\"PREV_SESSION\",\"RENAME_SESSION\",\"SCROLL_TOP\",\"SCROLL_BOTTOM\"]]",
            "default", ExtraKeysConstants.CONTROL_CHARS_ALIASES);
        assertEquals("S→", info.getMatrix()[0][0].getDisplay());
        assertEquals("S←", info.getMatrix()[0][1].getDisplay());
        assertEquals("REN", info.getMatrix()[0][2].getDisplay());
        assertEquals("⤒", info.getMatrix()[0][3].getDisplay());
        assertEquals("⤓", info.getMatrix()[0][4].getDisplay());

        sessionClient.events.clear();
        TermuxTerminalExtraKeys extraKeys = new TermuxTerminalExtraKeys(activity, terminalView, viewClient, sessionClient);
        extraKeys.onTerminalExtraKeyButtonClick(null, "NEXT_SESSION", false, false, false, false);
        extraKeys.onTerminalExtraKeyButtonClick(null, "PREV_SESSION", false, false, false, false);
        extraKeys.onTerminalExtraKeyButtonClick(null, "RENAME_SESSION", false, false, false, false);
        assertEquals(3, sessionClient.events.size());
        assertEquals("next", sessionClient.events.get(0));
        assertEquals("prev", sessionClient.events.get(1));
        assertEquals("rename", sessionClient.events.get(2));

        assertEquals(25, TermuxPropertyConstants.MAP_SESSION_SHORTCUTS.size());
        assertEquals(Integer.valueOf(25), TermuxPropertyConstants.MAP_SESSION_SHORTCUTS.get("shortcut.toggle-text-input"));
        assertTrue(TermuxPropertyConstants.TERMUX_APP_PROPERTIES_LIST.contains("shortcut.toggle-text-input"));
    }

    private TerminalToolbarViewPager installDraftToolbar() throws Exception {
        applyProperties("shortcut.toggle-text-input = f8\nshortcut.next-session = f7\nextra-keys = [['TEXT_INPUT']]\n");
        TermuxTerminalExtraKeys keys = new TermuxTerminalExtraKeys(activity, terminalView, viewClient, sessionClient);
        ReflectionHelpers.setField(activity, "mTermuxTerminalExtraKeys", keys);
        TerminalToolbarViewPager pager = new TerminalToolbarViewPager(activity);
        pager.setId(R.id.terminal_toolbar_view_pager);
        drawerLayout.addView(pager);
        TerminalToolbarViewPager.PageAdapter adapter = new TerminalToolbarViewPager.PageAdapter(activity, "draft");
        pager.setAdapter(adapter);
        pager.addOnPageChangeListener(new TerminalToolbarViewPager.OnPageChangeListener(activity, pager));
        // Populate explicitly as the test activity has no window traversal.
        extraKeysView = (ExtraKeysView) adapter.instantiateItem(pager, 0);
        adapter.instantiateItem(pager, 1);
        terminalView.requestFocus();
        return pager;
    }

    @Test
    public void textInputExtraKeyAndShortcutToggleTheSameDraftIncludingWhileItHasFocus() throws Exception {
        TerminalToolbarViewPager pager = installDraftToolbar();
        EditText input = pager.findViewById(R.id.terminal_toolbar_text_input);
        assertEquals("✎", activity.getTermuxTerminalExtraKeys().getExtraKeysInfo().getMatrix()[0][0].getDisplay());
        assertTrue(extraKeysView.getChildAt(0).performClick());
        assertTrue(activity.isTerminalToolbarTextInputViewSelected());
        assertTrue(input.hasFocus());
        input.setText("edited draft");

        // The focused EditText no longer routes key events through TerminalView.
        // ShadowActivity keeps its own currentFocus instead of querying the window.
        Shadows.shadowOf(activity).setCurrentFocus(input);
        activity.dispatchKeyEvent(keyDown(KeyEvent.KEYCODE_F7, 0));
        assertTrue(sessionClient.events.isEmpty());
        KeyEvent toggle = keyDown(KeyEvent.KEYCODE_F8, 0);
        assertTrue(activity.dispatchKeyEvent(toggle));
        assertEquals(0, pager.getCurrentItem());
        assertTrue(terminalView.hasFocus());

        // Repeat events from the same held key now target TerminalView, not the draft.
        for (int repeat = 1; repeat <= 2; repeat++) {
            KeyEvent held = KeyEvent.changeTimeRepeat(toggle, 500L + repeat * 50L, repeat);
            assertTrue(terminalView.onKeyDown(KeyEvent.KEYCODE_F8, held));
            assertEquals(0, pager.getCurrentItem());
            assertTrue(terminalView.hasFocus());
        }
        assertEquals("", TerminalViewTestSession.drain(session));

        assertTrue(terminalView.onKeyDown(KeyEvent.KEYCODE_F8, keyDown(KeyEvent.KEYCODE_F8, 0)));
        assertEquals(1, pager.getCurrentItem());
        assertTrue(input.hasFocus());
        assertTrue(extraKeysView.getChildAt(0).performClick());
        assertEquals(0, pager.getCurrentItem());
        assertEquals("edited draft", input.getText().toString());
        assertEquals("", TerminalViewTestSession.drain(session));
    }

    @Test
    public void hiddenToolbarOpensDirectlyOnDraftEvenIfItWasAlreadyOnPageOne() throws Exception {
        TerminalToolbarViewPager pager = installDraftToolbar();
        EditText input = pager.findViewById(R.id.terminal_toolbar_text_input);
        TermuxAppSharedPreferences prefs = activity.getPreferences();
        for (int page : new int[]{0, 1}) {
            assertEquals(page, pager.getCurrentItem());
            pager.setVisibility(View.GONE);
            prefs.setShowTerminalToolbar(page == 1); // An already enabled preference must stay enabled.
            terminalView.requestFocus();
            KeyboardUtils.setDisableSoftKeyboardFlags(activity);
            assertFalse(activity.isTerminalToolbarTextInputViewSelected());
            int cancels = viewClient.cancelledKeyboardShows;
            if (page == 0) {
                assertTrue(terminalView.onKeyDown(KeyEvent.KEYCODE_F8, keyDown(KeyEvent.KEYCODE_F8, 0)));
            } else {
                activity.getTermuxTerminalExtraKeys().onTerminalExtraKeyButtonClick(null, "TEXT_INPUT",
                    false, false, false, false);
            }
            assertTrue(prefs.shouldShowTerminalToolbar());
            assertTrue(activity.isTerminalToolbarTextInputViewSelected());
            assertTrue(input.hasFocus());
            assertFalse(KeyboardUtils.areDisableSoftKeyboardFlagsSet(activity));
            assertEquals(cancels + 1, viewClient.cancelledKeyboardShows);
            assertEquals("draft", input.getText().toString());
        }
        assertEquals("", TerminalViewTestSession.drain(session));
    }

    @Test
    public void textInputActionDeclinesWithoutPagerOrAdapterAndLeavesLatchedModifierIntact() throws Exception {
        applyProperties("shortcut.toggle-text-input = ctrl+t\n");
        assertFalse(activity.toggleTerminalToolbarTextInput());
        latchExtraKey(SpecialButton.CTRL);
        KeyEvent repeat = new KeyEvent(0, 500, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_T, 1, 0);
        assertFalse(viewClient.onKeyDown(KeyEvent.KEYCODE_T, repeat, session));
        assertTrue(isExtraKeyActive(SpecialButton.CTRL));
        TerminalToolbarViewPager pager = new TerminalToolbarViewPager(activity);
        pager.setId(R.id.terminal_toolbar_view_pager);
        drawerLayout.addView(pager);
        assertFalse(viewClient.onKeyDown(KeyEvent.KEYCODE_T, repeat, session));
        assertFalse(viewClient.onKeyDown(KeyEvent.KEYCODE_T, keyDown(KeyEvent.KEYCODE_T, 0), session));
        assertTrue(isExtraKeyActive(SpecialButton.CTRL));
    }

    @Test
    public void virtualFnChordPrecedesCustomShortcuts() throws Exception {
        applyProperties("shortcut.create-session = ctrl+w\n");
        viewClient.mVirtualFnKeyDown = true;
        // onKeyDown must yield while Volume-Up virtual Fn is held so onCodePoint can map 'w' to UP arrow.
        assertFalse(viewClient.onKeyDown(KeyEvent.KEYCODE_W, keyDown(KeyEvent.KEYCODE_W, KeyEvent.META_CTRL_ON), session));
        assertTrue(sessionClient.events.isEmpty());
        viewClient.mVirtualFnKeyDown = false;
    }

    @Test
    public void declinedExplicitHomeEndBindingsReachPtyInsteadOfScrolling() throws Exception {
        applyProperties("shortcut.previous-prompt = ctrl+home\nshortcut.next-prompt = ctrl+end\n");
        byte[] history = "1\r\n2\r\n3\r\n4\r\n5\r\n6\r\n7\r\n8\r\n9\r\n10\r\n11\r\n".getBytes();
        session.getEmulator().append(history, history.length);
        terminalView.onScreenUpdated();
        int top = -session.getEmulator().getScreen().getActiveTranscriptRows();
        assertTrue(top < 0);

        int home = KeyEvent.KEYCODE_MOVE_HOME, end = KeyEvent.KEYCODE_MOVE_END;
        assertTrue(terminalView.onKeyDown(home, keyDown(home, KeyEvent.META_CTRL_ON)));
        assertTrue(terminalView.onKeyDown(end, keyDown(end, KeyEvent.META_CTRL_ON)));
        assertEquals("\033[1;5H\033[1;5F", TerminalViewTestSession.drain(session));
        assertEquals(0, terminalView.getTopRow());
        latchExtraKey(SpecialButton.CTRL);
        assertTrue(terminalView.onKeyDown(home, keyDown(home, 0)));
        assertEquals("\033[1;5H", TerminalViewTestSession.drain(session));
        assertFalse(isExtraKeyActive(SpecialButton.CTRL));

        // Neither the next unrelated chord nor the same chord after reload inherits passthrough.
        assertTrue(terminalView.onKeyDown(home, keyDown(home, KeyEvent.META_SHIFT_ON)));
        assertEquals(top, terminalView.getTopRow());
        applyProperties("");
        assertTrue(terminalView.onKeyDown(end, keyDown(end, KeyEvent.META_CTRL_ON)));
        assertEquals(0, terminalView.getTopRow());
        assertTrue(terminalView.onKeyDown(home, keyDown(home, KeyEvent.META_CTRL_ON)));
        assertEquals(top, terminalView.getTopRow());
        assertEquals("", TerminalViewTestSession.drain(session));

        byte[] alt = "\033[?1049h".getBytes();
        session.getEmulator().append(alt, alt.length);
        assertTrue(terminalView.onKeyDown(home, keyDown(home, KeyEvent.META_CTRL_ON)));
        assertEquals("\033[1;5H", TerminalViewTestSession.drain(session));
    }

    @Test
    public void scrollTopAndBottomShortcutsJumpOnMainScreenAndYieldOnAltScreen() throws Exception {
        applyProperties(
            "shortcut.scroll-top = alt+g\n" +
            "shortcut.scroll-bottom = alt+shift+g\n"
        );
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 40; i++) sb.append("line").append(i).append("\r\n");
        byte[] out = sb.toString().getBytes();
        session.getEmulator().append(out, out.length);
        terminalView.onScreenUpdated();
        int topEdge = -session.getEmulator().getScreen().getActiveTranscriptRows();
        assertTrue(topEdge < 0);

        assertTrue(terminalView.onKeyDown(KeyEvent.KEYCODE_G, keyDown(KeyEvent.KEYCODE_G, KeyEvent.META_ALT_ON)));
        assertEquals(topEdge, terminalView.getTopRow());
        assertEquals("", TerminalViewTestSession.drain(session));

        assertTrue(terminalView.onKeyDown(KeyEvent.KEYCODE_G,
            keyDown(KeyEvent.KEYCODE_G, KeyEvent.META_ALT_ON | KeyEvent.META_SHIFT_ON)));
        assertEquals(0, terminalView.getTopRow());
        assertEquals("", TerminalViewTestSession.drain(session));

        // ExtraKey SCROLL_TOP / SCROLL_BOTTOM dispatch through the same unified actions.
        TermuxTerminalExtraKeys extraKeys = new TermuxTerminalExtraKeys(activity, terminalView, viewClient, sessionClient);
        extraKeys.onTerminalExtraKeyButtonClick(null, "SCROLL_TOP", false, false, false, false);
        assertEquals(topEdge, terminalView.getTopRow());
        extraKeys.onTerminalExtraKeyButtonClick(null, "SCROLL_BOTTOM", false, false, false, false);
        assertEquals(0, terminalView.getTopRow());

        // Alternate screen: performShortcutAction returns false so the key reaches the TUI unchanged.
        byte[] alt = "\033[?1049h".getBytes();
        session.getEmulator().append(alt, alt.length);
        assertFalse(viewClient.onKeyDown(KeyEvent.KEYCODE_G, keyDown(KeyEvent.KEYCODE_G, KeyEvent.META_ALT_ON), session));
    }
}
