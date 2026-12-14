package com.termux.app.terminal;

import android.annotation.SuppressLint;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.StyleSpan;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.TextView;

import androidx.annotation.NonNull;

import com.termux.R;
import com.termux.app.TermuxActivity;
import com.termux.shared.termux.shell.command.runner.terminal.TermuxSession;
import com.termux.terminal.TerminalSession;

import java.util.List;

public class TermuxSessionsListViewController extends ArrayAdapter<TermuxSession> implements AdapterView.OnItemClickListener, AdapterView.OnItemLongClickListener {

    final TermuxActivity mActivity;

    /**
     * The color of the title of a running session. Set from the terminal foreground color, since the
     * drawer uses the terminal colors instead of the app day/night theme, so that the session titles
     * stay readable whatever the terminal background color is.
     */
    private int mTextColor = Color.WHITE;

    private final StyleSpan boldSpan = new StyleSpan(Typeface.BOLD);
    private final StyleSpan italicSpan = new StyleSpan(Typeface.ITALIC);
    private boolean mTitleUpdatePending;

    public TermuxSessionsListViewController(TermuxActivity activity, List<TermuxSession> sessionList) {
        super(activity.getApplicationContext(), R.layout.item_terminal_sessions_list, sessionList);
        this.mActivity = activity;
    }

    /** Set the color of the title of a running session and redraw the list. */
    public void setTextColor(int textColor) {
        if (mTextColor == textColor) return;
        mTextColor = textColor;
        notifyDataSetChanged();
    }

    /** Multiple progress updates can arrive in a single read. Never delay a change in row count. */
    public void onTitleChanged() {
        if (mTitleUpdatePending) return;
        mTitleUpdatePending = true;
        mActivity.getDrawer().postOnAnimation(() -> {
            mTitleUpdatePending = false;
            if (mActivity.isVisible()) notifyDataSetChanged();
        });
    }

    /** Common label for session hints and drawer rows. */
    static String sessionTitle(int position, TerminalSession session) {
        String number = "[" + (position + 1) + "]";
        String name = session.mSessionName;
        String title = session.getTitle();
        String label = TextUtils.isEmpty(name) ? number : number + " " + name;
        if (TextUtils.isEmpty(title)) return label;
        return label + (TextUtils.isEmpty(name) ? " " : "\n") + title;
    }

    @SuppressLint("SetTextI18n")
    @NonNull
    @Override
    public View getView(int position, View convertView, @NonNull ViewGroup parent) {
        View sessionRowView = convertView;
        if (sessionRowView == null) {
            LayoutInflater inflater = mActivity.getLayoutInflater();
            sessionRowView = inflater.inflate(R.layout.item_terminal_sessions_list, parent, false);
        }

        TextView sessionTitleView = sessionRowView.findViewById(R.id.session_title);

        TerminalSession sessionAtRow = getItem(position).getTerminalSession();
        if (sessionAtRow == null) {
            sessionTitleView.setText("null session");
            return sessionRowView;
        }

        SpannableString label = new SpannableString(sessionTitle(position, sessionAtRow));
        int titleStart = label.length();
        String title = sessionAtRow.getTitle();
        if (!TextUtils.isEmpty(title)) {
            titleStart -= title.length();
            label.setSpan(italicSpan, titleStart, label.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        label.setSpan(boldSpan, 0, titleStart, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        sessionTitleView.setText(label);

        boolean exited = sessionAtRow.hasExited();

        if (!exited) {
            sessionTitleView.setPaintFlags(sessionTitleView.getPaintFlags() & ~Paint.STRIKE_THRU_TEXT_FLAG);
        } else {
            sessionTitleView.setPaintFlags(sessionTitleView.getPaintFlags() | Paint.STRIKE_THRU_TEXT_FLAG);
        }
        int color = !exited || sessionAtRow.getExitStatus() == 0 ? mTextColor : Color.RED;
        sessionTitleView.setTextColor(color);
        return sessionRowView;
    }

    @Override
    public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
        TermuxSession clickedSession = getItem(position);
        mActivity.getTermuxTerminalSessionClient().setCurrentSession(clickedSession.getTerminalSession());
        mActivity.getDrawer().closeDrawers();
    }

    @Override
    public boolean onItemLongClick(AdapterView<?> parent, View view, int position, long id) {
        final TermuxSession selectedSession = getItem(position);
        mActivity.getTermuxTerminalSessionClient().renameSession(selectedSession.getTerminalSession());
        return true;
    }

}
