package com.termux.app;

import android.app.Application;

import com.termux.shared.shell.command.ExecutionCommand;
import com.termux.shared.termux.shell.TermuxShellManager;
import com.termux.shared.termux.shell.command.runner.terminal.TermuxSession;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalSessionClient;

import org.robolectric.Robolectric;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.util.ReflectionHelpers;

import java.lang.reflect.Constructor;
import java.nio.charset.StandardCharsets;

/** Real service sessions and emulators, without starting a native PTY or installing a bootstrap. */
final class TerminalSessionTestFixture {
    final Application app = RuntimeEnvironment.getApplication();
    final TermuxService service = Robolectric.buildService(TermuxService.class).get();
    final TermuxShellManager shells = new TermuxShellManager(app);

    TerminalSessionTestFixture() {
        ReflectionHelpers.setField(service, "mShellManager", shells);
    }

    TerminalSession session() throws Exception {
        TerminalSessionClient client = service.getTermuxTerminalSessionClient();
        TerminalSession session = new TerminalSession("/unused", "/", new String[0], new String[0], 100, client);
        Constructor<TermuxSession> constructor = TermuxSession.class.getDeclaredConstructor(TerminalSession.class,
            ExecutionCommand.class, TermuxSession.TermuxSessionClient.class, boolean.class);
        constructor.setAccessible(true);
        shells.mTermuxSessions.add(constructor.newInstance(session, new ExecutionCommand(), service, false));
        ReflectionHelpers.setField(session, "mEmulator", new TerminalEmulator(session, 20, 4, 13, 15, 100, client));
        return session;
    }

    static void emit(TerminalSession session, String output) {
        byte[] bytes = output.getBytes(StandardCharsets.UTF_8);
        session.getEmulator().append(bytes, bytes.length);
    }

    static void exit(TerminalSession session, int status) {
        ReflectionHelpers.setField(session, "mShellExitStatus", status);
        ReflectionHelpers.setField(session, "mShellPid", -1);
        TerminalSessionClient client = ReflectionHelpers.getField(session, "mClient");
        client.onSessionFinished(session);
    }
}
