package com.termux.terminal;

import static org.junit.Assert.*;

import android.app.Application;

import com.termux.shared.termux.terminal.TermuxTerminalSessionClientBase;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.util.ReflectionHelpers;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Only the native PTY calls are shadowed; the waiter, queue and main-thread exit path are real. */
@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class, sdk = 33, shadows = TerminalSessionLifecycleTest.Pty.class)
public class TerminalSessionLifecycleTest {
    @Implements(value = JNI.class, isInAndroidSdk = false)
    public static class Pty {
        static int resizedFd, closedFd;
        static CountDownLatch shellExited;
        static long exitNanos;

        @Implementation protected static void __staticInitializer__() {}
        @Implementation protected static int waitFor(int pid) {
            exitNanos = System.nanoTime();
            shellExited.countDown();
            return 7;
        }
        @Implementation protected static void close(int fd) { closedFd = fd; }
        @Implementation protected static void setPtyWindowSize(int fd, int rows, int columns, int width, int height) {
            resizedFd = fd;
        }
    }

    @Test public void trailingOutputPrecedesCompletionEvenIfTheReaderNeverGetsEof() throws Exception {
        TerminalSession session = TerminalViewTestSession.create(80, 4);
        ReflectionHelpers.setField(session, "mTerminalFileDescriptor", 123456);
        session.updateSize(80, 4, 12, 20);
        assertEquals(123456, Pty.resizedFd);
        List<String> events = new ArrayList<>();
        session.updateTerminalSessionClient(new TermuxTerminalSessionClientBase() {
            @Override public void onNotification(TerminalSession source, TerminalNotification notification) {
                events.add(notification.getTitle());
            }
            @Override public void onSessionFinished(TerminalSession source) { events.add("finished"); }
        });

        // Act as the reader: supply the final bytes after waitFor, then stay alive like a reader
        // blocked on a slave PTY inherited by a grandchild. The waiter must finish independently.
        Pty.shellExited = new CountDownLatch(1);
        Thread waiter = session.new TermSessionWaiter(Thread.currentThread());
        waiter.start();
        try {
            assertTrue(Pty.shellExited.await(2, TimeUnit.SECONDS));
            byte[] tail = "last line\033]99;;done\033\\".getBytes(StandardCharsets.UTF_8);
            assertTrue(session.mProcessToTerminalIOQueue.write(tail, 0, tail.length));
            waiter.join(1000);
            assertFalse("exit waited for an inherited slave fd", waiter.isAlive());
            assertTrue("reader got no drain window", System.nanoTime() - Pty.exitNanos >= TimeUnit.MILLISECONDS.toNanos(80));
        } finally {
            waiter.interrupt();
            waiter.join(1000);
        }
        ShadowLooper.idleMainLooper();
        assertEquals(Arrays.asList("done", "finished"), events);
        assertEquals("last line\n[Process completed (code 7) - press Enter]", session.getEmulator().getScreen().getTranscriptText());
        assertEquals(123456, Pty.closedFd);
        assertEquals(-1, (int) ReflectionHelpers.getField(session, "mTerminalFileDescriptor"));

        Pty.resizedFd = Integer.MIN_VALUE;
        session.updateSize(40, 5, 10, 18);
        assertEquals(Integer.MIN_VALUE, Pty.resizedFd);
        assertEquals(40, session.getEmulator().mColumns);
        assertEquals(5, session.getEmulator().mRows);
    }
}
