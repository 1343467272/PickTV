package com.fongmi.android.tv.api.danmaku;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.util.List;

public class TencentSourceTest {

    @Test
    public void extractsTheVideoId() {
        assertEquals("abc123", TencentSource.extractVid("https://v.qq.com/x/cover/abc/xyz.html?vid=abc123"));
        assertEquals("abcdef", TencentSource.extractVid("https://v.qq.com/x/page/abcdef.html"));
        assertNull(TencentSource.extractVid(""));
    }

    @Test
    public void readsTheSegmentWindowFromTheUrl() {
        assertEquals(60000L, TencentSource.segmentStartMs("https://dm.video.qq.com/barrage/segment/vid/60000/15000"));
        assertEquals(0L, TencentSource.segmentStartMs("https://dm.video.qq.com/barrage/segment/vid/s1"));
        assertEquals(0L, TencentSource.segmentStartMs(null));
    }

    @Test
    public void listsSegmentsFromObjectAndArrayIndexes() {
        List<String> objectForm = TencentSource.parseBaseSegments("{\"segment_index\":{\"seg1\":{},\"2\":{}}}", "vid");
        assertEquals(List.of(TencentSource.SEGMENT_API + "vid/seg1"), objectForm);
        List<String> arrayForm = TencentSource.parseBaseSegments(
                "{\"segment_index\":[{\"segment_name\":\"s1\"},{\"segment_name\":\"s2\"}]}", "vid");
        assertEquals(List.of(TencentSource.SEGMENT_API + "vid/s1", TencentSource.SEGMENT_API + "vid/s2"), arrayForm);
        assertEquals(0, TencentSource.parseBaseSegments("{\"segment_index\":null}", "vid").size());
    }

    @Test
    public void keepsAbsoluteOffsetsAndLiftsRelativeOnes() {
        String url = TencentSource.SEGMENT_API + "vid/1000/5000";
        String json = "{\"barrage_list\":["
                + "{\"time_offset\":2500,\"content\":\"abs\",\"content_style\":{\"gradient_colors\":[\"#FF0000\"],\"position\":2}},"
                + "{\"time_offset\":500,\"content\":\"rel\",\"content_style\":\"{\\\"color\\\":\\\"#00FF00\\\",\\\"position\\\":3}\"}]}";
        List<Comment> comments = TencentSource.parseSegment(json, url);
        assertEquals(2, comments.size());
        assertEquals(2.5, comments.get(0).time, 0.001);
        assertEquals(Comment.MODE_TOP, comments.get(0).mode);
        assertEquals(Integer.valueOf(0xFF0000), comments.get(0).color);
        assertEquals(1.5, comments.get(1).time, 0.001);
        assertEquals(Comment.MODE_BOTTOM, comments.get(1).mode);
        assertEquals(Integer.valueOf(0x00FF00), comments.get(1).color);
    }

    @Test
    public void fetchWalksBaseThenSegments() throws Exception {
        FakeDanmakuHttp http = new FakeDanmakuHttp()
                .on("/barrage/base/abc123", "{\"segment_index\":{\"s1\":{}}}")
                .on("/barrage/segment/abc123/s1",
                        "{\"barrage_list\":[{\"time_offset\":2500,\"content\":\"hi\",\"content_style\":{\"position\":1}}]}");
        List<Comment> comments = new TencentSource().fetch("https://v.qq.com/x/page/abc123.html", http);
        assertEquals(1, comments.size());
        assertEquals(2.5, comments.get(0).time, 0.001);
        assertEquals(Comment.MODE_SCROLL, comments.get(0).mode);
        assertEquals(2, http.calls.size());
    }

    @Test
    public void fetchIsEmptyWithoutASegmentIndex() throws Exception {
        FakeDanmakuHttp http = new FakeDanmakuHttp().on("/barrage/base/abc123", "{}");
        assertEquals(0, new TencentSource().fetch("https://v.qq.com/x/page/abc123.html", http).size());
    }
}
