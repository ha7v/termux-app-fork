package com.termux.view.textselection;

import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Rect;
import android.os.Build;
import android.view.ActionMode;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;

import androidx.annotation.Nullable;

import com.termux.terminal.TerminalBuffer;
import com.termux.terminal.TerminalBuffer.ResizeAnchor;
import com.termux.view.R;
import com.termux.view.TerminalView;

public class TextSelectionCursorController implements CursorController {

    private final TerminalView terminalView;
    private final TextSelectionHandleView mStartHandle, mEndHandle;
    private String mStoredSelectedText;
    private boolean mIsSelectingText = false;

    private final int mHandleHeight;
    private int mSelX1 = -1, mSelX2 = -1, mSelY1 = -1, mSelY2 = -1;
    private int mDragAnchorX1 = -1, mDragAnchorY1, mDragAnchorX2, mDragAnchorY2;
    /** Only word lookup infers a join from a full row; manual ranges preserve hard newlines. */
    private boolean mJoinFullLines;

    private ActionMode mActionMode;
    public final int ACTION_COPY = 1;
    public final int ACTION_PASTE = 2;
    public final int ACTION_MORE = 3;

    public TextSelectionCursorController(TerminalView terminalView) {
        this.terminalView = terminalView;
        mStartHandle = new TextSelectionHandleView(terminalView, this, TextSelectionHandleView.LEFT);
        mEndHandle = new TextSelectionHandleView(terminalView, this, TextSelectionHandleView.RIGHT);

        mHandleHeight = Math.max(mStartHandle.getHandleHeight(), mEndHandle.getHandleHeight());
    }

    @Override
    public void show(MotionEvent event) {
        setInitialTextSelectionPosition(event);
        finishDragSelection();
    }

    @Override
    public boolean hide() {
        if (!isActive()) return false;
        mStartHandle.hide();
        mEndHandle.hide();

        if (mActionMode != null) {
            mActionMode.finish();
            mActionMode = null;
        }

        mSelX1 = mSelY1 = mSelX2 = mSelY2 = -1;
        mDragAnchorX1 = -1;
        mIsSelectingText = false;

        return true;
    }

    @Override
    public void render() {
        if (!isActive()) return;

        mStartHandle.positionAtCursor(mSelX1, mSelY1, false);
        mEndHandle.positionAtCursor(mSelX2, mSelY2, false);

        if (mActionMode != null) {
            mActionMode.invalidate();
        }
    }

    public void setInitialTextSelectionPosition(MotionEvent event) {
        int[] cell = terminalView.getColumnAndRow(event, true);
        beginDragSelection(cell[0], cell[1]);
    }

    /** Start a hold at a joined word, or a single cell on whitespace. */
    public void beginDragSelection(int col, int row) {
        if (terminalView.mEmulator == null) return;
        TerminalBuffer screen = terminalView.mEmulator.getScreen();
        col = Math.max(0, Math.min(col, terminalView.mEmulator.mColumns - 1));
        row = Math.max(-screen.getActiveTranscriptRows(), Math.min(row, terminalView.mEmulator.mRows - 1));
        int[] bounds = screen.getWordBoundsAtLocation(col, row);
        if (bounds == null) {
            beginCharDragSelection(col, row);
        } else {
            setDragSelection(bounds[0], bounds[1], bounds[2], bounds[3]);
            rememberDragAnchor();
        }
    }

    /** Character-granular anchor for external mouse drags. */
    public void beginCharDragSelection(int col, int row) {
        if (terminalView.mEmulator == null) return;
        setDragSelection(col, row, col, row);
        rememberDragAnchor();
    }

    private void rememberDragAnchor() {
        mDragAnchorX1 = mSelX1;
        mDragAnchorY1 = mSelY1;
        mDragAnchorX2 = mSelX2;
        mDragAnchorY2 = mSelY2;
        mJoinFullLines = mSelY1 != mSelY2;
    }

