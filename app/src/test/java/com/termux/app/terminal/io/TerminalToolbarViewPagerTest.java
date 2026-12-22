package com.termux.app.terminal.io;

import static com.termux.terminal.TerminalViewTestSession.drain;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.app.Application;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.EditText;
import android.widget.FrameLayout;

import com.termux.R;
import com.termux.app.TermuxActivity;
import com.termux.app.terminal.TermuxTerminalSessionActivityClient;
import com.termux.app.terminal.io.ToolbarPageZeroSwipeController.MoveEvent;
import com.termux.app.terminal.io.ToolbarPageZeroSwipeController.ReleaseAction;
import com.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences;
import com.termux.shared.termux.settings.properties.TermuxAppSharedProperties;
import com.termux.shared.termux.terminal.TermuxTerminalViewClientBase;
import com.termux.shared.view.KeyboardUtils;
import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalViewTestSession;
import com.termux.view.TerminalView;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.util.ReflectionHelpers;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Toolbar draft lifecycle, gesture outcomes and stretch physics. */
@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class, sdk = 33)
public class TerminalToolbarViewPagerTest {

    private static final int TOOLBAR_WIDTH = 400; // 55% = 220px, 38% = 152px

    private static final class DraftFixture {
        final TermuxActivity activity = Robolectric.buildActivity(TermuxActivity.class).get();
        final TerminalSession session = TerminalViewTestSession.create(40, 10);
        final TerminalView terminal = new TerminalView(activity, null);
        final EditText input;

        DraftFixture(String draft) {
            activity.setTheme(R.style.Theme_TermuxActivity_DayNight_NoActionBar);
            ReflectionHelpers.setField(activity, "mTerminalView", terminal);
            terminal.setTerminalViewClient(new TermuxTerminalViewClientBase());
            terminal.setTextSize(20);
            terminal.attachSession(session);
            terminal.mEmulator = session.getEmulator();
            ToolbarPageAdapter adapter = new TerminalToolbarViewPager.PageAdapter(activity, draft);
            input = (EditText) adapter.instantiateItem(new FrameLayout(activity), 1);
        }

        void emit(String output) {
            byte[] bytes = output.getBytes(StandardCharsets.UTF_8);
            session.getEmulator().append(bytes, bytes.length);
            terminal.onScreenUpdated();
        }

        void send() {
            input.onEditorAction(EditorInfo.IME_ACTION_SEND);
        }
    }

