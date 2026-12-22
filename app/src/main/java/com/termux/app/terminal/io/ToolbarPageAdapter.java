package com.termux.app.terminal.io;

import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;

import androidx.annotation.NonNull;
import androidx.viewpager.widget.PagerAdapter;
import androidx.viewpager.widget.ViewPager;

import com.termux.R;
import com.termux.app.TermuxActivity;
import com.termux.app.terminal.TermuxTerminalViewClient;
import com.termux.shared.termux.extrakeys.ExtraKeysView;
import com.termux.shared.view.KeyboardUtils;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalSession;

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
                TerminalSession session = mActivity.getCurrentSession();
                if (session != null) {
                    if (session.hasChildProcess()) {
                        String textToSend = editText.getText().toString();
                        if (textToSend.length() == 0) {
                            // The empty input is the enter key.
                            session.write("\r");
                        } else {
                            // Send the text as a paste like the other paste paths do, so that
                            // programs that enabled bracketed paste mode receive it in one go.
                            TerminalEmulator emulator = session.getEmulator();
                            if (emulator != null) {
                                emulator.paste(textToSend);
                            } else {
                                session.write(textToSend);
                            }
                        }
                    } else if (session.hasExited()) {
                        mActivity.getTermuxTerminalSessionClient().removeFinishedSession(session);
                    } else {
                        return true; // Keep the draft while the session waits for its first layout.
                    }
                    editText.setText("");
                }
                return true;
            });
        }
        collection.addView(layout);
        return layout;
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
                // The flags that disable the soft keyboard may be set for the terminal view, but the
                // text input view can only be typed into if the window is IME focusable.
                KeyboardUtils.clearDisableSoftKeyboardFlags(mActivity);
                final EditText editText = mTerminalToolbarViewPager.findViewById(R.id.terminal_toolbar_text_input);
                if (editText != null) editText.requestFocus();
            }
        }
    }
}