    /** Keep the entire anchor, including both ends of a wrapped word, when reversing direction. */
    public void updateAnchoredDragSelection(int col, int row) {
        if (terminalView.mEmulator == null || mDragAnchorX1 < 0) return;
        if (row < mDragAnchorY1 || (row == mDragAnchorY1 && col < mDragAnchorX1)) {
            setDragSelection(col, row, mDragAnchorX2, mDragAnchorY2);
        } else if (row > mDragAnchorY2 || (row == mDragAnchorY2 && col > mDragAnchorX2)) {
            setDragSelection(mDragAnchorX1, mDragAnchorY1, col, row);
        } else {
            setDragSelection(mDragAnchorX1, mDragAnchorY1, mDragAnchorX2, mDragAnchorY2);
            mJoinFullLines = mDragAnchorY1 != mDragAnchorY2;
        }
    }

    /**
     * Set a character-level selection during a hold-and-drag gesture, without activating the handles
     * or the floating toolbar until the finger is lifted.
     */
    public void setDragSelection(int x1, int y1, int x2, int y2) {
        if (terminalView.mEmulator == null) return;
        if (!hasSelection()) terminalView.onTextSelectionStarted();
        TerminalBuffer screen = terminalView.mEmulator.getScreen();
        final int minY = -screen.getActiveTranscriptRows();
        final int maxY = terminalView.mEmulator.mRows - 1;
        final int maxX = terminalView.mEmulator.mColumns - 1;

        y1 = Math.max(minY, Math.min(y1, maxY));
        y2 = Math.max(minY, Math.min(y2, maxY));
        x1 = Math.max(0, Math.min(x1, maxX));
        x2 = Math.max(0, Math.min(x2, maxX));

        // Normalize so that (x1, y1) is the start of the selection.
        if (y1 > y2 || (y1 == y2 && x1 > x2)) {
            int t = x1; x1 = x2; x2 = t;
            t = y1; y1 = y2; y2 = t;
        }

        mJoinFullLines = false;
        mSelX1 = screen.getRow(y1).snapToGlyphStart(x1);
        mSelY1 = y1;
        mSelX2 = screen.getRow(y2).snapToGlyphEnd(x2);
        mSelY2 = y2;
        terminalView.invalidate();
    }

    /** Activate the selection set by {@link #setDragSelection}: show handles and the toolbar. */
    public void finishDragSelection() {
        // mSelY1 is negative for a selection that starts in the transcript, so only mSelX1 (always
        // non-negative after setDragSelection) is a reliable "not set" sentinel.
        if (mSelX1 < 0) return;
        mDragAnchorX1 = -1;
        mStartHandle.positionAtCursor(mSelX1, mSelY1, true);
        mEndHandle.positionAtCursor(mSelX2, mSelY2, true);
        setActionModeCallBacks();
        mIsSelectingText = true;
        terminalView.invalidate();
    }

    /** Discard a drag selection that was never activated, e.g. when a second finger goes down. */
    public void cancelDragSelection() {
        if (mIsSelectingText) return;
        mSelX1 = mSelY1 = mSelX2 = mSelY2 = -1;
        mDragAnchorX1 = -1;
        terminalView.invalidate();
    }
    
