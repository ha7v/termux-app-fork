package com.termux.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.content.Context;

import com.termux.shared.settings.properties.SharedProperties;
import com.termux.shared.termux.settings.properties.TermuxPropertyConstants;
import com.termux.shared.termux.settings.properties.TermuxSharedProperties;
import com.termux.shared.termux.settings.properties.TermuxSharedProperties.SharedPropertiesParserClient;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.File;
import java.io.FileWriter;
import java.util.Collections;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class, sdk = 28)
public class SharedPropertiesCacheTest {
    private static final String KEY = TermuxPropertyConstants.KEY_TERMINAL_CURSOR_BLINK_RATE;
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test public void readingOneKeyDoesNotCopyEitherMapAndSnapshotsAreDefensive() throws Exception {
        File file = folder.newFile();
        writeRate(file, 500);
        class CountingProperties extends SharedProperties {
            int snapshots;
            CountingProperties() {
                super(RuntimeEnvironment.getApplication(), file, Collections.singleton(KEY), new SharedPropertiesParserClient());
            }
            @Override public Properties getProperties(boolean cached) {
                if (cached) snapshots++;
                return super.getProperties(cached);
            }
            @Override public Map<String, Object> getInternalProperties() {
                snapshots++;
                return super.getInternalProperties();
            }
        }
        CountingProperties cache = new CountingProperties();
        cache.loadPropertiesFromDisk();
        cache.getInternalProperties().clear();
        cache.getProperties(true).clear();
        cache.snapshots = 0;
        for (int i = 0; i < 100; i++) {
            assertEquals(500, cache.getInternalProperty(KEY));
            assertEquals("500", cache.getProperty(KEY, true));
        }
        assertEquals(0, cache.snapshots);
        writeRate(file, 750);
        assertEquals("750", cache.getProperty(KEY, false));
        assertEquals("500", cache.getProperty(KEY, true));
    }

    @Test public void reloadPublishesOnlyAfterParsingAndRetainsTheLastSnapshotOnParserFailure() {
        class Parser extends SharedPropertiesParserClient {
            TermuxSharedProperties owner;
            boolean fail;
            int observed;
            int next = 400;
            @Override public Object getInternalPropertyValueFromValue(Context context, String key, String value) {
                // Simulate a reader in the middle of parsing, without relying on thread scheduling.
                if (owner != null) observed = owner.getTerminalCursorBlinkRate();
                if (fail) throw new IllegalArgumentException("bad property");
                return next;
            }
        }
        Parser parser = new Parser();
        parser.owner = new TermuxSharedProperties(RuntimeEnvironment.getApplication(), "test", Collections.emptyList(),
            Collections.singleton(KEY), parser) {};
        parser.next = 750;
        parser.owner.loadTermuxPropertiesFromDisk();
        assertEquals(400, parser.observed);
        assertEquals(750, parser.owner.getTerminalCursorBlinkRate());
        parser.fail = true;
        org.junit.Assert.assertThrows(IllegalArgumentException.class, parser.owner::loadTermuxPropertiesFromDisk);
        assertEquals(750, parser.owner.getTerminalCursorBlinkRate());
    }

    @Test public void missingFileReturnsNullOffMainThreadAndLeavesCachedValuesAlone() throws Exception {
        File file = folder.newFile();
        writeRate(file, 500);
        SharedProperties cache = new SharedProperties(RuntimeEnvironment.getApplication(), file,
            Collections.singleton(KEY), new SharedPropertiesParserClient());
        cache.loadPropertiesFromDisk();
        assertTrue(file.delete());
        FutureTask<String> read = new FutureTask<>(() -> cache.getProperty(KEY, false));
        new Thread(read, "uncached-property-read").start();
        assertNull(read.get(5, TimeUnit.SECONDS));
        assertEquals(500, cache.getInternalProperty(KEY));
    }

    @Test public void missingKeyAndExplicitNullRemainDistinct() {
        String shortcut = TermuxPropertyConstants.KEY_SHORTCUT_NEXT_SESSION;
        SharedProperties cache = new SharedProperties(RuntimeEnvironment.getApplication(), null,
            Collections.singleton(shortcut), new SharedPropertiesParserClient());
        cache.loadPropertiesFromDisk();
        assertNull(cache.getInternalProperty(shortcut, 42));
        assertEquals(42, cache.getInternalProperty("unknown", 42));
        assertNull(cache.getInternalProperty(null));
        assertNull(cache.getProperty(null, true));
    }

    private static void writeRate(File file, int value) throws Exception {
        try (FileWriter writer = new FileWriter(file)) {
            writer.write(KEY + "=" + value);
        }
    }
}
