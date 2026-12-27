package com.termux.shared.termux.extrakeys;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.json.JSONException;
import org.junit.Test;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Unit tests for 5-way directional extra keys:
 * {@link ExtraKeyDirection}, {@link ExtraKeysInfo}, {@link ExtraKeyButton}, and {@link ExtraKeySwipeTracker}.
 */
public class ExtraKeysDirectionalSwipeTest {

    private static final Set<ExtraKeyDirection> ALL_FIVE = EnumSet.allOf(ExtraKeyDirection.class);

    @Test
    public void sectorAndDirectionMappingMatchesFiveWayGeometry() {
        // Cardinal UP and 4 diagonals
        assertEquals(ExtraKeyDirection.UP, ExtraKeyDirection.resolveNearest(0f, -20f, ALL_FIVE::contains));
        assertEquals(ExtraKeyDirection.NORTH_EAST, ExtraKeyDirection.resolveNearest(20f, -20f, ALL_FIVE::contains));
        assertEquals(ExtraKeyDirection.SOUTH_EAST, ExtraKeyDirection.resolveNearest(20f, 20f, ALL_FIVE::contains));
        assertEquals(ExtraKeyDirection.SOUTH_WEST, ExtraKeyDirection.resolveNearest(-20f, 20f, ALL_FIVE::contains));
        assertEquals(ExtraKeyDirection.NORTH_WEST, ExtraKeyDirection.resolveNearest(-20f, -20f, ALL_FIVE::contains));

        // Symmetric split on unmapped East, South, West axes
        assertEquals(ExtraKeyDirection.NORTH_EAST, ExtraKeyDirection.resolveNearest(20f, -2f, ALL_FIVE::contains));
        assertEquals(ExtraKeyDirection.SOUTH_EAST, ExtraKeyDirection.resolveNearest(20f, 2f, ALL_FIVE::contains));
        assertEquals(ExtraKeyDirection.SOUTH_EAST, ExtraKeyDirection.resolveNearest(2f, 20f, ALL_FIVE::contains));
        assertEquals(ExtraKeyDirection.SOUTH_WEST, ExtraKeyDirection.resolveNearest(-2f, 20f, ALL_FIVE::contains));
        assertEquals(ExtraKeyDirection.SOUTH_WEST, ExtraKeyDirection.resolveNearest(-20f, 2f, ALL_FIVE::contains));
        assertEquals(ExtraKeyDirection.NORTH_WEST, ExtraKeyDirection.resolveNearest(-20f, -2f, ALL_FIVE::contains));
    }

    @Test
    public void nearestDirectionSnapsForPartialConfigsAndRejectsOppositeAxis() {
        Set<ExtraKeyDirection> onlyUp = EnumSet.of(ExtraKeyDirection.UP);
        // Generous upper arc snaps to UP for legacy single-popup keys
        assertEquals(ExtraKeyDirection.UP, ExtraKeyDirection.resolveNearest(0f, -20f, onlyUp::contains));
        assertEquals(ExtraKeyDirection.UP, ExtraKeyDirection.resolveNearest(-18f, -18f, onlyUp::contains));
        assertEquals(ExtraKeyDirection.UP, ExtraKeyDirection.resolveNearest(18f, -18f, onlyUp::contains));
        // Swiping downward does not trigger UP
        assertNull(ExtraKeyDirection.resolveNearest(0f, 20f, onlyUp::contains));
        assertNull(ExtraKeyDirection.resolveNearest(20f, 20f, onlyUp::contains));
        assertNull(ExtraKeyDirection.resolveNearest(-20f, 20f, onlyUp::contains));

        // Sparse opposite corners snap smoothly within ±67.5°
        Set<ExtraKeyDirection> nwAndSe = EnumSet.of(ExtraKeyDirection.NORTH_WEST, ExtraKeyDirection.SOUTH_EAST);
        assertEquals(ExtraKeyDirection.NORTH_WEST, ExtraKeyDirection.resolveNearest(-20f, -5f, nwAndSe::contains));
        assertEquals(ExtraKeyDirection.SOUTH_EAST, ExtraKeyDirection.resolveNearest(20f, 5f, nwAndSe::contains));
        assertNull(ExtraKeyDirection.resolveNearest(20f, -20f, nwAndSe::contains));
    }