    public void setActionModeCallBacks() {
        final ActionMode.Callback callback = new ActionMode.Callback() {
            @Override
            public boolean onCreateActionMode(ActionMode mode, Menu menu) {
                int show = MenuItem.SHOW_AS_ACTION_IF_ROOM | MenuItem.SHOW_AS_ACTION_WITH_TEXT;

                ClipboardManager clipboard = (ClipboardManager) terminalView.getContext().getSystemService(Context.CLIPBOARD_SERVICE);
                menu.add(Menu.NONE, ACTION_COPY, Menu.NONE, R.string.copy_text).setShowAsAction(show);
                menu.add(Menu.NONE, ACTION_PASTE, Menu.NONE, R.string.paste_text).setEnabled(clipboard != null && clipboard.hasPrimaryClip()).setShowAsAction(show);
                menu.add(Menu.NONE, ACTION_MORE, Menu.NONE, R.string.text_selection_more);
                return true;
            }

            @Override
            public boolean onPrepareActionMode(ActionMode mode, Menu menu) {
                return false;
            }

            @Override
            public boolean onActionItemClicked(ActionMode mode, MenuItem item) {
                if (!isActive()) {
                    // Fix issue where the dialog is pressed while being dismissed.
                    return true;
                }

                switch (item.getItemId()) {
                    case ACTION_COPY:
                        terminalView.copySelectionToClipboard();
                        break;
                    case ACTION_PASTE:
                        terminalView.stopTextSelectionMode();
                        terminalView.mTermSession.onPasteTextFromClipboard();
                        break;
                    case ACTION_MORE:
                        // We first store the selected text in case TerminalViewClient needs the
                        // selected text before MORE button was pressed since we are going to
                        // stop selection mode
                        mStoredSelectedText = getSelectedText();
                        // The text selection needs to be stopped before showing context menu,
                        // otherwise handles will show above popup
                        terminalView.stopTextSelectionMode();
                        terminalView.showContextMenu();
                        break;
                }

                return true;
            }

            @Override
            public void onDestroyActionMode(ActionMode mode) {
            }

        };

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            mActionMode = terminalView.startActionMode(callback);
            return;
        }

