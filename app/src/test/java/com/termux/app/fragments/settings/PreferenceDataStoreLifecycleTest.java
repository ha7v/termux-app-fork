package com.termux.app.fragments.settings;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;

import androidx.preference.PreferenceDataStore;

import com.termux.shared.settings.preferences.AppSharedPreferences;
import com.termux.shared.termux.TermuxConstants;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class, sdk = 28)
public class PreferenceDataStoreLifecycleTest {
    private static final String PREFIX = "com.termux.app.fragments.settings.";
    private static final String[] STORES = {
        "TermuxPreferencesDataStore", "TermuxAPIPreferencesDataStore", "TermuxFloatPreferencesDataStore",
        "TermuxTaskerPreferencesDataStore", "TermuxWidgetPreferencesDataStore",
        "termux.DebuggingPreferencesDataStore", "termux_api.DebuggingPreferencesDataStore",
        "termux_float.DebuggingPreferencesDataStore", "termux_tasker.DebuggingPreferencesDataStore",
        "termux_widget.DebuggingPreferencesDataStore"
    };

    @Before
    public void installPluginPackages() throws Exception {
        resetSingletons();
        for (String name : new String[]{TermuxConstants.TERMUX_API_PACKAGE_NAME,
            TermuxConstants.TERMUX_FLOAT_PACKAGE_NAME, TermuxConstants.TERMUX_TASKER_PACKAGE_NAME,
            TermuxConstants.TERMUX_WIDGET_PACKAGE_NAME}) {
            PackageInfo info = new PackageInfo();
            info.packageName = name;
            info.applicationInfo = new ApplicationInfo();
            info.applicationInfo.packageName = name;
            // These plugins target modern Android. A default of 0 enables the framework's
            // pre-Honeycomb reload-on-every-open compatibility path, even for MODE_PRIVATE.
            info.applicationInfo.targetSdkVersion = 28;
            info.applicationInfo.dataDir = RuntimeEnvironment.getApplication()
                .getDir(name, Context.MODE_PRIVATE).getAbsolutePath();
            Shadows.shadowOf(RuntimeEnvironment.getApplication().getPackageManager()).installPackage(info);
        }
    }

    @After
    public void resetSingletons() throws Exception {
        for (String name : STORES) {
            Field instance = Class.forName(PREFIX + name).getDeclaredField("mInstance");
            instance.setAccessible(true);
            instance.set(null, null);
        }
    }

    private static PreferenceDataStore store(String name, Context context) throws Exception {
        Method factory = Class.forName(PREFIX + name).getDeclaredMethod("getInstance", Context.class);
        factory.setAccessible(true);
        return (PreferenceDataStore) factory.invoke(null, context);
    }

    private static void assertNoActivityContext(String name, Context context) {
        while (context != null) {
            assertFalse(name + " retains an Activity", context instanceof Activity);
            if (!(context instanceof ContextWrapper)) break;
            Context base = ((ContextWrapper) context).getBaseContext();
            if (base == context) break;
            context = base;
        }
    }

    private static void assertStoreDoesNotRetainActivity(String name, PreferenceDataStore store) throws Exception {
        for (Field field : store.getClass().getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers())) continue;
            field.setAccessible(true);
            Object value = field.get(store);
            if (value instanceof Context) assertNoActivityContext(name, (Context) value);
            if (value instanceof AppSharedPreferences) {
                assertNoActivityContext(name + " preferences", ((AppSharedPreferences) value).getContext());
            }
        }
    }

    @Test
    public void allSettingsSingletonsReleaseTheirCreatingActivity() throws Exception {
        ActivityController<Activity> first = Robolectric.buildActivity(Activity.class).create();
        PreferenceDataStore[] stores = new PreferenceDataStore[STORES.length];
        for (int i = 0; i < STORES.length; i++) stores[i] = store(STORES[i], first.get());
        first.destroy();

        ActivityController<Activity> second = Robolectric.buildActivity(Activity.class).create();
        try {
            for (int i = 0; i < STORES.length; i++) {
                assertNotNull(STORES[i], stores[i]);
                assertSame(STORES[i], stores[i], store(STORES[i], second.get()));
                assertStoreDoesNotRetainActivity(STORES[i], stores[i]);
            }
        } finally {
            second.destroy();
        }
    }

    @Test
    public void debugPreferencesKeepWorkingAfterActivityRecreation() throws Exception {
        ActivityController<Activity> first = Robolectric.buildActivity(Activity.class).create();
        for (int i = 5; i < STORES.length; i++) {
            PreferenceDataStore store = store(STORES[i], first.get());
            store.putString("log_level", "3");
            assertEquals(STORES[i], "3", store.getString("log_level", null));
        }
        first.destroy();

        ActivityController<Activity> second = Robolectric.buildActivity(Activity.class).create();
        try {
            for (int i = 5; i < STORES.length; i++) {
                PreferenceDataStore store = store(STORES[i], second.get());
                assertEquals(STORES[i], "3", store.getString("log_level", null));
                store.putString("log_level", "2");
                assertEquals(STORES[i], "2", store.getString("log_level", null));
            }
        } finally {
            second.destroy();
        }
    }
}
