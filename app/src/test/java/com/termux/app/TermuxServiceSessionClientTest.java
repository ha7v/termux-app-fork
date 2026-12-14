package com.termux.app;

import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.app.Application;

import com.termux.app.terminal.TermuxTerminalSessionActivityClient;
import com.termux.app.terminal.TermuxTerminalSessionServiceClient;
import com.termux.terminal.ITermImage;
import com.termux.terminal.TerminalBuffer;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalSessionClient;
import com.termux.terminal.TerminalSixel;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class)
public class TermuxServiceSessionClientTest {

    @Test
    public void unbindingAlsoReleasesActivityFromBothScreensAndInProgressImages() throws Exception {
        TerminalSessionTestFixture fixture = new TerminalSessionTestFixture();
        TermuxActivity activity = Robolectric.buildActivity(TermuxActivity.class).get();
        TermuxTerminalSessionActivityClient client = new TermuxTerminalSessionActivityClient(activity) {
            @Override public Integer getTerminalCursorStyle() { return TerminalEmulator.DEFAULT_TERMINAL_CURSOR_STYLE; }
        };
        fixture.service.setTermuxTerminalSessionClient(client);
        TerminalSession session = fixture.session();
        TerminalEmulator emulator = session.getEmulator();
        TerminalBuffer main = emulator.getScreen();
        TerminalSessionTestFixture.emit(session, "\033[?1049h\033]1337;MultipartFile=inline=1\007");
        TerminalBuffer alternate = emulator.getScreen();
        assertNotSame(main, alternate);
        ITermImage image = ReflectionHelpers.getField(emulator, "mITermImage");
        alternate.sixelStart(8, 8);
        TerminalSixel sixel = ReflectionHelpers.getField(alternate, "mTerminalSixel");
        assertSame(client, main.getClient());
        assertSame(client, alternate.getClient());
        assertSame(client, image.getClient());
        assertSame(client, ReflectionHelpers.getField(sixel, "mClient"));

        fixture.service.unsetTermuxTerminalSessionClient(client);
        TerminalSessionClient background = fixture.service.getTermuxTerminalSessionClient();
        assertNotSame(client, background);
        assertSame(background, main.getClient());
        assertSame(background, alternate.getClient());
        assertSame(background, image.getClient());
        assertSame(background, ReflectionHelpers.getField(sixel, "mClient"));
        assertSame(image, ReflectionHelpers.getField(emulator, "mITermImage"));
        assertSame(sixel, ReflectionHelpers.getField(alternate, "mTerminalSixel"));
    }

    @Test
    public void staleActivityDestroyDoesNotClobberNewerActivitySessionClient() {
        TermuxService service = new TermuxService();
        assertTrue(service.getTermuxTerminalSessionClient() instanceof TermuxTerminalSessionServiceClient);

        TermuxTerminalSessionActivityClient oldClient = new TermuxTerminalSessionActivityClient(null);
        TermuxTerminalSessionActivityClient newClient = new TermuxTerminalSessionActivityClient(null);

        // Old activity connects first, then finishes; new activity connects before old onDestroy().
        service.setTermuxTerminalSessionClient(oldClient);
        assertSame(oldClient, service.getTermuxTerminalSessionClient());

        service.setTermuxTerminalSessionClient(newClient);
        assertSame(newClient, service.getTermuxTerminalSessionClient());

        // Deferred onDestroy() of old activity must NOT overwrite newClient with ServiceClient.
        service.unsetTermuxTerminalSessionClient(oldClient);
        assertSame(newClient, service.getTermuxTerminalSessionClient());

        // Destroying the current owning activity unsets its client back to ServiceClient.
        service.unsetTermuxTerminalSessionClient(newClient);
        assertNotSame(newClient, service.getTermuxTerminalSessionClient());
        assertTrue(service.getTermuxTerminalSessionClient() instanceof TermuxTerminalSessionServiceClient);
    }

    @Test
    public void unconditionalUnbindResetsSessionClientToServiceClient() {
        TermuxService service = new TermuxService();
        TermuxTerminalSessionActivityClient activeClient = new TermuxTerminalSessionActivityClient(null);

        service.setTermuxTerminalSessionClient(activeClient);
        assertSame(activeClient, service.getTermuxTerminalSessionClient());

        service.unsetTermuxTerminalSessionClient();
        assertTrue(service.getTermuxTerminalSessionClient() instanceof TermuxTerminalSessionServiceClient);
    }
}
