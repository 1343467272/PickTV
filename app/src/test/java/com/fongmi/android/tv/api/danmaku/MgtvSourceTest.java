package com.fongmi.android.tv.api.danmaku;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.util.List;

public class MgtvSourceTest {

    @Test
    public void extractsCidAndVidFromPageUrls() {
        assertArrayEquals(new String[]{"12345", "abcd"}, MgtvSource.extractIds("https://www.mgtv.com/b/12345/abcd.html"));
        assertArrayEquals(new String[]{"555", "666"}, MgtvSource.extractIds("https://www.mgtv.com/b/555/666.html?fpa=1"));
        assertArrayEquals(new String[]{"y", "z"}, MgtvSource.extractIds("/x/y/z"));
        assertNull(MgtvSource.extractIds("/only"));
    }

    @Test
    public void parsesClockAndSecondDurations() {
        assertEquals(5025.0, MgtvSource.parseTime("01:23:45"), 0.001);
        assertEquals(754.0, MgtvSource.parseTime("12:34"), 0.001);
        assertEquals(90.0, MgtvSource.parseTime("90"), 0.001);
        assertEquals(0.0, MgtvSource.parseTime("nonsense"), 0.001);
    }

    @Test
    public void slicesTheTimelineIntoSixtySecondSegments() {
        List<DanmakuHttp.Call> calls = MgtvSource.segmentCalls("vid", "cid", 130);
        assertEquals(3, calls.size());
        assertEquals(true, calls.get(0).url.endsWith("time=0"));
        assertEquals(true, calls.get(1).url.endsWith("time=60000"));
        assertEquals(true, calls.get(2).url.endsWith("time=120000"));
        assertEquals(1, MgtvSource.segmentCalls("vid", "cid", 0).size());
    }

    @Test
    public void readsTheDurationFromTheInfoPayload() {
        assertEquals(130.0, MgtvSource.totalSeconds("{\"code\":200,\"data\":{\"info\":{\"time\":\"00:02:10\"}}}"), 0.001);
        assertEquals(0.0, MgtvSource.totalSeconds("{\"code\":404}"), 0.001);
        assertEquals(0.0, MgtvSource.totalSeconds("not-json"), 0.001);
    }

    @Test
    public void parsesSegmentItemsInMilliseconds() {
        String json = "{\"data\":{\"items\":[{\"time\":1500,\"content\":\"hi\",\"color\":\"16777215\"},"
                + "{\"time\":2500,\"content\":\"lo\",\"color\":16711680}]}}";
        List<Comment> comments = MgtvSource.parseSegment(json);
        assertEquals(2, comments.size());
        assertEquals(1.5, comments.get(0).time, 0.001);
        assertEquals(Integer.valueOf(0xFFFFFF), comments.get(0).color);
        assertEquals(2.5, comments.get(1).time, 0.001);
        assertEquals(Integer.valueOf(0xFF0000), comments.get(1).color);
        assertEquals(Comment.MODE_SCROLL, comments.get(0).mode);
    }

    @Test
    public void fetchWalksInfoThenEverySegment() throws Exception {
        FakeDanmakuHttp http = new FakeDanmakuHttp()
                .on("video/info", "{\"code\":200,\"data\":{\"info\":{\"time\":\"00:02:10\"}}}")
                .on("rdbarrage", "{\"data\":{\"items\":[{\"time\":1000,\"content\":\"hi\",\"color\":\"16777215\"}]}}");
        List<Comment> comments = new MgtvSource().fetch("https://www.mgtv.com/b/12345/abcd.html", http);
        // 130s of video -> 3 segments, each answering one comment.
        assertEquals(3, comments.size());
        assertEquals(4, http.calls.size());
        assertEquals(true, MgtvSource.INFO_API.startsWith("https"));
    }

    @Test
    public void fetchStopsWhenTheInfoPayloadIsUnusable() throws Exception {
        FakeDanmakuHttp http = new FakeDanmakuHttp().on("video/info", "{\"code\":500}");
        assertEquals(0, new MgtvSource().fetch("https://www.mgtv.com/b/12345/abcd.html", http).size());
    }
}