        //noinspection NewApi
        mActionMode = terminalView.startActionMode(new ActionMode.Callback2() {
            @Override
            public boolean onCreateActionMode(ActionMode mode, Menu menu) {
                return callback.onCreateActionMode(mode, menu);
            }

            @Override
            public boolean onPrepareActionMode(ActionMode mode, Menu menu) {
                return false;
            }

            @Override
            public boolean onActionItemClicked(ActionMode mode, MenuItem item) {
                return callback.onActionItemClicked(mode, item);
            }

            @Override
            public void onDestroyActionMode(ActionMode mode) {
                // Ignore.
            }

            @Override
            public void onGetContentRect(ActionMode mode, View view, Rect outRect) {
                int x1 = Math.round(mSelX1 * terminalView.mRenderer.getFontWidth());
                int x2 = Math.round(mSelX2 * terminalView.mRenderer.getFontWidth());
                int y1 = Math.round((mSelY1 - 1 - terminalView.getTopRow()) * terminalView.mRenderer.getFontLineSpacing());
                int y2 = Math.round((mSelY2 + 1 - terminalView.getTopRow()) * terminalView.mRenderer.getFontLineSpacing());

                if (x1 > x2) {
                    int tmp = x1;
                    x1 = x2;
                    x2 = tmp;
                }

                int terminalBottom = terminalView.getBottom();
                int top = y1 + mHandleHeight;
                int bottom = y2 + mHandleHeight;
                if (top > terminalBottom) top = terminalBottom;
                if (bottom > terminalBottom) bottom = terminalBottom;

                outRect.set(x1, top, x2, bottom);
            }
        }, ActionMode.TYPE_FLOATING);
    }

    @Override
    public void updatePosition(TextSelectionHandleView handle, int column, int row) {
        if (!isActive() || terminalView.mEmulator == null) return;
        final int topRow = terminalView.getTopRow();
        final int bottomRow = topRow + terminalView.mEmulator.mRows - 1;
        row = Math.max(topRow, Math.min(row, bottomRow));
        column = Math.max(0, Math.min(column, terminalView.mEmulator.mColumns - 1));
        TerminalBuffer screen = terminalView.mEmulator.getScreen();

        // The dragged endpoint cannot cross the stationary one. Keep inclusive bounds even
        // when both handles meet on opposite halves of the same glyph.
        if (handle == mStartHandle) {
            row = Math.min(row, mSelY2);
            if (row == mSelY2) column = Math.min(column, mSelX2);
            column = screen.getRow(row).snapToGlyphStart(column);
            if (mSelX1 == column && mSelY1 == row) return;
            mSelX1 = column;
            mSelY1 = row;
        } else {
            row = Math.max(row, mSelY1);
            if (row == mSelY1) column = Math.max(column, mSelX1);
            column = screen.getRow(row).snapToGlyphEnd(column);
            if (mSelX2 == column && mSelY2 == row) return;
            mSelX2 = column;
            mSelY2 = row;
        }
        mJoinFullLines = false;
        terminalView.invalidate();
    }

    /** Includes a drag whose handles have not been shown yet. Negative Y is valid history. */
    public boolean hasSelection() {
        return mSelX1 >= 0;
    }

    /** Selection endpoints, optional drag endpoints and a fallback for a clipped leading blank. */
    public ResizeAnchor[] getSelectionAnchorsForResize(int newColumns) {
        if (!hasSelection()) return null;
        boolean singleRow = mSelY1 == mSelY2;
        // A single-row range is clipped horizontally before reflow, as with the selection handles.
        if (singleRow && mSelX1 >= newColumns) return null;
        int endColumn = singleRow ? Math.min(mSelX2, newColumns - 1) : mSelX2;
        int count = mDragAnchorX1 >= 0 ? 4 : 2;
        ResizeAnchor[] anchors = new ResizeAnchor[singleRow ? count : count + 1];
        anchors[0] = new ResizeAnchor(mSelY1, mSelX1, false);
        anchors[1] = new ResizeAnchor(mSelY2, endColumn, true);
        if (mDragAnchorX1 >= 0) {
            anchors[2] = new ResizeAnchor(mDragAnchorY1, mDragAnchorX1, false);
            anchors[3] = new ResizeAnchor(mDragAnchorY2, mDragAnchorX2, true);
        }
        // The next selected source row may itself split or merge. Never guess its output row.
        if (!singleRow) anchors[count] = new ResizeAnchor(mSelY1 + 1, 0, false);
        return anchors;
    }

    /** Intersect the selection with the resized screen and history, including an unfinished drag. */
    public boolean onResize(ResizeAnchor[] anchors) {
        if (anchors == null) return false;
        ResizeAnchor start = anchors[0];
        if (!start.hasCell()) {
            if (mSelY1 == mSelY2) return false;
            start = anchors[anchors.length - 1];
            if (!start.hasCell()) return false;
        }
        mSelY1 = start.getRow();
        mSelX1 = start.getColumn();
        mSelY2 = anchors[1].getRow();
        mSelX2 = anchors[1].getColumn();
        if (mDragAnchorX1 >= 0) {
            // An active drag anchored on an omitted wide-wrap padding cell has no surviving cell
            // boundary to reverse across safely; cancel the unfinished drag instead of snapping.
            if (anchors[2].isOmittedPadding() || anchors[3].isOmittedPadding()) return false;
            mDragAnchorY1 = anchors[2].getRow();
            mDragAnchorX1 = anchors[2].getColumn();
            mDragAnchorY2 = anchors[3].getRow();
            mDragAnchorX2 = anchors[3].getColumn();
        }
        TerminalBuffer screen = terminalView.mEmulator.getScreen();
        final int minY = -screen.getActiveTranscriptRows();
        final int maxY = terminalView.mEmulator.mRows - 1;
        final int maxX = terminalView.mEmulator.mColumns - 1;
        if (mSelY1 > mSelY2 || (mSelY1 == mSelY2 && mSelX1 > mSelX2) || mSelY2 < minY || mSelY1 > maxY) return false;

        if (mSelY1 < minY) {
            mSelY1 = minY;
            mSelX1 = 0;
        }
        if (mSelY2 > maxY) {
            mSelY2 = maxY;
            mSelX2 = maxX;
        } else {
            mSelX2 = Math.min(mSelX2, maxX);
        }
        mSelX1 = screen.getRow(mSelY1).snapToGlyphStart(mSelX1);
        mSelX2 = screen.getRow(mSelY2).snapToGlyphEnd(mSelX2);
        if (mDragAnchorX1 >= 0) {
            // Clip the two anchor endpoints independently. A whole anchor that falls off
            // either edge collapses to the surviving selection endpoint.
            if (mDragAnchorY1 < mSelY1) {
                mDragAnchorY1 = mSelY1;
                mDragAnchorX1 = mSelX1;
            } else if (mDragAnchorY1 > mSelY2) {
                mDragAnchorY1 = mSelY2;
                mDragAnchorX1 = mSelX2;
            }
            if (mDragAnchorY2 < mSelY1) {
                mDragAnchorY2 = mSelY1;
                mDragAnchorX2 = mSelX1;
            } else if (mDragAnchorY2 > mSelY2) {
                mDragAnchorY2 = mSelY2;
                mDragAnchorX2 = mSelX2;
            }
            mDragAnchorX1 = screen.getRow(mDragAnchorY1).snapToGlyphStart(Math.min(mDragAnchorX1, maxX));
            mDragAnchorX2 = screen.getRow(mDragAnchorY2).snapToGlyphEnd(Math.min(mDragAnchorX2, maxX));
        }
        return true;
    }

    /** Follow one full-width ring rotation. Return false if the selection split or was evicted. */
    public boolean onScroll(int top, int bottom) {
        int shift = 1;
        if (mSelY2 >= 0) {
            // A fixed header or footer keeps its external coordinates.
            if ((mSelY1 >= 0 && mSelY2 < top) || mSelY1 >= bottom) return true;
            if (mSelY2 >= bottom || (top > 0 && mSelY1 < top)) return false;
            if (top > 0 && mSelY1 == top) {
                // The first scrolling row jumps over the header to -1. It cannot stay
                // contiguous with any other selected screen row.
                if (mSelY2 != top) return false;
                shift = top + 1;
            }
        }
        // On the alternate screen the first scrolling row is overwritten (no history).
        if (mSelY1 - shift < -terminalView.mEmulator.getScreen().getActiveTranscriptRows()) return false;
        mSelY1 -= shift;
        mSelY2 -= shift;
        if (mDragAnchorX1 >= 0) {
            mDragAnchorY1 -= shift;
            mDragAnchorY2 -= shift;
        }
        return true;
    }

    public boolean onTouchEvent(MotionEvent event) {
        return false;
    }

    @Override
    public void onTouchModeChanged(boolean isInTouchMode) {
        // Android leaves touch mode before delivering hardware keys. TerminalView.onKeyDown
        // must get the selection first so Ctrl+C copies instead of interrupting the process.
    }

    @Override
    public void onDetached() {
    }

    @Override
    public boolean isActive() {
        return mIsSelectingText;
    }

    public void getSelectors(int[] sel) {
        if (sel == null || sel.length != 4) {
            return;
        }

        sel[0] = mSelY1;
        sel[1] = mSelY2;
        sel[2] = mSelX1;
        sel[3] = mSelX2;
    }

    /** Get the currently selected text. */
    public String getSelectedText() {
        return terminalView.mEmulator.getScreen().getSelectedText(mSelX1, mSelY1, mSelX2, mSelY2, true, mJoinFullLines);
    }

    /** Snapshot the currently selected text before stopping selection to open the context menu. */
    public void storeSelectedText() {
        if (isActive()) {
            mStoredSelectedText = getSelectedText();
        }
    }

    /** Get the selected text stored before "MORE" button was pressed on the context menu. */
    @Nullable
    public String getStoredSelectedText() {
        return mStoredSelectedText;
    }

    /** Unset the selected text stored before "MORE" button was pressed on the context menu. */
    public void unsetStoredSelectedText() {
        mStoredSelectedText = null;
    }

    public ActionMode getActionMode() {
        return mActionMode;
    }

    /**
     * @return true if this controller is currently used to move the start selection.
     */
    public boolean isSelectionStartDragged() {
        return mStartHandle.isDragging();
    }

    /**
     * @return true if this controller is currently used to move the end selection.
     */
    public boolean isSelectionEndDragged() {
        return mEndHandle.isDragging();
    }

}
