package com.termux.app.fragments.settings;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;

import com.termux.shared.settings.preferences.SharedPreferenceUtils;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.RealObject;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.util.ReflectionHelpers;

import java.io.File;
import java.io.FileWriter;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class, sdk = 28)
public class SharedPreferenceLoadingTest {
    private static final String COLD_FILE = "controlled_cold_preferences";
    private static CountDownLatch loadAllowed;

    @Before
    public void holdInitialLoad() {
        loadAllowed = new CountDownLatch(1);
    }

    /** Hold the real initial disk load until the caller makes a blocking public read. */
    @Implements(className = "android.app.SharedPreferencesImpl", isInAndroidSdk = false)
    public static class ControlledLoad {
        @RealObject private Object preferences;

        @Implementation
        protected void loadFromDisk() throws Exception {
            File file = ReflectionHelpers.getField(preferences, "mFile");
            if (file.getName().equals(COLD_FILE + ".xml")) {
                assertTrue("initial read was not released", loadAllowed.await(5, TimeUnit.SECONDS));
            }
            callLoadFromDisk(preferences);
        }

        @SuppressWarnings("unchecked")
        private static void callLoadFromDisk(Object preferences) {
            Shadow.directlyOn(preferences, (Class<Object>) preferences.getClass(), "loadFromDisk");
        }
    }

    @Test
    @Config(shadows = ControlledLoad.class)
    public void reloadWaitsForInitialLoadBeforeOpeningTheSameFileAgain() {
        Context context = new ContextWrapper(RuntimeEnvironment.getApplication()) {
            @Override
            public SharedPreferences getSharedPreferences(String name, int mode) {
                if ((mode & MODE_MULTI_PROCESS) != 0) {
                    SharedPreferences existing = super.getSharedPreferences(name, MODE_PRIVATE);
                    assertTrue("reload must not overlap an unfinished initial load",
                        (Boolean) ReflectionHelpers.getField(existing, "mLoaded"));
                    return super.getSharedPreferences(name, mode);
                }
                SharedPreferences preferences = super.getSharedPreferences(name, mode);
                // Any public preference read/edit releases the held disk load, then waits for
                // it in the real framework. Merely opening a file must not release it.
                return (SharedPreferences) Proxy.newProxyInstance(SharedPreferences.class.getClassLoader(),
                    new Class<?>[]{SharedPreferences.class}, (proxy, method, args) -> {
                        loadAllowed.countDown();
                        try {
                            return method.invoke(preferences, args);
                        } catch (InvocationTargetException e) {
                            throw e.getCause();
                        }
                    });
            }
        };
        try {
            SharedPreferences preferences = SharedPreferenceUtils.getPrivateAndMultiProcessSharedPreferences(context, COLD_FILE);
            assertTrue(preferences.edit().putInt("level", 3).commit());
            assertEquals(3, preferences.getInt("level", 1));
        } finally {
            loadAllowed.countDown();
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
