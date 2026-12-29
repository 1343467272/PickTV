package com.fongmi.android.tv.api.danmaku;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

public class IqiyiSourceTest {

    @Test
    public void readsThePageIdFromTheUrl() {
        assertEquals("19rrofhz3g", IqiyiSource.pageId("https://www.iqiyi.com/v_19rrofhz3g.html"));
        assertNull(IqiyiSource.pageId("https://www.iqiyi.com/"));
    }

    @Test
    public void decodesNumericAndStringTvids() {
        assertEquals("1234567890123", IqiyiSource.parseTvid("{\"data\":1234567890123}"));
        assertEquals("98765", IqiyiSource.parseTvid("{\"data\":\"98765\"}"));
        assertNull(IqiyiSource.parseTvid("{\"data\":null}"));
        assertNull(IqiyiSource.parseTvid("not-json"));
    }

    @Test
    public void buildsFiveMinuteSegmentUrls() {
        List<String> urls = IqiyiSource.segmentUrls("1234567890", "999", "1", 2);
        assertEquals(2, urls.size());
        assertTrue(urls.get(0).startsWith("https://cmts.iqiyi.com/bullet/78/90/1234567890_300_1.z?"));
        assertTrue(urls.get(0).contains("tvid=1234567890"));
        assertTrue(urls.get(0).contains("&albumid=999"));
        assertTrue(urls.get(0).contains("&categoryid=1"));
        assertTrue(urls.get(0).contains("&qypid=01010021010000000000"));
        assertTrue(urls.get(1).endsWith("_300_2.z?rn=0.0123456789123456&business=danmu&is_iqiyi=true&is_video_page=true&tvid=1234567890&albumid=999&categoryid=1&qypid=01010021010000000000"));
        assertEquals(1, IqiyiSource.segmentUrls("1234567890", "", "", 0).size());
    }

    @Test
    public void parsesBulletInfoRecords() {
        String xml = "<bulletInfo><content>first</content><showTime>12</showTime><color>ffffff</color></bulletInfo>"
                + "<bulletInfo><content>second</content><showTime>30</showTime><color>ff0000</color></bulletInfo>";
        List<Comment> comments = IqiyiSource.parseBulletins(xml, 1);
        assertEquals(2, comments.size());
        assertEquals("first", comments.get(0).text);
        assertEquals(12.0, comments.get(0).time, 0.001);
        assertEquals(Integer.valueOf(0xFFFFFF), comments.get(0).color);
        assertEquals(Integer.valueOf(0xFF0000), comments.get(1).color);
        assertEquals(Comment.MODE_SCROLL, comments.get(0).mode);
    }

    @Test
    public void fallsBackToFlatTagListsAndDropsMismatchedColours() {
        String flat = "<content>a</content><showTime>1</showTime><content>b</content><showTime>2</showTime><showTime>3</showTime>";
        List<Comment> comments = IqiyiSource.parseBulletins(flat, 1);
        assertEquals(2, comments.size());
        assertNull(comments.get(0).color);
    }

    @Test
    public void samplesWhenThePayloadIsDense() {
        String xml = "<bulletInfo><content>a</content><showTime>1</showTime></bulletInfo>"
                + "<bulletInfo><content>b</content><showTime>2</showTime></bulletInfo>"
                + "<bulletInfo><content>c</content><showTime>3</showTime></bulletInfo>";
        assertEquals(3, IqiyiSource.parseBulletins(xml, 1).size());
        // step = ceil(3 * 10000 / 10000) = 3 -> only the first entry survives.
        assertEquals(1, IqiyiSource.parseBulletins(xml, 10000).size());
    }

    @Test
    public void fetchDecodesAndMergesEverySegment() throws Exception {
        FakeDanmakuHttp http = new FakeDanmakuHttp()
                .on("pcw-api.iq.com/api/decode/", "{\"data\":1234567890}")
                .on("pcw-api.iqiyi.com/video/video/baseinfo/", "{\"data\":{\"durationSec\":600,\"albumId\":\"9\",\"channelId\":\"1\"}}")
                .on("cmts.iqiyi.com", "<bulletInfo><content>hi</content><showTime>5</showTime><color>ffffff</color></bulletInfo>");
        List<Comment> comments = new IqiyiSource().fetch("https://www.iqiyi.com/v_19rrofhz3g.html", http);
        // 600s -> two 300s segments, each answering one comment.
        assertEquals(2, comments.size());
        assertEquals("hi", comments.get(0).text);
    }

    @Test
    public void acceptsOnlyIqiyiUrls() {
        assertTrue(new IqiyiSource().accepts("https://www.iqiyi.com/v_19rrofhz3g.html"));
        assertEquals(false, new IqiyiSource().accepts("https://v.qq.com/x/page/a.html"));
    }
}