    @Test
    public void sendingDraftStopsAlternateScreenFlingBeforeItCanInjectMoreArrows() {
        DraftFixture f = new DraftFixture("draft");
        // Give the real terminal a window for postOnAnimation, with deterministic 10x20 cells.
        ReflectionHelpers.setField(f.terminal.mRenderer, "mFontWidth", 10f);
        ReflectionHelpers.setField(f.terminal.mRenderer, "mFontLineSpacing", 20);
        ReflectionHelpers.setField(f.terminal.mRenderer, "mFontLineSpacingAndAscent", 4);
        Activity host = Robolectric.buildActivity(Activity.class).setup().get();
        host.setContentView(f.terminal, new ViewGroup.LayoutParams(400, 204));
        f.terminal.layout(0, 0, 400, 204);
        ShadowLooper.idleMainLooper();
        f.emit("\033[?1049h");
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        try {
            long down = SystemClock.uptimeMillis();
            int[] actions = {MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP};
            for (int i = 0; i < actions.length; i++) {
                MotionEvent event = MotionEvent.obtain(down, down + i * 16L, actions[i], 40, 10 + 60 * i, 0);
                try {
                    f.terminal.onTouchEvent(event);
                } finally {
                    event.recycle();
                }
            }
            drain(f.session); // Discard drag events. Only the fling can emit arrows after UP.
            ShadowLooper.idleMainLooper(32, TimeUnit.MILLISECONDS);
            assertTrue(drain(f.session).contains("\033[A"));
            f.send();
            assertEquals("", f.input.getText().toString());
            ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS);
            assertEquals("draft", drain(f.session));
        } finally {
            ShadowChoreographer.reset();
        }
    }

    @Test
    public void rejectedBracketedPasteKeepsOriginalDraftAndViewportUntilSuccessfulRetry() {
        String draft = "中\033\u009b文";
        DraftFixture f = new DraftFixture(draft);
        f.emit("\033[?2004h\033[2S"); // Enable bracketed paste and create two scrollback rows.
        Object queue = ReflectionHelpers.getField(f.session, "mTerminalToProcessIOQueue");
        ReflectionHelpers.setField(queue, "mMaxBytes", 24);
        assertTrue(f.session.tryWrite("0123456789abcdef")); // Space for the text, not the entire frame.
        f.session.getEmulator().setTopRow(-2);
        f.send();
        assertEquals(draft, f.input.getText().toString());
        assertEquals(-2, f.session.getEmulator().getTopRow());
        assertEquals("0123456789abcdef", drain(f.session));

        f.send();
        assertEquals("\033[200~中文\033[201~", drain(f.session));
        assertEquals(0, f.session.getEmulator().getTopRow());
        assertEquals("", f.input.getText().toString());
    }

    @Test
    public void missingEmulatorFallsBackToAtomicWriteAndEmptyDraftSendsEnter() {
        DraftFixture f = new DraftFixture("字");
        ReflectionHelpers.setField(f.session, "mEmulator", null);
        Object queue = ReflectionHelpers.getField(f.session, "mTerminalToProcessIOQueue");
        ReflectionHelpers.setField(queue, "mMaxBytes", 3);
        assertTrue(f.session.tryWrite("abc"));
        f.send();
        assertEquals("字", f.input.getText().toString());
        assertEquals("abc", drain(f.session));
        f.send();
        assertEquals("字", drain(f.session));
        assertEquals("", f.input.getText().toString());
        f.send();
        assertEquals("\r", drain(f.session));
    }

    @Test
    public void removingExitedSessionRetainsDraftForNextSession() {
        DraftFixture f = new DraftFixture("keep me");
        TerminalSession next = TerminalViewTestSession.create(40, 10);
        List<TerminalSession> removed = new ArrayList<>();
        ReflectionHelpers.setField(f.activity, "mTermuxTerminalSessionActivityClient",
            new TermuxTerminalSessionActivityClient(f.activity) {
                @Override public void removeFinishedSession(TerminalSession session) {
                    removed.add(session);
                    f.terminal.attachSession(next);
                }
            });
        ReflectionHelpers.setField(f.session, "mShellPid", -1);
        f.send();
        assertEquals(Collections.singletonList(f.session), removed);
        assertEquals("keep me", f.input.getText().toString());
        assertEquals("", drain(next));
        f.send();
        assertEquals("keep me", drain(next));
        assertEquals("", f.input.getText().toString());
    }

    @Test
    public void sessionSwitchDuringComposingFlushDoesNotRedirectOrClearDraft() {
        DraftFixture f = new DraftFixture("keep me");
        TerminalSession next = TerminalViewTestSession.create(40, 10);
        f.terminal.setTerminalViewClient(new TermuxTerminalViewClientBase() {
            @Override public int getKeyboardMode() { return KEYBOARD_MODE_IME; }
            @Override public boolean onCodePoint(int codePoint, boolean ctrlDown, TerminalSession session) {
                f.terminal.attachSession(next);
                return true;
            }
        });
        InputConnection ime = f.terminal.onCreateInputConnection(new EditorInfo());
        assertTrue(ime.setComposingText("x", 1));
        f.send();
        assertSame(next, f.activity.getCurrentSession());
        assertEquals("", drain(f.session));
        assertEquals("", drain(next));
        assertEquals("keep me", f.input.getText().toString());
    }

    @Test
    public void abaSessionSwitchDuringComposingFlushDoesNotSendOrClearDraft() {
        DraftFixture f = new DraftFixture("keep me");
        TerminalSession other = TerminalViewTestSession.create(40, 10);
        f.terminal.setTerminalViewClient(new TermuxTerminalViewClientBase() {
            @Override public int getKeyboardMode() { return KEYBOARD_MODE_IME; }
            @Override public boolean onCodePoint(int codePoint, boolean ctrlDown, TerminalSession session) {
                f.terminal.attachSession(other);
                f.terminal.attachSession(f.session);
                return true;
            }
        });
        InputConnection ime = f.terminal.onCreateInputConnection(new EditorInfo());
        assertTrue(ime.setComposingText("x", 1));
        f.send();
        assertSame(f.session, f.activity.getCurrentSession());
        assertEquals("", drain(f.session));
        assertEquals("", drain(other));
        assertEquals("keep me", f.input.getText().toString());
    }

    @Test
    public void hiddenToolbarResavesDraftAcrossTwoRecreationsWithoutInstantiatingPage() {
        Application app = RuntimeEnvironment.getApplication();
        TermuxAppSharedProperties.init(app);
        TermuxAppSharedPreferences.build(app).setShowTerminalToolbar(false);
        Bundle state = new Bundle();
        state.putString("terminal_toolbar_text_input", "待发送 draft");
        for (int i = 0; i < 2; i++) {
            ActivityController<TermuxActivity> controller = Robolectric.buildActivity(TermuxActivity.class).create(state);
            TerminalToolbarViewPager pager = controller.get().getTerminalToolbarViewPager();
            assertEquals(View.GONE, pager.getVisibility());
            assertNull(pager.findViewById(R.id.terminal_toolbar_text_input));
            ToolbarPageAdapter adapter = (ToolbarPageAdapter) pager.getAdapter();
            assertEquals("待发送 draft", adapter.snapshotDraft(pager));
            state = new Bundle();
            controller.saveInstanceState(state).destroy();
            assertEquals("待发送 draft", state.getString("terminal_toolbar_text_input"));
        }
    }

    @Test
    public void restoringTextPageBeforeInstantiationRestoresFocusWhenVisible() {
        TermuxActivity activity = Robolectric.buildActivity(TermuxActivity.class).get();
        activity.setTheme(R.style.Theme_TermuxActivity_DayNight_NoActionBar);
        TerminalToolbarViewPager pager = new TerminalToolbarViewPager(activity);
        ToolbarPageAdapter adapter = new TerminalToolbarViewPager.PageAdapter(activity, "restored");
        pager.setAdapter(adapter);
        pager.addOnPageChangeListener(new TerminalToolbarViewPager.OnPageChangeListener(activity, pager));
        pager.setCurrentItem(1, false);
        assertEquals(1, pager.getCurrentItem());
        assertNull(pager.findViewById(R.id.terminal_toolbar_text_input));
        KeyboardUtils.setDisableSoftKeyboardFlags(activity);
        EditText input = (EditText) adapter.instantiateItem(pager, 1);
        assertTrue(input.hasFocus());
        assertFalse(KeyboardUtils.areDisableSoftKeyboardFlagsSet(activity));
        assertEquals("restored", input.getText().toString());
        input.setText("edited");
        assertEquals("edited", adapter.snapshotDraft(pager));
    }

    private static ToolbarPageZeroSwipeController controller() {
        return new ToolbarPageZeroSwipeController(8f, 24f, 12f, 3.0f, 48f, 400f, 56f, 400L, TOOLBAR_WIDTH);
    }

    private static MoveEvent move(ToolbarPageZeroSwipeController c, long timeMs, float x, float y) {
        if (c.isCaptured()) {
            return c.onCapturedMove(x, y, TOOLBAR_WIDTH);
        }
        return c.onPendingMove(0, timeMs, x, y, TOOLBAR_WIDTH);
    }

    @Test
    public void quickHorizontalFlickSwitchesOnlyPastElasticBuffer() {
        // Short 36px flick right (fast, but inside buffer) -> springs back
        ToolbarPageZeroSwipeController shortRight = controller();
        shortRight.onDown(true, 0, 100L, 40f, 20f);
        assertEquals(MoveEvent.NONE, move(shortRight, 115L, 76f, 20f));
        assertEquals(ReleaseAction.SPRING_BACK, shortRight.onUp(0, 76f, 20f, 1000f, TOOLBAR_WIDTH));

        // Short 36px flick left (fast, inside buffer) -> springs back
        ToolbarPageZeroSwipeController shortLeft = controller();
        shortLeft.onDown(true, 0, 100L, 300f, 20f);
        assertEquals(MoveEvent.NONE, move(shortLeft, 115L, 264f, 20f));
        assertEquals(ReleaseAction.SPRING_BACK, shortLeft.onUp(0, 264f, 20f, -1000f, TOOLBAR_WIDTH));

        // 50px flick right -> previous session
        ToolbarPageZeroSwipeController flickRight = controller();
        flickRight.onDown(true, 0, 100L, 40f, 20f);
        move(flickRight, 115L, 68f, 20f);
        move(flickRight, 125L, 90f, 22f);
        assertEquals(ReleaseAction.SWITCH_PREV_SESSION, flickRight.onUp(0, 90f, 22f, 500f, TOOLBAR_WIDTH));

        // 50px flick left -> next session
        ToolbarPageZeroSwipeController flickLeft = controller();
        flickLeft.onDown(true, 0, 100L, 300f, 20f);
        move(flickLeft, 115L, 272f, 20f);
        move(flickLeft, 125L, 250f, 22f);
        assertEquals(ReleaseAction.SWITCH_NEXT_SESSION, flickLeft.onUp(0, 250f, 22f, -500f, TOOLBAR_WIDTH));
    }

    @Test
    public void finalUpSampleCanReattachJustLikeACapturedMove() {
        for (boolean includeMove : new boolean[]{false, true}) {
            ToolbarPageZeroSwipeController c = controller();
            c.onDown(true, 0, 100L, 300f, 20f);
            assertEquals(MoveEvent.JUST_DETACHED_LEFT, move(c, 140L, 60f, 20f));
            // At 152px left pull we're back at the reattach threshold, even without another MOVE.
            if (includeMove) assertEquals(MoveEvent.JUST_REATTACHED, move(c, 180L, 148f, 20f));
            assertEquals(ReleaseAction.SPRING_BACK, c.onUp(0, 148f, 20f, 0f, TOOLBAR_WIDTH));

            c.onDown(true, 0, 200L, 300f, 20f);
            move(c, 240L, 60f, 20f);
            if (includeMove) move(c, 280L, 147f, 20f);
            assertEquals(ReleaseAction.OPEN_TEXT_INPUT, c.onUp(0, 147f, 20f, 0f, TOOLBAR_WIDTH));
        }
    }

    @Test
    public void slowDragSignalsDetentOnceSurvivesLiftRollbackAndCancelsOnRetreat() {
        // Cross detent -> signals once; slight lift rollback still commits
        ToolbarPageZeroSwipeController commit = controller();
        commit.onDown(true, 0, 100L, 40f, 20f);
        assertEquals(MoveEvent.NONE, move(commit, 120L, 68f, 20f));
        assertEquals(MoveEvent.NONE, move(commit, 140L, 88f, 21f));
        assertEquals(MoveEvent.JUST_ARMED_SESSION_SWITCH, move(commit, 160L, 98f, 22f));
        assertEquals(MoveEvent.NONE, move(commit, 180L, 104f, 22f));
        assertEquals(ReleaseAction.SWITCH_PREV_SESSION, commit.onUp(0, 92f, 22f, 0f, TOOLBAR_WIDTH));

        // Cross detent then deliberately retreat -> cancels; re-crossing signals detent again
        ToolbarPageZeroSwipeController retreat = controller();
        retreat.onDown(true, 0, 200L, 40f, 20f);
        move(retreat, 220L, 68f, 20f);
        assertEquals(MoveEvent.JUST_ARMED_SESSION_SWITCH, move(retreat, 240L, 100f, 20f));
        assertEquals(MoveEvent.NONE, move(retreat, 260L, 76f, 20f));
        assertEquals(ReleaseAction.SPRING_BACK, retreat.onUp(0, 76f, 20f, 0f, TOOLBAR_WIDTH));

        ToolbarPageZeroSwipeController rearm = controller();
        rearm.onDown(true, 0, 300L, 40f, 20f);
        move(rearm, 320L, 68f, 20f);
        assertEquals(MoveEvent.JUST_ARMED_SESSION_SWITCH, move(rearm, 340L, 100f, 20f));
        assertEquals(MoveEvent.NONE, move(rearm, 360L, 75f, 20f));
        assertEquals(MoveEvent.JUST_ARMED_SESSION_SWITCH, move(rearm, 380L, 100f, 20f));
        assertEquals(ReleaseAction.SWITCH_PREV_SESSION, rearm.onUp(0, 100f, 20f, 0f, TOOLBAR_WIDTH));
    }

    @Test
    public void slowShortDragWithoutFlingSpringsBackSymmetrically() {
        ToolbarPageZeroSwipeController left = controller();
        left.onDown(true, 0, 100L, 300f, 20f);
        move(left, 130L, 260f, 20f);
        assertEquals(ReleaseAction.SPRING_BACK, left.onUp(0, 260f, 20f, 0f, TOOLBAR_WIDTH));

        ToolbarPageZeroSwipeController right = controller();
        right.onDown(true, 0, 100L, 100f, 20f);
        move(right, 130L, 140f, 20f);
        assertEquals(ReleaseAction.SPRING_BACK, right.onUp(0, 140f, 20f, 0f, TOOLBAR_WIDTH));
    }

    @Test
    public void leftAndRightPreBreakawayEdgeStretchPullsAreStrictlySymmetric() {
        for (float delta : new float[]{40f, 65f, 95f, 140f, 210f}) {
            ToolbarPageZeroSwipeController right = controller();
            right.onDown(true, 0, 100L, 250f, 20f);
            move(right, 120L, 250f + delta, 20f);
            float rightPull = right.computeEdgePullFraction();

            ToolbarPageZeroSwipeController left = controller();
            left.onDown(true, 0, 100L, 250f, 20f);
            move(left, 120L, 250f - delta, 20f);
            float leftPull = left.computeEdgePullFraction();

            assertTrue(rightPull > 0f);
            assertTrue(leftPull < 0f);
            assertEquals(rightPull, -leftPull, 1e-6f);
            assertEquals(0, left.computeDetachedScrollX(0, 1f));
            assertEquals(0, right.computeDetachedScrollX(0, 1f));
        }
    }

    @Test
    public void stretchCurveHasGentleInitialToeSteepMidRampAndFlatShoulder() {
        float w = TOOLBAR_WIDTH;
        float p0 = ToolbarPageZeroSwipeController.applyStretchCurve(0f, w);
        float pToe1 = ToolbarPageZeroSwipeController.applyStretchCurve(10f, w);
        float pToe2 = ToolbarPageZeroSwipeController.applyStretchCurve(20f, w);
        float pMid1 = ToolbarPageZeroSwipeController.applyStretchCurve(60f, w);
        float pMid2 = ToolbarPageZeroSwipeController.applyStretchCurve(80f, w);
        float pShoulder1 = ToolbarPageZeroSwipeController.applyStretchCurve(130f, w);
        float pShoulder2 = ToolbarPageZeroSwipeController.applyStretchCurve(150f, w);
        float pDeep = ToolbarPageZeroSwipeController.applyStretchCurve(240f, w);

        assertEquals(0f, p0, 0f);
        assertEquals(0f, ToolbarPageZeroSwipeController.applyStretchCurve(Float.NaN, w), 0f);
        assertEquals(0f, ToolbarPageZeroSwipeController.applyStretchCurve(50f, Float.NaN), 0f);
        assertEquals(0f, ToolbarPageZeroSwipeController.applyStretchCurve(Float.POSITIVE_INFINITY, w), 0f);
        assertTrue(pToe1 > p0 && pToe2 > pToe1 && pMid1 > pToe2 && pMid2 > pMid1);
        assertTrue(pShoulder1 > pMid2 && pShoulder2 > pShoulder1 && pDeep > pShoulder2);

        assertTrue(pToe1 < (10f / w) * 0.25f);
        assertTrue(pToe2 < (20f / w) * 0.35f);

        float toeSlope = (pToe2 - pToe1) / 10f;
        float midSlope = (pMid2 - pMid1) / 20f;
        float shoulderSlope = (pShoulder2 - pShoulder1) / 20f;
        assertTrue(midSlope > toeSlope * 3.0f);
        assertTrue(midSlope > shoulderSlope * 3.0f);
        assertTrue(pDeep < ToolbarPageZeroSwipeController.STRETCH_PLATEAU_PULL
            + ToolbarPageZeroSwipeController.STRETCH_OVER_TAIL_PULL);
    }

    @Test
    public void leftPullBeforeFiftyFivePercentSwitchesNextAndPastFiftyFivePercentOpensTextInput() {
        // Fast left flick at 45% (180px < 220px) stays in session-switch band
        ToolbarPageZeroSwipeController next = controller();
        next.onDown(true, 0, 100L, 350f, 20f);
        assertEquals(MoveEvent.JUST_ARMED_SESSION_SWITCH, move(next, 120L, 170f, 20f));
        assertTrue(next.computeEdgePullFraction() < 0f);
        assertEquals(ReleaseAction.SWITCH_NEXT_SESSION, next.onUp(0, 170f, 20f, -1800f, TOOLBAR_WIDTH));

        // Pull past 55% (225px >= 220px) detaches, releases edge stretch, tracks scrollX, opens Page 1
        ToolbarPageZeroSwipeController open = controller();
        open.onDown(true, 0, 100L, 360f, 20f);
        assertEquals(MoveEvent.JUST_ARMED_SESSION_SWITCH, move(open, 120L, 150f, 20f));
        assertEquals(MoveEvent.JUST_DETACHED_LEFT, move(open, 140L, 135f, 20f));
        assertEquals(0f, open.computeEdgePullFraction(), 0f);
        assertEquals(0, open.computeDetachedScrollX(0, 0f));
        int mid = open.computeDetachedScrollX(0, 0.5f);
        assertTrue(mid > 0 && mid < 225);
        assertEquals(225, open.computeDetachedScrollX(0, 1f));
        assertEquals(ReleaseAction.OPEN_TEXT_INPUT, open.onUp(0, 135f, 20f, 0f, TOOLBAR_WIDTH));
    }

    @Test
    public void breakawayRetreatCancelsCleanlyAndRePullingStillOpensTextInput() {
        // Retreat into 38% hysteresis cancels cleanly without surprise-switching next session
        ToolbarPageZeroSwipeController cancel = controller();
        cancel.onDown(true, 0, 100L, 360f, 20f);
        assertEquals(MoveEvent.JUST_DETACHED_LEFT, move(cancel, 120L, 130f, 20f));
        assertEquals(MoveEvent.NONE, move(cancel, 140L, 190f, 20f)); // -170px > 152px
        assertEquals(MoveEvent.JUST_REATTACHED, move(cancel, 160L, 240f, 20f)); // -120px <= 152px
        assertEquals(ReleaseAction.SPRING_BACK, cancel.onUp(0, 240f, 20f, 0f, TOOLBAR_WIDTH));

        // Sharp rightward abort fling after breakaway also cancels
        ToolbarPageZeroSwipeController abortFling = controller();
        abortFling.onDown(true, 0, 100L, 360f, 20f);
        assertEquals(MoveEvent.JUST_DETACHED_LEFT, move(abortFling, 120L, 125f, 20f));
        assertEquals(ReleaseAction.SPRING_BACK, abortFling.onUp(0, 130f, 20f, 600f, TOOLBAR_WIDTH));

        // Pulling left past 55% again after re-attach still opens text input
        ToolbarPageZeroSwipeController rePull = controller();
        rePull.onDown(true, 0, 100L, 360f, 20f);
        assertEquals(MoveEvent.JUST_DETACHED_LEFT, move(rePull, 120L, 130f, 20f));
        assertEquals(MoveEvent.JUST_REATTACHED, move(rePull, 140L, 240f, 20f));
        assertEquals(MoveEvent.JUST_DETACHED_LEFT, move(rePull, 160L, 125f, 20f));
        assertEquals(ReleaseAction.OPEN_TEXT_INPUT, rePull.onUp(0, 125f, 20f, 0f, TOOLBAR_WIDTH));
    }

    @Test
    public void directionReversalOppositeAbortFlingLongPressMultiTouchAndPageOneAreIgnored() {
        // Drag left then reverse right -> spring back
        ToolbarPageZeroSwipeController leftThenRight = controller();
        leftThenRight.onDown(true, 0, 100L, 150f, 20f);
        move(leftThenRight, 115L, 135f, 20f);
        move(leftThenRight, 130L, 230f, 20f);
        assertEquals(ReleaseAction.SPRING_BACK, leftThenRight.onUp(0, 230f, 20f, 900f, TOOLBAR_WIDTH));

        // Drag right then reverse left -> spring back
        ToolbarPageZeroSwipeController rightThenLeft = controller();
        rightThenLeft.onDown(true, 0, 100L, 250f, 20f);
        move(rightThenLeft, 115L, 265f, 20f);
        move(rightThenLeft, 130L, 170f, 20f);
        assertEquals(ReleaseAction.SPRING_BACK, rightThenLeft.onUp(0, 170f, 20f, -900f, TOOLBAR_WIDTH));

        // Opposite abort fling -> spring back
        ToolbarPageZeroSwipeController abortRight = controller();
        abortRight.onDown(true, 0, 100L, 150f, 20f);
        move(abortRight, 125L, 240f, 20f);
        assertEquals(ReleaseAction.SPRING_BACK, abortRight.onUp(0, 225f, 20f, -600f, TOOLBAR_WIDTH));

        // Slip after long-press timeout -> spring back
        ToolbarPageZeroSwipeController afterLongPress = controller();
        afterLongPress.onDown(true, 0, 100L, 40f, 20f);
        move(afterLongPress, 500L, 120f, 20f);
        assertEquals(ReleaseAction.SPRING_BACK, afterLongPress.onUp(0, 120f, 20f, 800f, TOOLBAR_WIDTH));

        // Secondary finger -> spring back, then next single-finger gesture works cleanly
        ToolbarPageZeroSwipeController multi = controller();
        multi.onDown(true, 0, 100L, 40f, 20f);
        move(multi, 120L, 100f, 20f);
        multi.onSecondaryPointerDown();
        assertEquals(ReleaseAction.SPRING_BACK, multi.onUp(0, 120f, 20f, 800f, TOOLBAR_WIDTH));
        multi.onDown(true, 0, 400L, 40f, 20f);
        move(multi, 420L, 110f, 20f);
        assertEquals(ReleaseAction.SWITCH_PREV_SESSION, multi.onUp(0, 110f, 20f, 600f, TOOLBAR_WIDTH));

        // Starting from Page 1 -> never switches sessions
        ToolbarPageZeroSwipeController page1 = controller();
        page1.onDown(false, 0, 100L, 200f, 20f);
        move(page1, 130L, 300f, 20f);
        assertEquals(ReleaseAction.SPRING_BACK, page1.onUp(0, 300f, 20f, 800f, TOOLBAR_WIDTH));

        // Resting Page 0 on an ineligible upper row -> stays tracked+blocked, never captures or opens Page 1
        ToolbarPageZeroSwipeController upperRow = controller();
        upperRow.onDown(true, false, 0, 100L, 360f, 20f);
        assertTrue(upperRow.isTrackingPageZero());
        assertTrue(upperRow.isBlocked());
        assertEquals(MoveEvent.NONE, move(upperRow, 130L, 100f, 20f));
        assertEquals(0f, upperRow.computeEdgePullFraction(), 0f);
        assertEquals(ReleaseAction.SPRING_BACK, upperRow.onUp(0, 100f, 20f, -1000f, TOOLBAR_WIDTH));
        // Subsequent gesture on eligible bottom row works cleanly
        upperRow.onDown(true, true, 0, 300L, 360f, 110f);
        move(upperRow, 320L, 290f, 110f);
        assertEquals(ReleaseAction.SWITCH_NEXT_SESSION, upperRow.onUp(0, 290f, 110f, -600f, TOOLBAR_WIDTH));
    }

    @Test
    public void diagonalFlatCornerAndVerticalSwipesNeverSwitchSessions() {
        // All 4 diagonals + subsequent horizontal drift -> never triggers session switch
        float[][] diagonals = new float[][]{
            {-14f, -14f}, {14f, -14f}, {-14f, 14f}, {14f, 14f},
            {33f, -12f},  // 20-degree flat NE corner swipe
            {2f, -15f}    // straight UP swipe
        };
        for (float[] d : diagonals) {
            ToolbarPageZeroSwipeController c = controller();
            c.onDown(true, 0, 100L, 100f, 100f);
            move(c, 116L, 100f + d[0], 100f + d[1]);
            float endX = 100f + (d[0] < 0f ? -100f : 100f);
            move(c, 132L, endX, 100f + d[1]);
            assertEquals(0f, c.computeEdgePullFraction(), 0f);
            assertEquals(ReleaseAction.SPRING_BACK,
                c.onUp(0, endX, 100f + d[1], d[0] < 0f ? -800f : 800f, TOOLBAR_WIDTH));
        }

        // Off-axis diagonal release even after horizontal start -> spring back
        ToolbarPageZeroSwipeController offAxis = controller();
        offAxis.onDown(true, 0, 100L, 40f, 20f);
        move(offAxis, 120L, 70f, 20f);
        assertEquals(ReleaseAction.SPRING_BACK, offAxis.onUp(0, 95f, 60f, 700f, TOOLBAR_WIDTH));
    }
}
