package com.termux.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.webkit.MimeTypeMap;

import com.termux.filepicker.TermuxDocumentsProvider;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

import java.io.File;
import java.util.Locale;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class, sdk = 28)
public class MimeTypeLocaleTest {
    @Rule
    public final TemporaryFolder files = new TemporaryFolder();

    private Locale previousLocale;

    @Before
    public void useTurkishLocale() {
        previousLocale = Locale.getDefault();
        Locale.setDefault(new Locale("tr", "TR"));
        // Robolectric's MIME map starts empty; use the platform's lowercase extension keys.
        Shadows.shadowOf(MimeTypeMap.getSingleton()).addExtensionMimeTypMapping("gif", "image/gif");
        Shadows.shadowOf(MimeTypeMap.getSingleton()).addExtensionMimeTypMapping("tiff", "image/tiff");
    }

    @After
    public void restoreLocale() {
        Locale.setDefault(previousLocale);
    }

    @Test
    public void openingAndSharingUppercaseExtensionsKeepsTheirMimeTypes() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        TermuxOpenReceiver receiver = new TermuxOpenReceiver();
        File file = files.newFile("picture.GIF");
        for (String action : new String[]{Intent.ACTION_VIEW, Intent.ACTION_SEND}) {
            receiver.onReceive(context, new Intent(action, Uri.fromFile(file)));
            Intent launched = Shadows.shadowOf(RuntimeEnvironment.getApplication()).getNextStartedActivity();
            assertNotNull(launched);
            assertEquals(action, launched.getAction());
            assertEquals("image/gif", launched.getType());
        }

        Intent explicitType = new Intent(Intent.ACTION_VIEW, Uri.fromFile(file));
        explicitType.putExtra("content-type", "application/custom");
        receiver.onReceive(context, explicitType);
        assertEquals("application/custom", Shadows.shadowOf(RuntimeEnvironment.getApplication())
            .getNextStartedActivity().getType());
    }

    @Test
    public void sharedContentProviderRecognizesUppercaseExtensions() {
        TermuxOpenReceiver.ContentProvider provider = new TermuxOpenReceiver.ContentProvider();
        assertEquals("image/gif", provider.getType(Uri.parse("content://test/picture.GIF")));
        assertEquals("image/tiff", provider.getType(Uri.parse("content://test/picture.TIFF")));
        assertNull(provider.getType(Uri.parse("content://test/picture.unknown")));
    }

    @Test
    public void documentProviderRecognizesUppercaseExtensionsAndKeepsItsFallback() throws Exception {
        TermuxDocumentsProvider provider = new TermuxDocumentsProvider();
        assertEquals("image/gif", provider.getDocumentType(files.newFile("picture.GIF").getPath()));
        assertEquals("image/tiff", provider.getDocumentType(files.newFile("picture.TIFF").getPath()));
        assertEquals("application/octet-stream",
            provider.getDocumentType(files.newFile("picture.unknown").getPath()));
    }
}