    @Test
    public void extraKeysInfoParsesLegacyPopupAndFiveWayConfigs() throws JSONException {
        String json = "[["
            + "{key: 'ESC', popup: {macro: 'CTRL C', display: 'C-C'}},"
            + "{key: 'LEFT', nw: 'HOME', up: {macro: 'CTRL LEFT', display: 'C-←'}, ne: 'PGUP', sw: 'END', se: 'PGDN'},"
            + "{key: 'TAB', top_left: 'BACKSLASH', ur: 'QUOTE', dl: 'APOSTROPHE', bottom_right: {macro: 'SHIFT TAB', display: 'S-Tab'}}"
            + "]]";

        ExtraKeysInfo info = new ExtraKeysInfo(json, "default", ExtraKeysConstants.CONTROL_CHARS_ALIASES);
        ExtraKeyButton[][] matrix = info.getMatrix();
        assertEquals(1, matrix.length);
        assertEquals(3, matrix[0].length);

        // Legacy popup compatibility
        ExtraKeyButton esc = matrix[0][0];
        assertTrue(esc.hasAnySwipeKey());
        assertFalse(esc.hasDiagonalSwipeKeys());
        assertNotNull(esc.getPopup());
        assertEquals(esc.getPopup(), esc.getSwipeKey(ExtraKeyDirection.UP));
        assertEquals("CTRL C", esc.getPopup().getKey());
        assertTrue(esc.getPopup().isMacro());

        // Full 5-way key
        ExtraKeyButton left = matrix[0][1];
        assertTrue(left.hasAnySwipeKey());
        assertTrue(left.hasDiagonalSwipeKeys());
        assertEquals("HOME", left.getSwipeKey(ExtraKeyDirection.NORTH_WEST).getKey());
        assertEquals("CTRL LEFT", left.getSwipeKey(ExtraKeyDirection.UP).getKey());
        assertEquals("C-←", left.getSwipeKey(ExtraKeyDirection.UP).getDisplay());
        assertEquals("PGUP", left.getSwipeKey(ExtraKeyDirection.NORTH_EAST).getKey());
        assertEquals("END", left.getSwipeKey(ExtraKeyDirection.SOUTH_WEST).getKey());
        assertEquals("PGDN", left.getSwipeKey(ExtraKeyDirection.SOUTH_EAST).getKey());

        // Alias names and control-char aliases
        ExtraKeyButton tab = matrix[0][2];
        assertEquals("\\", tab.getSwipeKey(ExtraKeyDirection.NORTH_WEST).getKey());
        assertEquals("\"", tab.getSwipeKey(ExtraKeyDirection.NORTH_EAST).getKey());
        assertEquals("'", tab.getSwipeKey(ExtraKeyDirection.SOUTH_WEST).getKey());
        assertEquals("SHIFT TAB", tab.getSwipeKey(ExtraKeyDirection.SOUTH_EAST).getKey());
        assertNull(tab.getSwipeKey(ExtraKeyDirection.UP));
    }

    @Test
    public void duplicateDirectionAliasesThrowJsonException() {
        String dupUp = "[[{key: 'LEFT', popup: 'HOME', up: 'END'}]]";
        try {
            new ExtraKeysInfo(dupUp, "default", ExtraKeysConstants.CONTROL_CHARS_ALIASES);
            fail("Expected JSONException for duplicate UP direction");
        } catch (JSONException expected) {
            assertTrue(expected.getMessage().contains("Duplicate swipe direction"));
        }

        String dupNw = "[[{key: 'LEFT', nw: 'HOME', top_left: 'END'}]]";
        try {
            new ExtraKeysInfo(dupNw, "default", ExtraKeysConstants.CONTROL_CHARS_ALIASES);
            fail("Expected JSONException for duplicate NW direction");
        } catch (JSONException expected) {
            assertTrue(expected.getMessage().contains("Duplicate swipe direction"));
        }
    }

