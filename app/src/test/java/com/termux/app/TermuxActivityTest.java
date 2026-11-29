package com.termux.app;

import com.termux.shared.termux.data.TermuxUrlUtils;

import org.junit.Assert;
import org.junit.Test;

import java.util.Collections;
import java.util.LinkedHashSet;

public class TermuxActivityTest {

    private void assertUrlsAre(String text, String... urls) {
        LinkedHashSet<String> expected = new LinkedHashSet<>();
        Collections.addAll(expected, urls);
        Assert.assertEquals(expected, TermuxUrlUtils.extractUrls(text));
    }

    @Test
    public void testExtractUrls() {
        assertUrlsAre("hello http://example.com world", "http://example.com");

        assertUrlsAre("http://example.com\nhttp://another.com", "http://example.com", "http://another.com");

        assertUrlsAre("hello http://example.com world and http://more.example.com with secure https://more.example.com",
            "http://example.com", "http://more.example.com", "https://more.example.com");

        assertUrlsAre("hello https://example.com/#bar https://example.com/foo#bar",
            "https://example.com/#bar", "https://example.com/foo#bar");
    }

    @Test
    public void testComputeEdgeGestureExclusionBounds() {
        // Standard portrait window (1080x2400) with 90px exclusion width, 600px max height, 72px status bar, 800px IME padding.
        int[] bounds = TermuxActivity.computeEdgeGestureExclusionBounds(1080, 2400, 72, 800, 90, 600);
        Assert.assertArrayEquals(new int[]{90, 990, 1000, 1600}, bounds);

        // Short visible content clamps exclusion top to paddingTop.
        int[] clampedTop = TermuxActivity.computeEdgeGestureExclusionBounds(1080, 1000, 100, 600, 90, 600);
        Assert.assertArrayEquals(new int[]{90, 990, 100, 400}, clampedTop);

        // Exclusion width wider than half the screen clamps cleanly to rootWidth / 2.
        int[] clampedWidth = TermuxActivity.computeEdgeGestureExclusionBounds(200, 1000, 0, 0, 150, 400);
        Assert.assertArrayEquals(new int[]{100, 100, 600, 1000}, clampedWidth);

        // Disabled (0px) or empty bounds return null so exclusion rects are cleared.
        Assert.assertNull(TermuxActivity.computeEdgeGestureExclusionBounds(1080, 2400, 0, 0, 0, 600));
        Assert.assertNull(TermuxActivity.computeEdgeGestureExclusionBounds(0, 2400, 0, 0, 90, 600));
        Assert.assertNull(TermuxActivity.computeEdgeGestureExclusionBounds(1080, 400, 400, 0, 90, 600));
    }

}
