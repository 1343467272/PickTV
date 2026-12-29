package com.fongmi.android.tv.api.danmaku;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;
import java.util.Map;

public class YoukuSourceTest {

    @Test
    public void extractsTheVideoIdFromEveryUrlShape() {
        assertEquals("XNTAyMzQ1", YoukuSource.extractVid("https://v.youku.com/v_show/id_XNTAyMzQ1.html"));
        // The script's id pattern is [%w=]+, so the base64 style padding stays in the id.
        assertEquals("XNTAyMzQ1==", YoukuSource.extractVid("https://v.youku.com/v_show/id_XNTAyMzQ1=="));
        assertEquals("abc", YoukuSource.extractVid("https://v.youku.com/video?vid=abc"));
        assertNull(YoukuSource.extractVid("https://v.youku.com/"));
    }

    @Test
    public void parsesSetCookieHeaders() {
        Map<String, String> cookies = YoukuSource.parseSetCookieHeaders(List.of(
                "cna=abc123; path=/; expires=Fri, 01-Jan-2027 00:00:00 GMT",
                "_m_h5_tk=tok123; _m_h5_tk_enc=enc456; path=/"));
        assertEquals("abc123", cookies.get("cna"));
        assertEquals("tok123", cookies.get("_m_h5_tk"));
        assertEquals("enc456", cookies.get("_m_h5_tk_enc"));
    }

    @Test
    public void md5MatchesTheReferenceImplementation() {
        assertEquals("900150983cd24fb0d6963f7d28e17f72", YoukuSource.md5Hex("abc"));
        assertEquals("d41d8cd98f00b204e9800998ecf8427e", YoukuSource.md5Hex(""));
    }

    @Test
    public void parsesTheNestedDanmuPayload() {
        String json = "{\"data\":{\"result\":[{\"playat\":1500,\"content\":\"hi\","
                + "\"propertis\":\"{\\\"color\\\":\\\"#FF0000\\\"}\"}]}}";
        List<Comment> comments = YoukuSource.parseResponse(json);
        assertEquals(1, comments.size());
        assertEquals(1.5, comments.get(0).time, 0.001);
        assertEquals(Integer.valueOf(0xFF0000), comments.get(0).color);
        assertEquals(Comment.MODE_SCROLL, comments.get(0).mode);
    }

    @Test
    public void unwrapsStringPayloadsAndJsonp() {
        String nested = "{\"data\":\"{\\\"result\\\":[{\\\"playat\\\":2000,\\\"content\\\":\\\"lo\\\"}]}\"}";
        assertEquals(1, YoukuSource.parseResponse(nested).size());
        String jsonp = "utility({\"result\":[{\"playat\":2000,\"content\":\"lo\"}]});";
        assertEquals(1, YoukuSource.parseResponse(jsonp).size());
        assertEquals(0, YoukuSource.parseResponse("{\"code\":\"-1\"}").size());
    }

    @Test
    public void buildsASignedRequest() {
        Map<String, String> tk = Map.of("_m_h5_tk", "0123456789abcdef0123456789abcdefEXTRA", "_m_h5_tk_enc", "enc");
        YoukuSource.Request request = YoukuSource.buildRequest(3, "cna-value", tk, "XNTAyMzQ1");
        assertTrue(request.url.startsWith(YoukuSource.DANMU_API + "?"));
        assertTrue(request.url.contains("appKey=24679788"));
        assertTrue(request.url.contains("api=mopen.youku.danmu.list"));
        assertTrue(request.url.contains("mat") == false);
        assertTrue(request.cookie.contains("_m_h5_tk=0123456789abcdef0123456789abcdefEXTRA"));
        assertTrue(request.cookie.contains("_m_h5_tk_enc=enc"));
        // The signed token is the first 32 characters of the cookie value.
        assertTrue(request.data.contains("\"sign\":\""));
        assertTrue(request.url.matches(".*sign=[0-9a-f]{32}.*"));
        assertTrue(request.data.contains("\"guid\":\"cna-value\""));
        DanmakuHttp.Call call = YoukuSource.danmuCall(request);
        assertEquals("POST", call.method);
        assertTrue(call.body.startsWith("data="));
    }

    @Test
    public void fetchWalksShowCnaTokenThenEveryMinute() throws Exception {
        FakeDanmakuHttp http = new FakeDanmakuHttp()
                .on("v2/videos/show.json", 200, "{\"duration\":130}")
                .on("log.mmstat.com/eg.js", 200, "", Map.of("set-cookie", List.of("cna=abc123; path=/")))
                .on("mtop.com.youku.aplatform.weakget", 200, "", Map.of("set-cookie", List.of("_m_h5_tk=tok; _m_h5_tk_enc=enc")))
                .on("mopen.youku.danmu.list", 200, "{\"data\":{\"result\":[{\"playat\":1000,\"content\":\"hi\"}]}}");
        List<Comment> comments = new YoukuSource().fetch("https://v.youku.com/v_show/id_XNTAyMzQ1.html", http);
        // 130s -> floor(130/60)+1 = 3 pages, each answering one comment.
        assertEquals(3, comments.size());
        assertEquals("hi", comments.get(0).text);
    }

    @Test
    public void fetchStopsWhenTheHandshakeFails() throws Exception {
        FakeDanmakuHttp http = new FakeDanmakuHttp().on("v2/videos/show.json", 200, "{\"duration\":130}");
        assertEquals(0, new YoukuSource().fetch("https://v.youku.com/v_show/id_XNTAyMzQ1.html", http).size());
    }
}
