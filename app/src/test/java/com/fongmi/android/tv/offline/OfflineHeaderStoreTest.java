package com.fongmi.android.tv.offline;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

public class OfflineHeaderStoreTest {

    @After
    public void tearDown() {
        OfflineHeaderStore.clear();
    }

    @Test
    public void exactUrlMatchWins() {
        Map<String, String> headers = new HashMap<>();
        headers.put("Referer", "https://a.example/");
        OfflineHeaderStore.put("https://cdn.example/video.m3u8", headers);
        assertEquals("https://a.example/", OfflineHeaderStore.headersFor("https://cdn.example/video.m3u8").get("Referer"));
    }

    @Test
    public void hlsSegmentsFallBackToOrigin() {
        Map<String, String> headers = new HashMap<>();
        headers.put("Referer", "https://a.example/");
        OfflineHeaderStore.put("https://cdn.example/live/master.m3u8", headers);
        // A segment on the same origin has no exact entry but must reuse the manifest headers.
        assertEquals("https://a.example/", OfflineHeaderStore.headersFor("https://cdn.example/seg/0001.ts").get("Referer"));
    }

    @Test
    public void explicitOriginAndNonDefaultPort() {
        Map<String, String> headers = new HashMap<>();
        headers.put("Cookie", "sid=1");
        OfflineHeaderStore.put("https://cdn.example:8443/a.m3u8", headers);
        assertEquals("sid=1", OfflineHeaderStore.headersFor("https://cdn.example:8443/seg.ts").get("Cookie"));
    }

    @Test
    public void unknownUrlYieldsEmptyMap() {
        assertTrue(OfflineHeaderStore.headersFor("https://other.example/x").isEmpty());
        assertTrue(OfflineHeaderStore.headersFor(null).isEmpty());
    }

    @Test
    public void emptyHeadersAreIgnored() {
        OfflineHeaderStore.put("https://cdn.example/x", new HashMap<>());
        assertTrue(OfflineHeaderStore.headersFor("https://cdn.example/x").isEmpty());
    }
}
