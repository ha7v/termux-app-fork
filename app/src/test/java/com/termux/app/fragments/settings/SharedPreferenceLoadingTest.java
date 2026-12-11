package com.termux.app.fragments.settings;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.app.Application;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;

import com.termux.shared.settings.preferences.SharedPreferenceUtils;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.File;
import java.io.FileWriter;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class, sdk = 28)
public class SharedPreferenceLoadingTest {
    /** Mode changes reuse one object. A public read waits for its pending load. */
    private static final class ReloadContext extends ContextWrapper {
        final CountDownLatch firstReloadRequested = new CountDownLatch(1);
        final CountDownLatch allowFirstReload = new CountDownLatch(1);
        final AtomicBoolean loading = new AtomicBoolean(true);
        final SharedPreferences preferences = (SharedPreferences) Proxy.newProxyInstance(
            SharedPreferences.class.getClassLoader(), new Class<?>[]{SharedPreferences.class}, (proxy, method, args) -> {
                switch (method.getName()) {
                    case "contains":
                        loading.set(false);
                        return false;
                    case "getAll":
                        loading.set(false);
                        return Collections.emptyMap();
                    default:
                        throw new AssertionError("Unexpected preference call: " + method.getName());
                }
            });

        ReloadContext(Context base) {
            super(base);
        }

        @Override
        public SharedPreferences getSharedPreferences(String name, int mode) {
            if ((mode & MODE_MULTI_PROCESS) != 0) {
                // Hold caller A between its readiness check and starting the reload.
                if (firstReloadRequested.getCount() != 0) {
                    firstReloadRequested.countDown();
                    try {
                        assertTrue("test did not release first reload", allowFirstReload.await(5, TimeUnit.SECONDS));
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError(e);
                    }
                }
                assertFalse("a prior load was not awaited", loading.getAndSet(true));
            }
            return preferences;
        }
    }

    @Test
    public void reloadWaitsForInitialAndInFlightLoadsWithoutAnotherOpenerOvertaking() throws Exception {
        ReloadContext context = new ReloadContext(RuntimeEnvironment.getApplication());
        FutureTask<SharedPreferences> first = new FutureTask<>(
            () -> SharedPreferenceUtils.getPrivateAndMultiProcessSharedPreferences(context, "controlled"));
        FutureTask<SharedPreferences> second = new FutureTask<>(
            () -> SharedPreferenceUtils.getPrivateAndMultiProcessSharedPreferences(context, "controlled"));
        Thread contender = new Thread(second, "second-preference-opener");
        new Thread(first, "first-preference-opener").start();
        try {
            assertTrue("first opener never requested reload", context.firstReloadRequested.await(5, TimeUnit.SECONDS));
            contender.start();
            awaitBlockedOrCompleted(contender, second);
            assertFalse("second opener overtook the first reload", second.isDone());
        } finally {
            context.allowFirstReload.countDown();
        }
        assertSame(context.preferences, first.get(5, TimeUnit.SECONDS));
        assertSame(context.preferences, second.get(5, TimeUnit.SECONDS));
    }

    private static void awaitBlockedOrCompleted(Thread contender, FutureTask<?> call) {
        // Release A only once B has actually reached the helper's monitor (or has escaped it).
        // The deadline bounds a hung test; no elapsed-time guess is used to assert serialization.
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!call.isDone()) {
            if (contender.getState() == Thread.State.BLOCKED) {
                StackTraceElement[] stack = contender.getStackTrace();
                if (stack.length > 0 && stack[0].getClassName().equals(SharedPreferenceUtils.class.getName())) return;
            }
            if (System.nanoTime() - deadline >= 0) fail("second opener did not reach the reload helper");
            Thread.yield();
        }
    }

    @Test
    public void reopeningStillReloadsExternalChangesIntoTheSharedInstance() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        String name = "external_preferences";
        SharedPreferences preferences = SharedPreferenceUtils.getPrivateAndMultiProcessSharedPreferences(context, name);
        assertTrue(preferences.edit().putInt("level", 3).commit());
        File file = new File(context.getApplicationInfo().dataDir, "shared_prefs/" + name + ".xml");
        // Simulate another process replacing this test's file with a different sized snapshot.
        try (FileWriter writer = new FileWriter(file)) {
            writer.write("<?xml version='1.0' encoding='utf-8'?><map><int name=\"level\" value=\"2024\" /></map>");
        }
        SharedPreferences reopened = SharedPreferenceUtils.getPrivateAndMultiProcessSharedPreferences(context, name);
        assertSame(preferences, reopened);
        assertEquals(2024, reopened.getInt("level", 1));
    }
}