    @Test
    public void swipeTrackerDeadzoneHysteresisAndDirectionSwitch() throws JSONException {
        ExtraKeysInfo info = new ExtraKeysInfo(
            "[[{key: 'LEFT', nw: 'HOME', up: {macro: 'CTRL LEFT', display: 'C-←'}, ne: 'PGUP', sw: 'END', se: 'PGDN'}]]",
            "default", ExtraKeysConstants.CONTROL_CHARS_ALIASES);
        ExtraKeyButton button = info.getMatrix()[0][0];

        ExtraKeySwipeTracker tracker = new ExtraKeySwipeTracker(16f, 10f);
        tracker.onDown(50f, 50f);

        // Small jitter stays in center
        ExtraKeySwipeTracker.MoveResult jitter = tracker.onMove(54f, 46f, button); // dist = 8 < 16
        assertNull(jitter.activeDirection);
        assertFalse(jitter.directionChanged);
        assertFalse(jitter.leftCenter);

        // Diagonal NW swipe: dx=-10, dy=-10 -> dist=20 >= 16
        ExtraKeySwipeTracker.MoveResult toNw = tracker.onMove(40f, 40f, button);
        assertEquals(ExtraKeyDirection.NORTH_WEST, toNw.activeDirection);
        assertTrue(toNw.directionChanged);
        assertTrue(toNw.leftCenter);

        // Inside hysteresis band (10 <= dist < 16): stays locked on NW
        ExtraKeySwipeTracker.MoveResult hysteresis = tracker.onMove(44f, 44f, button); // dist = 12
        assertEquals(ExtraKeyDirection.NORTH_WEST, hysteresis.activeDirection);
        assertFalse(hysteresis.directionChanged);

        // Slide smoothly to straight UP
        ExtraKeySwipeTracker.MoveResult toUp = tracker.onMove(50f, 30f, button);
        assertEquals(ExtraKeyDirection.UP, toUp.activeDirection);
        assertTrue(toUp.directionChanged);

        // Slide back into center below exit threshold (< 10)
        ExtraKeySwipeTracker.MoveResult backCenter = tracker.onMove(52f, 46f, button); // dist = 6
        assertNull(backCenter.activeDirection);
        assertTrue(backCenter.directionChanged);

        // Release in center returns null
        assertNull(tracker.onUp());

        // New gesture ending on SE returns SOUTH_EAST
        tracker.onDown(50f, 50f);
        tracker.onMove(62f, 62f, button);
        assertEquals(ExtraKeyDirection.SOUTH_EAST, tracker.onUp());
    }

    @Test
    public void repetitiveButtonDetectionSupportsModifiedRepeatableMacrosOnly() throws JSONException {
        List<String> repetitive = ExtraKeysConstants.PRIMARY_REPETITIVE_KEYS;
        ExtraKeysInfo info = new ExtraKeysInfo("[["
            + "'LEFT', 'PGUP', 'BKSP', 'DEL', 'ESC', 'HOME',"
            + "{macro: 'CTRL LEFT', display: 'C-←'},"
            + "{macro: 'SHIFT PGUP', display: 'S-Up'},"
            + "{macro: 'CTRL ALT RIGHT', display: 'CA-→'},"
            + "{macro: 'ALT BKSP', display: 'A-BS'},"
            + "{macro: 'CTRL C', display: 'C-C'},"
            + "{macro: 'CTRL j', display: 'C-j'},"
            + "{macro: 'CTRL HOME', display: 'Top'},"
            + "{macro: 'CTRL f d', display: 'detach'},"
            + "{macro: 'LEFT RIGHT', display: 'lr'}"
            + "]]", "default", ExtraKeysConstants.CONTROL_CHARS_ALIASES);
        ExtraKeyButton[] row = info.getMatrix()[0];

        assertTrue(ExtraKeySwipeTracker.isRepetitiveButton(row[0], repetitive));  // LEFT
        assertTrue(ExtraKeySwipeTracker.isRepetitiveButton(row[1], repetitive));  // PGUP
        assertTrue(ExtraKeySwipeTracker.isRepetitiveButton(row[2], repetitive));  // BKSP
        assertTrue(ExtraKeySwipeTracker.isRepetitiveButton(row[3], repetitive));  // DEL
        assertFalse(ExtraKeySwipeTracker.isRepetitiveButton(row[4], repetitive)); // ESC
        assertFalse(ExtraKeySwipeTracker.isRepetitiveButton(row[5], repetitive)); // HOME

        assertTrue(ExtraKeySwipeTracker.isRepetitiveButton(row[6], repetitive));  // CTRL LEFT
        assertTrue(ExtraKeySwipeTracker.isRepetitiveButton(row[7], repetitive));  // SHIFT PGUP
        assertTrue(ExtraKeySwipeTracker.isRepetitiveButton(row[8], repetitive));  // CTRL ALT RIGHT
        assertTrue(ExtraKeySwipeTracker.isRepetitiveButton(row[9], repetitive));  // ALT BKSP

        assertFalse(ExtraKeySwipeTracker.isRepetitiveButton(row[10], repetitive)); // CTRL C
        assertFalse(ExtraKeySwipeTracker.isRepetitiveButton(row[11], repetitive)); // CTRL j
        assertFalse(ExtraKeySwipeTracker.isRepetitiveButton(row[12], repetitive)); // CTRL HOME
        assertFalse(ExtraKeySwipeTracker.isRepetitiveButton(row[13], repetitive)); // CTRL f d
        assertFalse(ExtraKeySwipeTracker.isRepetitiveButton(row[14], repetitive)); // LEFT RIGHT
        assertFalse(ExtraKeySwipeTracker.isRepetitiveButton(null, Arrays.asList("LEFT")));
    }

