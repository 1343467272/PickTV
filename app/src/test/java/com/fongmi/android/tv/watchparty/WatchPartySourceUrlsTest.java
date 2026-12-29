package com.fongmi.android.tv.watchparty;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class WatchPartySourceUrlsTest {

    @Test
    public void acceptsPortableHttpUrlsAndPreservesQuery() {
        assertEquals("https://source.example/config.json?token=a%2Fb", WatchPartySourceUrls.normalize(" https://source.example/config.json?token=a%2Fb "));
        assertEquals("http://192.168.1.20/live.m3u", WatchPartySourceUrls.normalize("http://192.168.1.20/live.m3u"));
    }

    @Test
    public void rejectsLocalCredentialsFragmentsAndOtherSchemes() {
        String[] invalid = {
                "file:///sdcard/config.json",
                "assets://config.json",
                "content://provider/config",
                "http://localhost/config.json",
                "http://127.0.0.1/config.json",
                "http://0.0.0.0/config.json",
                "https://user:pass@example.com/config.json",
                "https://example.com/config.json#fragment"
        };
        for (String value : invalid) assertEquals(value, "", WatchPartySourceUrls.normalize(value));
    }

    @Test
    public void bundleOmitsInvalidAndEmptyValues() {
        WatchPartyModels.SourceBundle bundle = WatchPartySourceUrls.bundle("https://source.example/vod.json", "file:///live.m3u");
        assertNotNull(bundle);
        assertEquals("https://source.example/vod.json", bundle.vodConfigUrl);
        assertEquals("", bundle.liveConfigUrl);
        assertNull(WatchPartySourceUrls.bundle("file:///vod.json", ""));
    }
}
