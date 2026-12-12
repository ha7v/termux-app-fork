package com.termux.app.terminal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;

import com.termux.shared.logger.Logger;
import com.termux.shared.termux.terminal.TermuxTerminalSessionClientBase;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class, sdk = 28)
public class TerminalLogLevelTest {
    @Test
    public void terminalErrorsIncludeCausesOnlyAtTheRequestedLogLevel() {
        int previousLevel = Logger.getLogLevel();
        TermuxTerminalSessionClientBase client = new TermuxTerminalSessionClientBase();
        RuntimeException error = new RuntimeException("decode failed", new IllegalStateException("cause"));
        try {
            for (int level = Logger.LOG_LEVEL_OFF; level <= Logger.LOG_LEVEL_VERBOSE; level++) {
                Logger.setLogLevel(null, level);
                boolean debug = level >= Logger.LOG_LEVEL_DEBUG;
                boolean verbose = level >= Logger.LOG_LEVEL_VERBOSE;
                assertEquals(debug, client.hasLogLevelDebug());
                assertEquals(verbose, client.hasLogLevelVerbose());
                String debugMessage = com.termux.terminal.Logger.getThrowableStringForLogLevelDebug(client, error);
                String verboseMessage = com.termux.terminal.Logger.getThrowableStringForLogLevelVerbose(client, error);
                if (debug) assertTrue(debugMessage.contains("Caused by: java.lang.IllegalStateException: cause"));
                else assertEquals("decode failed", debugMessage);
                if (verbose) assertTrue(verboseMessage.contains("Caused by: java.lang.IllegalStateException: cause"));
                else assertEquals("decode failed", verboseMessage);
            }
            assertEquals("decode failed", com.termux.terminal.Logger.getThrowableStringForLogLevelVerbose(null, error));
            assertNull(com.termux.terminal.Logger.getThrowableStringForLogLevelVerbose(client, null));
        } finally {
            Logger.setLogLevel(null, previousLevel);
        }
    }
}