    @Test
    public void minusKeyDisplaysStandardAsciiHyphenAcrossAllStyles() throws JSONException {
        String json = "[[{key: '-', nw: '-'}, {key: 'SHIFT', nw: '-', sw: '_', ne: '=', se: '+'}]]";
        for (String style : new String[]{"default", "arrows-only", "arrows-all", "all", "none"}) {
            ExtraKeysInfo info = new ExtraKeysInfo(json, style, ExtraKeysConstants.CONTROL_CHARS_ALIASES);
            ExtraKeyButton primaryMinus = info.getMatrix()[0][0];
            assertEquals("-", primaryMinus.getKey());
            assertEquals("Style " + style + " must keep ASCII '-'", "-", primaryMinus.getDisplay());
            assertEquals("-", primaryMinus.getSwipeKey(ExtraKeyDirection.NORTH_WEST).getDisplay());

            ExtraKeyButton shift = info.getMatrix()[0][1];
            assertEquals("-", shift.getSwipeKey(ExtraKeyDirection.NORTH_WEST).getDisplay());
        }
    }

    @Test
    public void macroWhitespaceIsNormalizedAndEmptyMacroThrows() throws JSONException {
        ExtraKeysInfo info = new ExtraKeysInfo(
            "[[{macro: '  CTRL   LEFT  ', display: 'C-←'}]]",
            "default", ExtraKeysConstants.CONTROL_CHARS_ALIASES);
        ExtraKeyButton btn = info.getMatrix()[0][0];
        assertTrue(btn.isMacro());
        assertEquals("CTRL LEFT", btn.getKey());
        assertTrue(ExtraKeySwipeTracker.isRepetitiveButton(btn, ExtraKeysConstants.PRIMARY_REPETITIVE_KEYS));

        try {
            new ExtraKeysInfo("[[{macro: '   '}]]", "default", ExtraKeysConstants.CONTROL_CHARS_ALIASES);
            fail("Expected JSONException for whitespace-only macro");
        } catch (JSONException expected) {
            assertTrue(expected.getMessage().contains("empty"));
        }
    }

