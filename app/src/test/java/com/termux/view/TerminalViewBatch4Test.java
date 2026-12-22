package com.termux.view;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.os.SystemClock;
import android.os.Vibrator;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.PointerIcon;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.EditText;

import androidx.drawerlayout.widget.DrawerLayout;

import com.termux.R;
import com.termux.app.TermuxActivity;
import com.termux.app.TermuxService;
import com.termux.app.terminal.TermuxTerminalSessionActivityClient;
import com.termux.app.terminal.TermuxTerminalViewClient;
import com.termux.app.terminal.io.TerminalToolbarViewPager;
import com.termux.shared.settings.properties.SharedProperties;
import com.termux.shared.shell.command.ExecutionCommand;
import com.termux.shared.termux.extrakeys.ExtraKeysConstants;
import com.termux.shared.termux.extrakeys.ExtraKeysInfo;
import com.termux.shared.termux.extrakeys.ExtraKeysView;
import com.termux.shared.termux.extrakeys.SpecialButton;
import com.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences;
import com.termux.shared.termux.settings.properties.TermuxAppSharedProperties;
import com.termux.shared.termux.shell.TermuxShellManager;
import com.termux.shared.termux.terminal.io.BellHandler;
import com.termux.shared.termux.shell.command.runner.terminal.TermuxSession;
import com.termux.terminal.TerminalColors;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalViewTestSession;
import com.termux.terminal.TextStyle;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.util.ReflectionHelpers;

import java.io.File;
import java.io.FileWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

@RunWith(RobolectricTestRunner.class)
@Config(
    application = Application.class,
    sdk = 28,
    shadows = TerminalViewBatch4Test.TestPropertiesShadow.class,
    instrumentedPackages = "com.termux.shared.settings.properties"
)
public class TerminalViewBatch4Test {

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
        final List<TerminalSession> removedSessions = new ArrayList<>();
        int pasteCalls;

        RecordingSessionClient(TermuxActivity activity) {
            super(activity);
        }

        @Override
        public void removeFinishedSession(TerminalSession finishedSession) {
            removedSessions.add(finishedSession);
        }

