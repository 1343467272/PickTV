package com.fongmi.android.tv.online;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class OnlineMediaTest {

    private static OnlineMedia.Route route(String url) {
        return OnlineMedia.classify(url);
    }

    @Test
    public void recognisesYoutubePages() {
        assertEquals(OnlineMedia.KIND_YOUTUBE_VIDEO, route("https://www.youtube.com/watch?v=dQw4w9WgXcQ").kind);
        assertEquals(OnlineMedia.KIND_YOUTUBE_VIDEO, route("https://youtu.be/dQw4w9WgXcQ").kind);
        assertEquals(OnlineMedia.KIND_YOUTUBE_VIDEO, route("https://m.youtube.com/shorts/dQw4w9WgXcQ").kind);
    }

    @Test
    public void rejectsInvalidYoutubeId() {
        assertNull(route("https://www.youtube.com/watch?v=short"));
    }

    @Test
    public void recognisesBilibiliVideoAndBangumi() {
        assertEquals(OnlineMedia.KIND_BILIBILI_VIDEO, route("https://www.bilibili.com/video/BV1xx411c7mD").kind);
        assertEquals(OnlineMedia.KIND_BILIBILI_VIDEO, route("https://www.bilibili.com/video/av170001").kind);
        assertEquals(OnlineMedia.KIND_BILIBILI_VIDEO, route("https://www.bilibili.com/bangumi/play/ep12345").kind);
        assertEquals(OnlineMedia.KIND_BILIBILI_VIDEO, route("https://www.bilibili.com/bangumi/play/ss12345").kind);
        assertEquals(OnlineMedia.KIND_BILIBILI_VIDEO, route("https://www.bilibili.com/bangumi/play/md12345").kind);
        assertEquals(OnlineMedia.KIND_BILIBILI_SHORT, route("https://b23.tv/abcdef").kind);
        assertEquals(OnlineMedia.KIND_BILIBILI_LIVE, route("https://live.bilibili.com/22637261").kind);
        assertNull(route("https://www.bilibili.com/read/cv12345"));
    }

    @Test
    public void recognisesLiveRooms() {
        assertEquals(OnlineMedia.KIND_DOUYIN_LIVE, route("https://live.douyin.com/123456").kind);
        assertEquals(OnlineMedia.KIND_DOUYIN_SHARE, route("https://v.douyin.com/abcdef/").kind);
        assertEquals(OnlineMedia.KIND_DOUYU_LIVE, route("https://www.douyu.com/9999").kind);
        assertEquals(OnlineMedia.KIND_DOUYU_LIVE, route("https://www.douyu.com/topic/9999").kind);
        assertEquals(OnlineMedia.KIND_HUYA_LIVE, route("https://www.huya.com/660000").kind);
    }

    @Test
    public void huyaReservedSegmentsAreNotRooms() {
        assertNull(route("https://www.huya.com/live"));
        assertNull(route("https://www.huya.com/g"));
        assertNull(route("https://www.huya.com/"));
    }

    @Test
    public void ordinaryUrlsAreNotClaimed() {
        assertNull(route("https://example.com/video/BV1xx411c7mD"));
        assertNull(route("https://www.douyu.com/home"));
        assertNull(route("not a url"));
        assertNull(route(null));
    }

    @Test
    public void nonDefaultPortsAreRejected() {
        assertNull(route("https://www.douyu.com:8443/9999"));
    }

    @Test
    public void canonicalUrlDropsTheFragment() {
        OnlineMedia.Route route = route("https://www.bilibili.com/video/BV1xx411c7mD?p=2#reply");
        assertNotNull(route);
        assertEquals("https://www.bilibili.com/video/BV1xx411c7mD?p=2", route.url);
        assertEquals("video", route.contentType);
    }
}
