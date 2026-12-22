package com.termux.app.terminal.io;

import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.viewpager.widget.PagerAdapter;
import androidx.viewpager.widget.ViewPager;

import com.termux.R;
import com.termux.app.TermuxActivity;
import com.termux.app.terminal.TermuxTerminalViewClient;
import com.termux.shared.termux.extrakeys.ExtraKeysView;
import com.termux.shared.view.KeyboardUtils;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalSession;
import com.termux.view.TerminalView;

/**
 * Adapter and page-selection focus handoff for the two-page terminal toolbar
 * (page 0: {@link ExtraKeysView}; page 1: single-line draft {@link EditText}).
 */
class ToolbarPageAdapter extends PagerAdapter {

    final TermuxActivity mActivity;
    String mSavedTextInput;

    ToolbarPageAdapter(TermuxActivity activity, String savedTextInput) {
        this.mActivity = activity;
        this.mSavedTextInput = savedTextInput;
    }

    /** A hidden pager may be saved again before it ever creates the text page. */
    @Nullable
    public String snapshotDraft(@Nullable ViewPager pager) {
        EditText input = pager == null ? null : pager.findViewById(R.id.terminal_toolbar_text_input);
        return input != null ? input.getText().toString() : mSavedTextInput;
    }

    @Override
    public int getCount() {
        return 2;
    }

    @Override
    public boolean isViewFromObject(@NonNull View view, @NonNull Object object) {
        return view == object;
    }

    @NonNull
    @Override
    public Object instantiateItem(@NonNull ViewGroup collection, int position) {
        LayoutInflater inflater = LayoutInflater.from(mActivity);
        View layout;
        if (position == 0) {
            layout = inflater.inflate(R.layout.view_terminal_toolbar_extra_keys, collection, false);
            ExtraKeysView extraKeysView = (ExtraKeysView) layout;
            extraKeysView.setExtraKeysViewClient(mActivity.getTermuxTerminalExtraKeys());
            mActivity.setExtraKeysView(extraKeysView);
            mActivity.configureAndReloadExtraKeysView(extraKeysView);

            // apply extra keys fix if enabled in prefs
            if (mActivity.getProperties().isUsingFullScreen() && mActivity.getProperties().isUsingFullScreenWorkAround()) {
                FullScreenWorkAround.apply(mActivity);
            }
        } else {
            layout = inflater.inflate(R.layout.view_terminal_toolbar_text_input, collection, false);
            final EditText editText = layout.findViewById(R.id.terminal_toolbar_text_input);
            if (mActivity.getTerminalToolbarTextColor() != 0)
                editText.setTextColor(mActivity.getTerminalToolbarTextColor());

            if (mSavedTextInput != null) {
                editText.setText(mSavedTextInput);
                mSavedTextInput = null;
            }

            editText.setOnEditorActionListener((v, actionId, event) -> {
                if (event != null) {
                    // Enter's UP and auto-repeat DOWNs follow the initial DOWN after the draft
                    // has been cleared. Reject them so holding Enter cannot execute an empty \r.
                    if (event.getAction() != KeyEvent.ACTION_DOWN || event.getRepeatCount() != 0) return true;
                } else if (actionId != EditorInfo.IME_ACTION_SEND && actionId != EditorInfo.IME_ACTION_DONE
                    && actionId != EditorInfo.IME_ACTION_GO && actionId != EditorInfo.IME_ACTION_UNSPECIFIED
                    && actionId != EditorInfo.IME_NULL) {
                    return true;
                }
                submitDraft(editText);
                return true;
            });
        }
        collection.addView(layout);
        // Restoring the selected page can notify the listener before ViewPager populates it.
        if (position == 1 && collection instanceof ViewPager && ((ViewPager) collection).getCurrentItem() == 1) {
            focusTextInput(mActivity, (ViewPager) collection);
        }
        return layout;
    }

    private void submitDraft(EditText editText) {
        TerminalSession session = mActivity.getCurrentSession();
        if (session == null) return;

        TerminalView terminalView = mActivity.getTerminalView();
        if (terminalView != null) {
            // Cancel any fling. A shortcut triggered by the IME flush can also switch sessions
            // (including A -> B -> A) or detach the view, advancing the input session epoch.
            long targetEpoch = terminalView.getInputSessionEpoch();
            terminalView.flushComposingText();
            if (mActivity.getCurrentSession() != session || terminalView.getInputSessionEpoch() != targetEpoch) return;
        }

        if (session.hasExited()) {
            mActivity.getTermuxTerminalSessionClient().removeFinishedSession(session);
            return; // Keep any draft for the next session.
        }
        if (!session.hasChildProcess()) return; // Still waiting for the first layout.

        String text = editText.getText().toString();
        if (text.isEmpty()) {
            session.tryWrite("\r");
            return;
        }
        TerminalEmulator emulator = session.getEmulator();
        boolean accepted = emulator != null ? emulator.tryPaste(text) : session.tryWrite(text);
        if (accepted) editText.setText("");
    }

    private static void focusTextInput(TermuxActivity activity, ViewPager pager) {
        if (pager.getVisibility() != View.VISIBLE) return;
        EditText input = pager.findViewById(R.id.terminal_toolbar_text_input);
        if (input == null) return;
        // The terminal page may have disabled IME focus for the whole window.
        KeyboardUtils.clearDisableSoftKeyboardFlags(activity);
        input.requestFocus();
    }

    @Override
    public void destroyItem(@NonNull ViewGroup collection, int position, @NonNull Object view) {
        collection.removeView((View) view);
    }

    static class PageChangeListener extends ViewPager.SimpleOnPageChangeListener {

        final TermuxActivity mActivity;
        final ViewPager mTerminalToolbarViewPager;

        PageChangeListener(TermuxActivity activity, ViewPager viewPager) {
            this.mActivity = activity;
            this.mTerminalToolbarViewPager = viewPager;
        }

        @Override
        public void onPageSelected(int position) {
            if (position == 0) {
                TermuxTerminalViewClient client = mActivity.getTermuxTerminalViewClient();
                if (client != null) {
                    client.onTerminalViewSelected();
                } else if (mActivity.getTerminalView() != null) {
                    mActivity.getTerminalView().requestFocus();
                }
            } else {
                ExtraKeysView extraKeysView = mActivity.getExtraKeysView();
                if (extraKeysView != null) extraKeysView.cancelActiveTouches();
                TermuxTerminalViewClient client = mActivity.getTermuxTerminalViewClient();
                if (client != null) client.cancelPendingShowSoftKeyboard();
                focusTextInput(mActivity, mTerminalToolbarViewPager);
            }
        }
    }
}