    @Test
    public void centerLockPreventsPostRepeatThumbDriftAndIgnoresNaN() throws JSONException {
        ExtraKeysInfo info = new ExtraKeysInfo(
            "[[{key: 'BKSP', up: 'DEL', nw: {macro: 'CTRL W', display: 'C-W'}}]]",
            "default", ExtraKeysConstants.CONTROL_CHARS_ALIASES);
        ExtraKeyButton bksp = info.getMatrix()[0][0];

        ExtraKeySwipeTracker tracker = new ExtraKeySwipeTracker(16f, 10f);
        tracker.onDown(50f, 50f);

        // Once center auto-repeat or modifier lock fires, lockToCenter() freezes the gesture.
        tracker.lockToCenter();
        assertTrue(tracker.isLockedToCenter());

        // Thumb drifts into NW while lifting finger -> must NOT activate NW or DEL.
        ExtraKeySwipeTracker.MoveResult drift = tracker.onMove(25f, 25f, bksp);
        assertNull(drift.activeDirection);
        assertFalse(drift.directionChanged);
        assertNull(tracker.onUp());
        assertFalse(tracker.isLockedToCenter());

        // Locking active swipe direction (once swipe repeat/lock fires) prevents angular drift
        // on finger lift from switching to an adjacent swipe sector.
        tracker.onDown(50f, 50f);
        assertEquals(ExtraKeyDirection.UP, tracker.onMove(50f, 25f, bksp).activeDirection);
        tracker.lockActiveDirection();
        assertTrue(tracker.isDirectionLocked());
        ExtraKeySwipeTracker.MoveResult sectorDrift = tracker.onMove(25f, 25f, bksp); // towards NW
        assertEquals(ExtraKeyDirection.UP, sectorDrift.activeDirection);
        assertFalse(sectorDrift.directionChanged);
        assertEquals(ExtraKeyDirection.UP, tracker.onUp());
        assertFalse(tracker.isDirectionLocked());

        // Non-finite coordinates are safely ignored without entering a swipe direction.
        tracker.onDown(50f, 50f);
        ExtraKeySwipeTracker.MoveResult nanMove = tracker.onMove(Float.NaN, 10f, bksp);
        assertNull(nanMove.activeDirection);
        assertFalse(nanMove.directionChanged);
    }

    @Test
    public void committingModifierAtCenterAfterSwipePreventsLatchButResetsForNextPress() throws JSONException {
        ExtraKeyButton ctrl = new ExtraKeysInfo("[[{key:'CTRL', up:'ALT'}]]", "default",
            ExtraKeysConstants.CONTROL_CHARS_ALIASES).getMatrix()[0][0];
        ExtraKeySwipeTracker tracker = new ExtraKeySwipeTracker(16f, 10f);
        tracker.onDown(50f, 50f);
        assertEquals(ExtraKeyDirection.UP, tracker.onMove(50f, 20f, ctrl).activeDirection);
        assertTrue(tracker.onMove(50f, 50f, ctrl, false).inCenter);
        // Joining an already-held key commits CTRL. Drift on lift must not tap CTRL or ALT.
        tracker.lockCurrentTarget();
        assertTrue(tracker.onMove(50f, 20f, ctrl, false).inCenter);
        ExtraKeySwipeTracker.ReleaseResult release = tracker.finish();
        assertFalse(release.firePrimaryClick);
        assertNull(release.swipeDirection);

        tracker.onDown(50f, 50f);
        assertTrue(tracker.finish().firePrimaryClick);
    }

    @Test
    public void getJsonKeysReturnsDefensiveCopy() {
        String[] keys = ExtraKeyDirection.NORTH_WEST.getJsonKeys();
        String original = keys[0];
        keys[0] = "mutated";
        assertEquals(original, ExtraKeyDirection.NORTH_WEST.getJsonKeys()[0]);
    }

