package com.fongmi.android.tv.api.danmaku;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

public class NodeSourcesTest {

    @Test
    public void extcommentBuildsTheEncodedUrlAndParsesThePayload() throws Exception {
        FakeDanmakuHttp http = new FakeDanmakuHttp().on("/api/v2/extcomment",
                "{\"count\":1,\"comments\":[{\"p\":\"5,1,16777215\",\"m\":\"hi\"}]}");
        DanmakuParser.Result result = ExtcommentSource.fetch(http, "https://node.example.com/", "https://v.qq.com/x?a=1");
        assertEquals(1, result.comments.size());
        assertEquals("hi", result.comments.get(0).text);
        assertEquals(1, http.calls.size());
        assertTrue(http.calls.get(0).url.startsWith("https://node.example.com/api/v2/extcomment?url="));
        // The query itself must be percent encoded.
        assertTrue(http.calls.get(0).url.contains("%3A%2F%2Fv.qq.com"));
    }

    @Test
    public void probeUsesTheShortTimeout() throws Exception {
        FakeDanmakuHttp http = new FakeDanmakuHttp().on("extcomment",
                "{\"count\":1,\"comments\":[{\"p\":\"5,1,16777215\",\"m\":\"hi\"}]}");
        ExtcommentSource.probe(http, "https://node.example.com", "https://v.qq.com/x");
        assertEquals(3000, http.calls.get(0).connectTimeoutMs);
        assertEquals(6000, http.calls.get(0).readTimeoutMs);
        ExtcommentSource.fetch(http, "https://node.example.com", "https://v.qq.com/x");
        assertEquals(4000, http.calls.get(1).connectTimeoutMs);
    }

    @Test
    public void fallbackBuildsTheAcDmUrl() throws Exception {
        FakeDanmakuHttp http = new FakeDanmakuHttp().on("/?ac=dm",
                "{\"danum\":1,\"danmuku\":[[1.5,\"top\",\"#FF0000\",null,\"hi\"]]}");
        DanmakuParser.Result result = FallbackSource.fetch(http, "https://dmku.hls.one", "https://v.qq.com/x");
        assertEquals(1, result.comments.size());
        assertEquals(Comment.MODE_TOP, result.comments.get(0).mode);
        assertEquals("https://dmku.hls.one/?ac=dm&url=https%3A%2F%2Fv.qq.com%2Fx", http.calls.get(0).url);
    }

    @Test
    public void failuresProduceAnEmptyResult() throws Exception {
        FakeDanmakuHttp http = new FakeDanmakuHttp();
        assertEquals(0, ExtcommentSource.fetch(http, "https://node.example.com", "https://v.qq.com/x").comments.size());
        assertEquals(0, FallbackSource.fetch(http, "https://dmku.hls.one", "https://v.qq.com/x").comments.size());
    }

    @Test
    public void serverListsMirrorTheScriptFilters() {
        assertEquals(List.of("https://mirror.example.com"),
                ExtcommentSource.servers(List.of("https://mirror.example.com", "https://api.dandanplay.net"), null));
        assertEquals(List.of("https://second"),
                FallbackSource.servers("https://first,https://second", "https://first/"));
    }
}
