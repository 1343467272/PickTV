package com.fongmi.android.tv.offline;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.Gson;

import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

public class OfflineItemTest {

    private OfflineItem sample() {
        Map<String, String> headers = new HashMap<>();
        headers.put("Referer", "https://example.com");
        headers.put("User-Agent", "PickTV");
        return OfflineItem.create("庆余年", "第3集", 3, "https://cdn.example.com/e/3.m3u8",
                "application/x-mpegURL", "site_a", "line1", "https://example.com/ep3", "https://img/3.jpg", headers);
    }

    @Test
    public void jsonRoundTripPreservesMetadata() {
        Gson gson = new Gson();
        OfflineItem item = sample();
        OfflineItem restored = OfflineItem.fromBytes(gson, item.toBytes(gson));
        assertNotNull(restored);
        assertEquals("庆余年", restored.getTitle());
        assertEquals("第3集", restored.getEpisode());
        assertEquals(3, restored.getNumber());
        assertEquals("https://cdn.example.com/e/3.m3u8", restored.getUrl());
        assertEquals("application/x-mpegURL", restored.getMime());
        assertEquals("site_a", restored.getSite());
        assertEquals("line1", restored.getFlag());
        assertEquals("https://example.com/ep3", restored.getEpisodeUrl());
        assertEquals("https://img/3.jpg", restored.getPic());
        assertEquals("PickTV", restored.getHeaders().get("User-Agent"));
        assertEquals(item.getId(), restored.getId());
    }

    @Test
    public void idIsStableForTheSameEpisode() {
        String first = OfflineItem.buildId("site", "flag", "https://example.com/ep1", "https://cdn/1.mp4");
        String second = OfflineItem.buildId("site", "flag", "https://example.com/ep1", "https://cdn/1.mp4");
        assertEquals(first, second);
        assertTrue(first.matches("[0-9a-f]{32}"));
    }

    @Test
    public void idFallsBackToUrlWhenEpisodeUnknown() {
        String a = OfflineItem.buildId("site", "flag", "", "https://cdn/1.mp4");
        String b = OfflineItem.buildId("site", "flag", null, "https://cdn/2.mp4");
        assertTrue(!a.equals(b));
    }

    @Test
    public void displayNameCombinesTitleAndEpisode() {
        assertEquals("庆余年 · 第3集", sample().getDisplayName());
    }

    @Test
    public void nonHttpUrlIsNotDownloadable() {
        OfflineItem item = OfflineItem.create("t", "e", 1, "file:///tmp/x.mp4", null, null, null, null, null, null);
        assertTrue(!item.isDownloadable());
    }

    @Test
    public void corruptBytesDecodeToNull() {
        assertNull(OfflineItem.fromBytes(new Gson(), new byte[]{1, 2, 3}));
        assertNull(OfflineItem.fromJson(new Gson(), ""));
    }
}
