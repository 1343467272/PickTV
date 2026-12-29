package com.fongmi.android.tv.api.danmaku;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

public class BahamutSourceTest {

    private static final String URL = "https://bahamut.akamaized.net/a:b:c/d";

    @Test
    public void resolvesSnBetweenTheSecondAndThirdColon() {
        assertEquals("b", BahamutSource.resolveSn(URL));
        assertNull(BahamutSource.resolveSn("https://host/only:one"));
        assertNull(BahamutSource.resolveSn("no-colons"));
    }

    @Test
    public void mapsPositionsToBilibiliModes() {
        // get_type_from_position: 0 -> scroll, 1 -> bottom, anything else -> top.
        assertEquals(Comment.MODE_SCROLL, BahamutSource.modeOf(0));
        assertEquals(Comment.MODE_BOTTOM, BahamutSource.modeOf(1));
        assertEquals(Comment.MODE_TOP, BahamutSource.modeOf(2));
    }

    @Test
    public void parsesTheDanmuGetPayload() {
        // The real endpoint sends numeric colours; the string form is the #RRGGBB dialect.
        String json = "[{\"time\":15,\"position\":1,\"color\":16777215,\"text\":\"hi\"},"
                + "{\"time\":30,\"position\":2,\"color\":\"#FF0000\",\"text\":\"lo\"}]";
        List<Comment> comments = BahamutSource.parse(json);
        assertEquals(2, comments.size());
        assertEquals(1.5, comments.get(0).time, 0.001);
        assertEquals(Comment.MODE_BOTTOM, comments.get(0).mode);
        assertEquals(Integer.valueOf(0xFFFFFF), comments.get(0).color);
        assertEquals(Comment.MODE_TOP, comments.get(1).mode);
        assertEquals(Integer.valueOf(0xFF0000), comments.get(1).color);
    }

    @Test
    public void fetchPostsTheSnAndParsesTheAnswer() throws Exception {
        FakeDanmakuHttp http = new FakeDanmakuHttp().on("danmuGet.php",
                "[{\"time\":10,\"position\":0,\"color\":\"16777215\",\"text\":\"hi\"}]");
        BahamutSource source = new BahamutSource();
        assertTrue(source.accepts(URL));
        List<Comment> comments = source.fetch(URL, http);
        assertEquals(1, comments.size());
        assertEquals("sn=b", http.calls.get(0).body);
        assertEquals(BahamutSource.ENDPOINT, http.calls.get(0).url);
    }

    @Test
    public void fetchIsEmptyOnTransportFailure() throws Exception {
        FakeDanmakuHttp http = new FakeDanmakuHttp();
        assertEquals(0, new BahamutSource().fetch(URL, http).size());
    }
}
