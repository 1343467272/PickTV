package com.fongmi.android.tv.api.danmaku;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

public class DanmakuServerPolicyTest {

    @Test
    public void stripsRemarkAndTrailingSlash() {
        assertEquals("https://a.example.com", DanmakuServerPolicy.stripRemark(" https://a.example.com|备用A "));
        assertEquals("https://b.example.com", DanmakuServerPolicy.stripRemark("https://b.example.com#备用B"));
        assertEquals("https://c.example.com", DanmakuServerPolicy.stripRemark("https://c.example.com/"));
    }

    @Test
    public void parsesOrderedListDroppingRemarksBlanksAndDuplicates() {
        assertEquals(List.of("https://a", "https://b"),
                DanmakuServerPolicy.parse("https://a|主, https://b#备\n , https://a"));
    }

    @Test
    public void comparesServersIgnoringCaseAndTrailingSlash() {
        assertTrue(DanmakuServerPolicy.sameServer("https://A.example.com/", "https://a.example.com"));
        assertFalse(DanmakuServerPolicy.sameServer("https://a.example.com", "https://b.example.com"));
    }

    @Test
    public void fallbackListSkipsTheFailingNode() {
        assertEquals(List.of("https://second"),
                DanmakuServerPolicy.fallbackServers("https://first,https://second", "https://first/"));
    }

    @Test
    public void extcommentListDropsDandanplayAndSkippedNode() {
        List<String> apiServers = List.of("https://danmu.cynn.top/cynnsq", "https://api.dandanplay.net", "https://mirror.example.com");
        assertEquals(List.of("https://danmu.cynn.top/cynnsq", "https://mirror.example.com"),
                DanmakuServerPolicy.extcommentServers(apiServers, null));
        assertEquals(List.of("https://mirror.example.com"),
                DanmakuServerPolicy.extcommentServers(apiServers, "https://danmu.cynn.top/cynnsq"));
    }

    @Test
    public void resolverModeRecognisesBothNodeKinds() {
        List<String> apiServers = List.of("https://mirror.example.com", "https://api.dandanplay.net");
        List<String> fallbackServers = List.of("https://fallback.example.com");
        assertEquals("api", DanmakuServerPolicy.resolverMode("https://mirror.example.com/", apiServers, fallbackServers));
        assertEquals("fallback", DanmakuServerPolicy.resolverMode("https://fallback.example.com", apiServers, fallbackServers));
        assertNull(DanmakuServerPolicy.resolverMode("https://api.dandanplay.net", apiServers, fallbackServers));
        assertNull(DanmakuServerPolicy.resolverMode("https://unknown.example.com", apiServers, fallbackServers));
    }

    @Test
    public void buildsResolverUrls() {
        assertEquals("https://mirror.example.com/api/v2/extcomment?url=https%3A%2F%2Fv.qq.com",
                DanmakuServerPolicy.extcommentUrl("https://mirror.example.com/", "https%3A%2F%2Fv.qq.com"));
        assertEquals("https://fallback.example.com/?ac=dm&url=https://v.qq.com",
                DanmakuServerPolicy.fallbackUrl("https://fallback.example.com", "https://v.qq.com"));
    }
}
