package com.fongmi.android.tv.online;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import com.fongmi.android.tv.bean.Result;

import org.junit.Test;

import java.util.List;
import java.util.Map;

public class OnlineMediaResolverTest {

    private static OnlineStream stream(String id, String label, String url) {
        return new OnlineStream(id, label, url, "hls", Map.of("Referer", "https://live.bilibili.com/"));
    }

    @Test
    public void keepsEveryResolvedLineInThePlayerResult() {
        Result result = OnlineMediaResolver.toResult("B站直播", List.of(
                stream("qn:10000", "原画", "https://cdn.example.com/a/index.m3u8"),
                stream("qn:400", "蓝光", "https://cdn.example.com/b/index.m3u8")));
        // Regression: every line used to be written into a detached Url and silently dropped,
        // which left the player with no play URL ("播放地址加载失败").
        assertFalse(result.getUrl().isEmpty());
        assertEquals("https://cdn.example.com/a/index.m3u8", result.getUrl().v());
        assertEquals(2, result.getUrl().getValues().size());
        assertEquals("蓝光", result.getUrl().n(1));
        assertEquals("https://cdn.example.com/b/index.m3u8", result.getUrl().v(1));
    }

    @Test
    public void fallsBackToTheQualityIdWhenALabelIsMissing() {
        Result result = OnlineMediaResolver.toResult("斗鱼直播", List.of(
                stream("source", "", "https://cdn.example.com/source.flv")));
        assertEquals("source", result.getUrl().n(0));
    }
}
