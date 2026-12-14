package com.termux.app.terminal;

import android.app.Service;

import androidx.annotation.NonNull;

import com.termux.app.TermuxService;
import com.termux.shared.termux.shell.command.runner.terminal.TermuxSession;
import com.termux.shared.termux.terminal.TermuxTerminalSessionClientBase;
import com.termux.terminal.TerminalNotification;
import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalSessionClient;

/** The {@link TerminalSessionClient} implementation that may require a {@link Service} for its interface methods. */
public class TermuxTerminalSessionServiceClient extends TermuxTerminalSessionClientBase {

    private final TermuxService mService;

    public TermuxTerminalSessionServiceClient(TermuxService service) {
        this.mService = service;
    }

    @Override
    public void onSessionFinished(@NonNull TerminalSession session) {
        if (!mService.wantsToStop() && mService.shouldAutoCloseSession(session))
            mService.removeTermuxSession(session);
    }

    @Override
    public void onNotification(@NonNull TerminalSession session, TerminalNotification notification) {
        if (mService.getTerminalNotifications() != null)
            mService.getTerminalNotifications().post(session, notification);
    }

    @Override
    public void onNotificationClosed(@NonNull TerminalSession session, String id) {
        if (mService.getTerminalNotifications() != null)
            mService.getTerminalNotifications().withdraw(session, id);
    }

    @Override
    public void setTerminalShellPid(@NonNull TerminalSession terminalSession, int pid) {
        TermuxSession termuxSession = mService.getTermuxSessionForTerminalSession(terminalSession);
        if (termuxSession != null)
            termuxSession.getExecutionCommand().mPid = pid;
    }

}
