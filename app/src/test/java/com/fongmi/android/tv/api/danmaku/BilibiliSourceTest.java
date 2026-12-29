package com.fongmi.android.tv.api.danmaku;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

public class BilibiliSourceTest {

    @Test
    public void splitsBvidAidAndPage() {
        String[] bv = BilibiliSource.getBilibiliIdAndPage("https://www.bilibili.com/video/BV1xx411c7mD?p=3");
        assertEquals("BV1xx411c7mD", bv[0]);
        assertNull(bv[1]);
        assertEquals("3", bv[2]);

        String[] av = BilibiliSource.getBilibiliIdAndPage("https://www.bilibili.com/video/av170001");
        assertNull(av[0]);
        assertEquals("170001", av[1]);

        String[] query = BilibiliSource.getBilibiliIdAndPage("https://www.bilibili.com/playlist?bvid=BV1yy411c7mD");
        assertEquals("BV1yy411c7mD", query[0]);
    }

    @Test
    public void readsPagelistCidByPage() {
        String json = "{\"data\":[{\"cid\":111,\"part\":\"P1\"},{\"cid\":222,\"part\":\"P2\"}]}";
        assertEquals("222", BilibiliSource.parsePagelistCid(json, "2"));
        assertEquals("111", BilibiliSource.parsePagelistCid(json, "9"));
        assertEquals("111", BilibiliSource.parsePagelistCid(json, "0"));
        assertNull(BilibiliSource.parsePagelistCid("{}", "1"));
    }

    @Test
    public void findsBangumiCidInEpisodesAndSections() {
        String json = "{\"result\":{\"episodes\":[{\"id\":1,\"cid\":9001}],"
                + "\"section\":[{\"episodes\":[{\"id\":2,\"cid\":9002}]}]}}";
        assertEquals("9001", BilibiliSource.parseBangumiCid(json, "1"));
        assertEquals("9002", BilibiliSource.parseBangumiCid(json, "2"));
        assertNull(BilibiliSource.parseBangumiCid(json, "3"));
    }

    @Test
    public void findsCheeseCid() {
        assertEquals("7001", BilibiliSource.parseCheeseCid("{\"data\":{\"episodes\":[{\"id\":5,\"cid\":7001}]}}", "5"));
        assertNull(BilibiliSource.parseCheeseCid("{\"code\":-404}", "5"));
    }

    @Test
    public void readsTheCidEmbeddedInCdnUrls() {
        assertEquals("56789", BilibiliSource.cidFromUrlPatterns(
                "https://upos-sz-mirror.bilivideo.com/upgcxcode/12/34/56789/56789-1-30280.m4s?deadline=1"));
        assertEquals("123456", BilibiliSource.cidFromUrlPatterns(
                "https://upos-sz-mirror.bilivideo.com/upgcxcode/12/34/resource/123456-1-1-1.mp4"));
        assertNull(BilibiliSource.cidFromUrlPatterns("https://example.com/video.mp4"));
    }

    @Test
    public void fetchResolvesTheCidThenDownloadsTheXml() throws Exception {
        FakeDanmakuHttp http = new FakeDanmakuHttp()
                .on("player/pagelist", "{\"data\":[{\"cid\":999,\"part\":\"P1\"}]}")
                .on("comment.bilibili.com/999.xml",
                        "<i><d p=\"1.5,1,25,16777215,0,0,0,0\">hi</d></i>");
        BilibiliSource source = new BilibiliSource();
        assertTrue(source.accepts("https://www.bilibili.com/video/BV1xx411c7mD"));
        List<Comment> comments = source.fetch("https://www.bilibili.com/video/BV1xx411c7mD", http);
        assertEquals(1, comments.size());
        assertEquals("hi", comments.get(0).text);
        assertEquals(2, http.calls.size());
    }

    @Test
    public void fetchRejectsANonXmlAnswer() throws Exception {
        FakeDanmakuHttp http = new FakeDanmakuHttp()
                .on("player/pagelist", "{\"data\":[{\"cid\":999}]}")
                .on("comment.bilibili.com/999.xml", "{\"code\":-404}");
        assertEquals(0, new BilibiliSource().fetch("https://www.bilibili.com/video/BV1xx411c7mD", http).size());
    }

    @Test
    public void fetchUsesTheCidFromTheUrlWithoutAskingTheApi() throws Exception {
        FakeDanmakuHttp http = new FakeDanmakuHttp()
                .on("comment.bilibili.com/123456.xml", "<i><d p=\"1,1,25,16777215\">x</d></i>");
        String url = "https://upos-sz-mirror.bilivideo.com/upgcxcode/12/34/resource/123456-1-1-1.mp4";
        assertEquals(1, new BilibiliSource().fetch(url, http).size());
        assertEquals(1, http.calls.size());
    }
}
