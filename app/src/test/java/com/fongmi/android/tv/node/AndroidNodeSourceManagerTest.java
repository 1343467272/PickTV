package com.fongmi.android.tv.node;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import org.junit.Test;

public class AndroidNodeSourceManagerTest {
    @Test
    public void identifiesManifestUrls() {
        assertTrue(AndroidNodeSourceManager.supports("http://user:pass@example.com/index.js.md5"));
        assertTrue(AndroidNodeSourceManager.supports("https://example.com/a.JS.MD5?channel=1"));
        assertFalse(AndroidNodeSourceManager.supports("https://example.com/index.js"));
        assertFalse(AndroidNodeSourceManager.supports("file:///index.js.md5"));
    }

    @Test
    public void removesCredentialsBeforePersistence() throws Exception {
        assertEquals("http://example.com:8080/index.js.md5?x=1",
                AndroidNodeSourceManager.normalizeForStorage("http://name:p%40ss@example.com:8080/index.js.md5?x=1#fragment"));
    }

    @Test
    public void derivesScriptUrlWithoutDamagingQuery() throws Exception {
        assertEquals("https://example.com/path/index.js?channel=1&token=a%2Fb",
                AndroidNodeSourceManager.scriptUrl("https://example.com/path/index.js.md5?channel=1&token=a%2Fb"));
    }

    @Test
    public void normalizesNodeSitesForInternalLoader() throws Exception {
        JsonObject source = new JsonObject();
        JsonObject video = new JsonObject();
        JsonArray sites = new JsonArray();
        JsonObject site = new JsonObject();
        site.addProperty("key", "demo");
        site.addProperty("name", "Demo");
        site.addProperty("api", "/spider/demo/3");
        sites.add(site);
        video.add("sites", sites);
        source.add("video", video);

        JsonObject result = AndroidNodeSourceManager.get().normalizeConfig(source);
        JsonObject normalized = result.getAsJsonArray("sites").get(0).getAsJsonObject();
        assertEquals("nodejs_demo", normalized.get("key").getAsString());
        assertEquals(3, normalized.get("type").getAsInt());
        assertEquals("node://local/spider/demo/3", normalized.get("api").getAsString());
    }

    @Test
    public void resolvesOnlyRelativeLoopbackUrls() {
        assertEquals("http://127.0.0.1:12345/proxy/video", AndroidNodeSourceManager.resolveLoopback("/proxy/video", 12345));
        assertEquals("http://127.0.0.1:12345/proxy/video", AndroidNodeSourceManager.resolveLoopback("proxy/video", 12345));
        assertEquals("https://media.example/video.m3u8", AndroidNodeSourceManager.resolveLoopback("https://media.example/video.m3u8", 12345));
        assertEquals("magnet:?xt=urn:test", AndroidNodeSourceManager.resolveLoopback("magnet:?xt=urn:test", 12345));
        assertEquals("//media.example/video.m3u8", AndroidNodeSourceManager.resolveLoopback("//media.example/video.m3u8", 12345));
        assertEquals("http://127.0.0.1:12345/website", AndroidNodeSourceManager.resolveLoopback("http://127.0.0.1:37993/website", 12345));
        assertEquals("http://127.0.0.1:12345/website/?tab=source#node", AndroidNodeSourceManager.resolveLoopback("http://localhost:37993/website/?tab=source#node", 12345));
    }

    @Test
    public void restoresEscapedCatVodPlaybackFieldsOnly() {
        String raw = "{\"list\":[{\"vod_name\":\"A＆B\",\"vod_play_from\":\"瓜子＄网盘\",\"vod_play_url\":\"1＄a＝b＆c＃2＄e＝f\"}]}";
        JsonObject vod = com.google.gson.JsonParser.parseString(NodeSpider.normalizeCatVodPlayback(raw))
                .getAsJsonObject().getAsJsonArray("list").get(0).getAsJsonObject();
        assertEquals("A＆B", vod.get("vod_name").getAsString());
        assertEquals("瓜子$网盘", vod.get("vod_play_from").getAsString());
        assertEquals("1$a=b&c#2$e=f", vod.get("vod_play_url").getAsString());
    }
}