    @Test
    public void horizontalMoveYieldsToToolbarWithoutActivatingSubKeyOrMisfiringPrimary() throws JSONException {
        ExtraKeysInfo info = new ExtraKeysInfo(
            "[[{key: 'BKSP', nw: 'HOME', up: 'DEL', ne: 'END', sw: 'PGUP', se: 'PGDN'}]]",
            "default", ExtraKeysConstants.CONTROL_CHARS_ALIASES);
        ExtraKeyButton bksp = info.getMatrix()[0][0];

        ExtraKeySwipeTracker tracker = new ExtraKeySwipeTracker(16f, 10f, 3.0f);

        // 1) Pure horizontal move past 16dp activates no sub-key; releasing cancels silently.
        tracker.onDown(50f, 50f);
        ExtraKeySwipeTracker.MoveResult horiz = tracker.onMove(70f, 52f, bksp);
        assertNull(horiz.activeDirection);
        assertFalse(horiz.directionChanged);
        ExtraKeySwipeTracker.ReleaseResult aborted = tracker.finish();
        assertFalse(aborted.firePrimaryClick);
        assertNull(aborted.swipeDirection);

        // 2) Sliding back into center (< 10dp) before release restores the primary key tap.
        tracker.onDown(50f, 50f);
        assertNull(tracker.onMove(68f, 51f, bksp).activeDirection);
        assertNull(tracker.onMove(54f, 51f, bksp).activeDirection);
        ExtraKeySwipeTracker.ReleaseResult tap = tracker.finish();
        assertTrue(tap.firePrimaryClick);
        assertNull(tap.swipeDirection);

        // 3) Curving from horizontal into NE activates NE and releases as NE.
        tracker.onDown(50f, 50f);
        assertNull(tracker.onMove(68f, 50f, bksp).activeDirection);
        ExtraKeySwipeTracker.MoveResult curved = tracker.onMove(68f, 42f, bksp);
        assertEquals(ExtraKeyDirection.NORTH_EAST, curved.activeDirection);
        assertTrue(curved.directionChanged);
        ExtraKeySwipeTracker.ReleaseResult subKey = tracker.finish();
        assertFalse(subKey.firePrimaryClick);
        assertEquals(ExtraKeyDirection.NORTH_EAST, subKey.swipeDirection);
    }

    @Test
    public void flatCornerSwipeActivatesCornerAndSlidesSmoothlyAcrossEastToSouthEast() throws JSONException {
        ExtraKeysInfo info = new ExtraKeysInfo(
            "[[{key: 'BKSP', nw: 'HOME', up: 'DEL', ne: 'END', sw: 'PGUP', se: 'PGDN'}]]",
            "default", ExtraKeysConstants.CONTROL_CHARS_ALIASES);
        ExtraKeyButton bksp = info.getMatrix()[0][0];

        ExtraKeySwipeTracker tracker = new ExtraKeySwipeTracker(16f, 10f, 3.0f);
        tracker.onDown(50f, 50f);

        // 20-degree flat NE swipe activates NE directly.
        assertEquals(ExtraKeyDirection.NORTH_EAST, tracker.onMove(65f, 44.5f, bksp).activeDirection);

        // Sliding vertically across East switches cleanly to SE without a dead zone.
        ExtraKeySwipeTracker.MoveResult se = tracker.onMove(65f, 52f, bksp);
        assertEquals(ExtraKeyDirection.SOUTH_EAST, se.activeDirection);
        assertTrue(se.directionChanged);

        // Sliding back to center cancels sub-key and restores primary tap.
        assertNull(tracker.onMove(52f, 51f, bksp).activeDirection);
        ExtraKeySwipeTracker.ReleaseResult centerTap = tracker.finish();
        assertTrue(centerTap.firePrimaryClick);
        assertNull(centerTap.swipeDirection);

        // With horizontal yielding disabled (multi-touch chording), shallow horizontal snaps to corner.
        tracker.onDown(50f, 50f);
        assertEquals(ExtraKeyDirection.NORTH_EAST, tracker.onMove(70f, 49f, bksp, false).activeDirection);
        ExtraKeySwipeTracker.ReleaseResult chord = tracker.finish();
        assertFalse(chord.firePrimaryClick);
        assertEquals(ExtraKeyDirection.NORTH_EAST, chord.swipeDirection);
    }

    @Test
    public void swipingIntoUnmappedDirectionCancelsSilentlyWithoutPrimaryClick() throws JSONException {
        ExtraKeysInfo info = new ExtraKeysInfo(
            "[[{key: 'LEFT', up: {macro: 'CTRL LEFT', display: 'C-←'}}]]",
            "default", ExtraKeysConstants.CONTROL_CHARS_ALIASES);
        ExtraKeyButton left = info.getMatrix()[0][0];

        ExtraKeySwipeTracker tracker = new ExtraKeySwipeTracker(16f, 10f, 3.0f);
        tracker.onDown(50f, 50f);
        assertNull(tracker.onMove(50f, 72f, left).activeDirection);

        ExtraKeySwipeTracker.ReleaseResult release = tracker.finish();
        assertFalse(release.firePrimaryClick);
        assertNull(release.swipeDirection);
    }
}