        @Override
        public void onPasteTextFromClipboard(TerminalSession session) {
            pasteCalls++;
            super.onPasteTextFromClipboard(session);
        }
    }

    private TermuxActivity activity;
    private TermuxAppSharedProperties properties;
    private TerminalView terminalView;
    private RecordingSessionClient sessionClient;
    private TermuxTerminalViewClient viewClient;
    private TerminalSession session;

    @Before
    public void setUp() throws Exception {
        TestPropertiesShadow.file = folder.newFile("termux.properties");
        Application app = RuntimeEnvironment.getApplication();
        TermuxAppSharedProperties.init(app);
        properties = TermuxAppSharedProperties.getProperties();

        activity = Robolectric.buildActivity(TermuxActivity.class).get();
        activity.setTheme(R.style.Theme_TermuxApp_DayNight_NoActionBar);
        TermuxAppSharedPreferences prefs = TermuxAppSharedPreferences.build(app);
        assertNotNull(prefs);

        ReflectionHelpers.setField(activity, "mProperties", properties);
        ReflectionHelpers.setField(activity, "mPreferences", prefs);
        ReflectionHelpers.setField(activity, "mIsVisible", true);

        sessionClient = new RecordingSessionClient(activity);
        viewClient = new TermuxTerminalViewClient(activity, sessionClient);
        ReflectionHelpers.setField(activity, "mTermuxTerminalSessionActivityClient", sessionClient);
        ReflectionHelpers.setField(activity, "mTermuxTerminalViewClient", viewClient);

        activity.setContentView(R.layout.activity_termux);
        terminalView = activity.findViewById(R.id.terminal_view);
        assertNotNull(terminalView);
        ReflectionHelpers.setField(activity, "mTerminalView", terminalView);
        terminalView.setTerminalViewClient(viewClient);
        terminalView.setTextSize(20);
        ReflectionHelpers.setField(terminalView.mRenderer, "mFontWidth", 10f);
        ReflectionHelpers.setField(terminalView.mRenderer, "mFontLineSpacing", 20);
        ReflectionHelpers.setField(terminalView.mRenderer, "mFontLineSpacingAndAscent", 4);
        terminalView.measure(
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(204, View.MeasureSpec.EXACTLY));
        terminalView.layout(0, 0, 400, 204);

        TerminalToolbarViewPager pager = activity.getTerminalToolbarViewPager();
        assertNotNull(pager);
        pager.setVisibility(View.VISIBLE);
        com.termux.app.terminal.io.TermuxTerminalExtraKeys extraKeysClient =
            new com.termux.app.terminal.io.TermuxTerminalExtraKeys(activity, terminalView, viewClient, sessionClient);
        ReflectionHelpers.setField(activity, "mTermuxTerminalExtraKeys", extraKeysClient);
        TerminalToolbarViewPager.PageAdapter adapter = new TerminalToolbarViewPager.PageAdapter(activity, null);
        pager.setAdapter(adapter);
        adapter.instantiateItem(pager, 0);
        adapter.instantiateItem(pager, 1);
        pager.measure(
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(80, View.MeasureSpec.EXACTLY));
        pager.layout(0, 0, 400, 80);

        session = TerminalViewTestSession.create(40, 10);
        terminalView.attachSession(session);
        terminalView.mEmulator = session.getEmulator();
        ShadowLooper.idleMainLooper();
    }

    @After
    public void tearDown() {
        TestPropertiesShadow.file = null;
    }

    private void setProperties(String content) throws Exception {
        try (FileWriter writer = new FileWriter(TestPropertiesShadow.file, false)) {
            writer.write(content);
        }
        properties.loadTermuxPropertiesFromDisk();
        viewClient.onReloadProperties();
    }

    private static String drain(TerminalSession s) {
        return TerminalViewTestSession.drain(s);
    }

    private static void emit(TerminalView view, String output) {
        byte[] bytes = output.getBytes(StandardCharsets.UTF_8);
        view.mEmulator.append(bytes, bytes.length);
        view.onScreenUpdated();
    }

    @Test
    public void hiddenToolbarNeverCountsAsTextInputSelectedAndVisiblePage1KeepsFocusOnResume() {
        TerminalToolbarViewPager pager = activity.getTerminalToolbarViewPager();
        assertNotNull(pager);
        pager.setVisibility(View.VISIBLE);
        pager.setCurrentItem(1, false);
        assertTrue(activity.isTerminalToolbarTextInputViewSelected());
        assertFalse(activity.isTerminalViewSelected());

        // When hidden, page 1 must not be treated as selected.
        pager.setVisibility(View.GONE);
        assertFalse(activity.isTerminalToolbarTextInputViewSelected());
        assertTrue(activity.isTerminalViewSelected());

        // When visible on page 1, setSoftKeyboardState must keep focus on toolbar EditText.
        pager.setVisibility(View.VISIBLE);
        EditText editText = activity.findViewById(R.id.terminal_toolbar_text_input);
        assertNotNull(editText);
        editText.requestFocus();
        viewClient.setSoftKeyboardState(true, false);
        assertTrue("Toolbar EditText should retain focus on resume", editText.hasFocus());
        assertFalse("TerminalView should not steal focus from visible toolbar EditText", terminalView.hasFocus());

        // onStop cancels pending delayed soft-keyboard runnable and resets virtual volume keys.
        ReflectionHelpers.setField(viewClient, "mVirtualControlKeyDown", true);
        ReflectionHelpers.setField(viewClient, "mVirtualFnKeyDown", true);
        viewClient.onStop();
        assertFalse(ReflectionHelpers.<Boolean>getField(viewClient, "mVirtualControlKeyDown"));
        assertFalse(ReflectionHelpers.<Boolean>getField(viewClient, "mVirtualFnKeyDown"));
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS);
    }

    @Test
    public void disableHardwareKeyboardShortcutsBlocksHardwareCtrlShiftVButAllowsVirtualCtrlShiftV() throws Exception {
        setProperties("disable-hardware-keyboard-shortcuts=true\n");
        ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
        cm.setPrimaryClip(ClipData.newPlainText("clip", "PASTED"));

        // Hardware Ctrl+Shift+V through full TerminalView.onKeyDown must NOT paste.
        KeyEvent hwCtrlShiftV = new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_V, 0,
            KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON | KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON);
        terminalView.onKeyDown(KeyEvent.KEYCODE_V, hwCtrlShiftV);
        assertEquals("Hardware Ctrl+Shift+V must not paste when hardware shortcuts disabled", 0, sessionClient.pasteCalls);
        assertEquals("\u0016", drain(session));

        // Virtual ExtraKeys Ctrl+Shift + 'v' MUST still paste.
        terminalView.inputCodePoint(TerminalView.KEY_EVENT_SOURCE_VIRTUAL_KEYBOARD, 'V', 'v', true, false, true);
        assertEquals("Virtual Ctrl+Shift+V should still paste", 1, sessionClient.pasteCalls);
        assertEquals("PASTED", drain(session));
    }

    @Test
    public void ctrlSpaceWorkaroundFiresOnceAndBareModifierDoesNotConsumeExtraKeysLatch() throws Exception {
        setProperties("ctrl-space-workaround=true\n");

        KeyEvent down = new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SPACE, 0,
            KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON);
        KeyEvent up = new KeyEvent(0, 0, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SPACE, 0,
            KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON);
        assertTrue(terminalView.onKeyPreIme(KeyEvent.KEYCODE_SPACE, down));
        terminalView.onKeyPreIme(KeyEvent.KEYCODE_SPACE, up);
        assertEquals("Ctrl+Space workaround must emit NUL once (not on ACTION_UP)", "\0", drain(session));

        // Bare physical Shift keydown must not consume a latched ExtraKeys CTRL modifier.
        ExtraKeysView extraKeysView = activity.getExtraKeysView();
        assertNotNull(extraKeysView);
        extraKeysView.reload(new ExtraKeysInfo("[[\"CTRL\",\"ALT\"]]", "default", ExtraKeysConstants.CONTROL_CHARS_ALIASES), 40f);
        extraKeysView.getSpecialButtons().get(SpecialButton.CTRL).setIsActive(true);
        assertTrue(Boolean.TRUE.equals(extraKeysView.readSpecialButton(SpecialButton.CTRL, false)));

        KeyEvent bareShift = new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SHIFT_LEFT);
        assertFalse(terminalView.onKeyDown(KeyEvent.KEYCODE_SHIFT_LEFT, bareShift));
        assertTrue("Latched ExtraKeys CTRL must survive bare Shift press",
            Boolean.TRUE.equals(extraKeysView.readSpecialButton(SpecialButton.CTRL, false)));
    }

    @Test
    public void finishedSessionDismissesOnEnterNumpadEnterAndImeNewline() {
        // Mark session as exited (pid = -1).
        ReflectionHelpers.setField(session, "mShellPid", -1);
        assertTrue(session.hasExited());

        terminalView.onKeyDown(KeyEvent.KEYCODE_ENTER, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER));
        terminalView.onKeyDown(KeyEvent.KEYCODE_NUMPAD_ENTER, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_NUMPAD_ENTER));
        InputConnection ic = terminalView.onCreateInputConnection(new EditorInfo());
        ic.commitText("\n", 1);

        assertEquals("Enter, Numpad Enter, and IME newline should all dismiss exited session",
            3, sessionClient.removedSessions.size());
    }

    @Test
    public void pasteFlushesImeComposingTextBeforePastedContentAndDeleteSurroundingSupportsBothDirections() {
        ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
        cm.setPrimaryClip(ClipData.newPlainText("clip", "CLIP"));

        InputConnection ic = terminalView.onCreateInputConnection(new EditorInfo());
        assertTrue(ic.setComposingText("ni", 1));
        sessionClient.onPasteTextFromClipboard(session);
        assertEquals("Composing text must be flushed before clipboard paste", "niCLIP", drain(session));

        // deleteSurroundingText(left, right) and deleteSurroundingTextInCodePoints(before, after).
        assertTrue(ic.deleteSurroundingText(2, 1));
        assertEquals("\u007f\u007f\033[3~", drain(session));
        assertTrue(ic.deleteSurroundingTextInCodePoints(1, 2));
        assertEquals("\u007f\033[3~\033[3~", drain(session));
    }

    @Test
    public void drawerAllowsDescendantFocusBackKeyClosesOpenDrawerAndThreeFingerTapRespectsSelection() throws Exception {
        setProperties("back-key=escape\n");
        ViewGroup leftDrawer = activity.findViewById(R.id.left_drawer);
        assertNotNull(leftDrawer);
        assertEquals(ViewGroup.FOCUS_AFTER_DESCENDANTS, leftDrawer.getDescendantFocusability());

        DrawerLayout drawer = activity.getDrawer();
        assertNotNull(drawer);
        assertTrue(viewClient.shouldBackButtonBeMappedToEscape());

        drawer.openDrawer(Gravity.LEFT, false);
        assertTrue(drawer.isDrawerOpen(Gravity.LEFT));
        assertFalse("Open drawer must take priority over back-key=escape",
            viewClient.shouldBackButtonBeMappedToEscape());
        KeyEvent backDown = new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK);
        assertFalse(terminalView.onKeyPreIme(KeyEvent.KEYCODE_BACK, backDown));
        assertEquals("", drain(session));

        drawer.closeDrawer(Gravity.LEFT, false);
        assertTrue(viewClient.shouldBackButtonBeMappedToEscape());

        // Active text selection must block three-finger tap from opening drawer on top of handles.
        emit(terminalView, "hello world");
        long now = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 15, 10, 0);
        terminalView.startTextSelectionMode(down);
        down.recycle();
        assertTrue(terminalView.isSelectingText());
        assertFalse(viewClient.onThreeFingerTap());
        assertFalse(drawer.isDrawerOpen(Gravity.LEFT));
    }

    @Test
    public void primaryMouseReleaseDuringMultiButtonChordAndHoverPointerIconConsistency() throws Exception {
        setProperties("terminal-onclick-url-open=true\n");
        emit(terminalView, "https://example.com");

        // Normal mode: unmodified hover over URL is clickable and shows TYPE_HAND.
        long t = SystemClock.uptimeMillis();
        MotionEvent hoverNormal = MotionEvent.obtain(t, t, MotionEvent.ACTION_HOVER_MOVE, 35, 10, 0);
        hoverNormal.setSource(InputDevice.SOURCE_MOUSE);
        assertTrue(viewClient.isClickableUrlAt(hoverNormal));
        PointerIcon normalIcon = terminalView.onResolvePointerIcon(hoverNormal, 0);
        hoverNormal.recycle();
        assertEquals(PointerIcon.getSystemIcon(activity, PointerIcon.TYPE_HAND), normalIcon);

        // Enable TUI SGR mouse tracking (DECSET 1000, 1002, 1006).
        emit(terminalView, "\033[?1000;1002;1006h");

        // In TUI mode: unmodified hover must NOT promise clickable URL (click goes to TUI).
        MotionEvent hoverTuiPlain = MotionEvent.obtain(t, t, MotionEvent.ACTION_HOVER_MOVE, 35, 10, 0);
        hoverTuiPlain.setSource(InputDevice.SOURCE_MOUSE);
        assertFalse(viewClient.isClickableUrlAt(hoverTuiPlain));
        PointerIcon plainTuiIcon = terminalView.onResolvePointerIcon(hoverTuiPlain, 0);
        hoverTuiPlain.recycle();
        assertNotEquals(PointerIcon.getSystemIcon(activity, PointerIcon.TYPE_HAND), plainTuiIcon);

        // In TUI mode with Ctrl held: hover IS clickable and DOES show TYPE_HAND.
        MotionEvent hoverTuiCtrl = MotionEvent.obtain(t, t, MotionEvent.ACTION_HOVER_MOVE, 35, 10, KeyEvent.META_CTRL_ON);
        hoverTuiCtrl.setSource(InputDevice.SOURCE_MOUSE);
        assertTrue(viewClient.isClickableUrlAt(hoverTuiCtrl));
        PointerIcon ctrlTuiIcon = terminalView.onResolvePointerIcon(hoverTuiCtrl, 0);
        hoverTuiCtrl.recycle();
        assertEquals(PointerIcon.getSystemIcon(activity, PointerIcon.TYPE_HAND), ctrlTuiIcon);

        // Multi-button mouse chord: press primary, then release primary via ACTION_BUTTON_RELEASE while secondary held.
        MotionEvent primaryDown = mouseEvent(t, t, MotionEvent.ACTION_DOWN, 25, 10, MotionEvent.BUTTON_PRIMARY);
        terminalView.onTouchEvent(primaryDown);
        primaryDown.recycle();
        assertEquals("\033[<0;3;1M", drain(session));

        MotionEvent primaryRelease = mouseEvent(t, t + 20, MotionEvent.ACTION_BUTTON_RELEASE, 45, 10, MotionEvent.BUTTON_SECONDARY);
        ReflectionHelpers.callInstanceMethod(primaryRelease, "setActionButton",
            ReflectionHelpers.ClassParameter.from(int.class, MotionEvent.BUTTON_PRIMARY));
        assertTrue(terminalView.onGenericMotionEvent(primaryRelease));
        primaryRelease.recycle();
        assertEquals("\033[<0;5;1m", drain(session));

        // Subsequent MOVE with only secondary held must not keep sending primary drag moves.
        MotionEvent afterMove = mouseEvent(t, t + 40, MotionEvent.ACTION_MOVE, 65, 10, MotionEvent.BUTTON_SECONDARY);
        terminalView.onTouchEvent(afterMove);
        afterMove.recycle();
        assertEquals("", drain(session));
    }

    @Test
    public void decset5ReverseVideoDrawsContrastingBackgroundForSgr7AndSelection() {
        emit(terminalView, "\033[?25l\033[?5hAB\033[7mCD\033[0m");
        int fg = terminalView.mEmulator.mColors.mCurrentColors[TextStyle.COLOR_INDEX_FOREGROUND];
        int bg = terminalView.mEmulator.mColors.mCurrentColors[TextStyle.COLOR_INDEX_BACKGROUND];
        assertNotEquals(fg, bg);

        List<Integer> canvasClears = new ArrayList<>();
        List<String> bgRectFollowedByText = new ArrayList<>();
        final int[] lastRectColor = new int[]{0};
        Canvas canvas = new Canvas() {
            @Override
            public void drawColor(int color, PorterDuff.Mode mode) {
                canvasClears.add(color);
            }

            @Override
            public void drawRect(float left, float top, float right, float bottom, Paint paint) {
                lastRectColor[0] = paint.getColor();
            }

            @Override
            public void drawTextRun(char[] text, int index, int count, int contextIndex, int contextCount,
                                    float x, float y, boolean isRtl, Paint paint) {
                if (lastRectColor[0] == bg && paint.getColor() == fg) {
                    bgRectFollowedByText.add(new String(text, index, count));
                }
                lastRectColor[0] = 0;
            }
        };

        // Select column 1 ('B'): both selected 'B' and SGR 7 'CD' must paint bg rect + fg text!
        terminalView.mRenderer.render(terminalView.mEmulator, canvas, 0, 0, 0, 1, 1);

        assertEquals(1, canvasClears.size());
        assertEquals(fg, (int) canvasClears.get(0));
        assertEquals("Selected 'B' and SGR 7 'CD' under DECSET 5 must paint contrasting bg rect + fg text",
            "BCD", String.join("", bgRectFollowedByText));

        // DECSET 5 + SGR 7 + visible block cursor must draw contrasting glyph on COLOR_INDEX_CURSOR,
        // not foreground-on-cursor white-on-white.
        emit(terminalView, "\033[?25h\033[H\033[7mX\r");
        int cursorColor = terminalView.mEmulator.mColors.mCurrentColors[TextStyle.COLOR_INDEX_CURSOR];
        final int[] glyphColorOnCursor = new int[]{0};
        Canvas cursorCanvas = new Canvas() {
            @Override
            public void drawTextRun(char[] text, int index, int count, int contextIndex, int contextCount,
                                    float x, float y, boolean isRtl, Paint paint) {
                if (x == 0f && count > 0 && text[index] == 'X') {
                    glyphColorOnCursor[0] = paint.getColor();
                }
            }
        };
        terminalView.mRenderer.render(terminalView.mEmulator, cursorCanvas, 0, -1, -1, -1, -1);
        assertEquals("Block cursor glyph under DECSET 5 + SGR 7 must use contrasting background color",
            bg, glyphColorOnCursor[0]);
        assertNotEquals(cursorColor, glyphColorOnCursor[0]);

        // Explicit black-fg + bright-white-bg + SGR 7 (\033[30;107;7mX) under default white cursor
        // must still render contrasting dark glyph rather than white-on-white.
        emit(terminalView, "\033[?5l\033[H\033[30;107;7mX\r");
        glyphColorOnCursor[0] = 0;
        terminalView.mRenderer.render(terminalView.mEmulator, cursorCanvas, 0, -1, -1, -1, -1);
        assertNotEquals("Explicit 30;107;7 under white block cursor must stay readable",
            cursorColor, glyphColorOnCursor[0]);
    }

    @Test
    public void virtualVolumeKeyResetsWhenTerminalViewLosesFocusToToolbar() {
        viewClient.setSoftKeyboardState(false, false);
        terminalView.requestFocus();
        assertTrue(viewClient.onKeyDown(KeyEvent.KEYCODE_VOLUME_DOWN,
            new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_DOWN), session));
        assertTrue(viewClient.readControlKey());
        // Hold again and move focus away from TerminalView to toolbar EditText.
        assertTrue(viewClient.onKeyDown(KeyEvent.KEYCODE_VOLUME_DOWN,
            new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_DOWN), session));
        View.OnFocusChangeListener focusListener = terminalView.getOnFocusChangeListener();
        assertNotNull(focusListener);
        focusListener.onFocusChange(terminalView, false);
        assertFalse("Virtual Ctrl must reset when TerminalView loses view focus", viewClient.readControlKey());
    }

    @Test
    public void pendingBellCancellationRespectsFocusLossAndActivityOwnership() {
        TermuxService service = Robolectric.setupService(TermuxService.class);
        ReflectionHelpers.setField(activity, "mTermuxService", service);
        service.setTermuxTerminalSessionClient(sessionClient);

        // Construct BellHandler directly with null vibrator to avoid Robolectric SDK 28 ShadowVibrator quirk.
        Object previousBell = ReflectionHelpers.getStaticField(BellHandler.class, "instance");
        BellHandler bell = ReflectionHelpers.callConstructor(BellHandler.class,
            ReflectionHelpers.ClassParameter.from(Vibrator.class, null));
        ReflectionHelpers.setStaticField(BellHandler.class, "instance", bell);
        try {
            // Schedule a throttled pending bell (first rings immediately, second queues runnable).
            bell.doBell();
            bell.doBell();
            assertNotNull(ReflectionHelpers.getField(bell, "bellRunnable"));

            // Stale activity's client calling onStop() while newer activity owns the service must NOT cancel.
            TermuxActivity staleActivity = Robolectric.buildActivity(TermuxActivity.class).get();
            ReflectionHelpers.setField(staleActivity, "mTermuxService", service);
            TermuxTerminalSessionActivityClient staleClient = new TermuxTerminalSessionActivityClient(staleActivity);
            staleClient.onStop();
            assertNotNull("Stale activity onStop must not cancel newer owner's pending bell",
                ReflectionHelpers.getField(bell, "bellRunnable"));

            // Owner losing window focus MUST cancel the pending bell.
            activity.onWindowFocusChanged(false);
            assertNull("Owner losing window focus must cancel pending bell",
                ReflectionHelpers.getField(bell, "bellRunnable"));
        } finally {
            BellHandler.cancelPendingBell();
            ReflectionHelpers.setStaticField(BellHandler.class, "instance", previousBell);
        }
    }

    @Test
    public void checkForFontAndColorsResetsAllServiceSessions() {
        TermuxShellManager.init(RuntimeEnvironment.getApplication());
        TermuxService service = Robolectric.setupService(TermuxService.class);
        ReflectionHelpers.setField(activity, "mTermuxService", service);
        TerminalSession second = TerminalViewTestSession.create(40, 10);

        TermuxShellManager shellManager = ReflectionHelpers.getField(service, "mShellManager");
        List<TermuxSession> sessions = shellManager.mTermuxSessions;
        sessions.clear();
        sessions.add(newTermuxSession(session));
        sessions.add(newTermuxSession(second));

        // Simulate custom stale palette on both sessions before color reload.
        session.getEmulator().mColors.mCurrentColors[TextStyle.COLOR_INDEX_BACKGROUND] = 0xFF123456;
        second.getEmulator().mColors.mCurrentColors[TextStyle.COLOR_INDEX_BACKGROUND] = 0xFF654321;

        sessionClient.checkForFontAndColors();

        int defaultBg = TerminalColors.COLOR_SCHEME.mDefaultColors[TextStyle.COLOR_INDEX_BACKGROUND];
        assertEquals(defaultBg, session.getEmulator().mColors.mCurrentColors[TextStyle.COLOR_INDEX_BACKGROUND]);
        assertEquals("Background sessions must also receive updated color scheme",
            defaultBg, second.getEmulator().mColors.mCurrentColors[TextStyle.COLOR_INDEX_BACKGROUND]);
    }

    private static TermuxSession newTermuxSession(TerminalSession terminalSession) {
        return ReflectionHelpers.callConstructor(TermuxSession.class,
            ReflectionHelpers.ClassParameter.from(TerminalSession.class, terminalSession),
            ReflectionHelpers.ClassParameter.from(ExecutionCommand.class, new ExecutionCommand()),
            ReflectionHelpers.ClassParameter.from(TermuxSession.TermuxSessionClient.class, null),
            ReflectionHelpers.ClassParameter.from(boolean.class, false));
    }

    private static MotionEvent mouseEvent(long downTime, long eventTime, int action, float x, float y, int buttonState) {
        MotionEvent.PointerProperties[] props = new MotionEvent.PointerProperties[]{new MotionEvent.PointerProperties()};
        props[0].id = 0;
        props[0].toolType = MotionEvent.TOOL_TYPE_MOUSE;
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[]{new MotionEvent.PointerCoords()};
        coords[0].x = x;
        coords[0].y = y;
        coords[0].pressure = 1f;
        coords[0].size = 1f;
        return MotionEvent.obtain(downTime, eventTime, action, 1, props, coords,
            0, buttonState, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0);
    }
}
