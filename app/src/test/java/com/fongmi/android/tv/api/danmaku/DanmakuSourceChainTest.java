package com.fongmi.android.tv.api.danmaku;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

public class DanmakuSourceChainTest {

    private static DanmakuSourceChain.Options options() {
        DanmakuSourceChain.Options options = new DanmakuSourceChain.Options();
        options.apiServers = List.of();
        options.fallbackServers = List.of();
        return options;
    }

    @Test
    public void aMatchingSiteExtractorShortCircuitsTheChain() throws Exception {
        FakeDanmakuHttp http = new FakeDanmakuHttp()
                .on("player/pagelist", "{\"data\":[{\"cid\":999}]}")
                .on("comment.bilibili.com/999.xml", "<i><d p=\"1,1,25,16777215\">hi</d></i>")
                .on("/api/v2/extcomment", "{\"count\":1,\"comments\":[{\"p\":\"1,1,16777215\",\"m\":\"node\"}]}");
        DanmakuSourceChain.Options options = options();
        options.apiServers = List.of("https://node.example.com");
        DanmakuSourceChain.Result result = DanmakuSourceChain.forUrl(http, "https://www.bilibili.com/video/BV1xx411c7mD", options);
        assertEquals(DanmakuSourceChain.MODE_SITE, result.mode);
        assertEquals("bilibili", result.server);
        assertEquals("hi", result.comments.get(0).text);
        assertFalse(http.calls.stream().anyMatch(call -> call.url.contains("extcomment")));
    }

    @Test
    public void affinityProbeAnswersBeforeTheFullChain() throws Exception {
        FakeDanmakuHttp http = new FakeDanmakuHttp()
                .on("/api/v2/extcomment", "{\"count\":1,\"comments\":[{\"p\":\"1,1,16777215\",\"m\":\"node\"}]}");
        DanmakuSourceChain.Options options = options();
        options.apiServers = List.of("https://remembered.example.com", "https://other.example.com");
        options.affinityServer = "https://remembered.example.com";
        options.affinityMode = ResolverAffinityStore.MODE_API;
        DanmakuSourceChain.Result result = DanmakuSourceChain.forUrl(http, "https://example.com/video.mp4", options);
        assertEquals(DanmakuSourceChain.MODE_API, result.mode);
        assertEquals("https://remembered.example.com", result.server);
        assertTrue(result.isAffinityWorthRemembering());
        assertEquals(1, http.calls.size());
    }

    @Test
    public void affinityToARemovedNodeIsSkipped() throws Exception {
        FakeDanmakuHttp http = new FakeDanmakuHttp()
                .on("/api/v2/extcomment", "{\"count\":1,\"comments\":[{\"p\":\"1,1,16777215\",\"m\":\"node\"}]}");
        DanmakuSourceChain.Options options = options();
        options.apiServers = List.of("https://kept.example.com");
        options.affinityServer = "https://removed.example.com";
        options.affinityMode = ResolverAffinityStore.MODE_API;
        DanmakuSourceChain.Result result = DanmakuSourceChain.forUrl(http, "https://example.com/video.mp4", options);
        assertEquals("https://kept.example.com", result.server);
        assertFalse(http.calls.stream().anyMatch(call -> call.url.contains("removed.example.com")));
    }

    @Test
    public void extcommentChainSkipsDandanplayAndPicksTheFirstNodeWithData() throws Exception {
        FakeDanmakuHttp http = new FakeDanmakuHttp()
                .on("https://empty.example.com", "{\"count\":0,\"comments\":[]}")
                .on("https://good.example.com", "{\"count\":1,\"comments\":[{\"p\":\"1,1,16777215\",\"m\":\"hi\"}]}")
                .on("api.dandanplay.net", "{\"count\":1,\"comments\":[{\"p\":\"1,1,16777215\",\"m\":\"dandan\"}]}");
        DanmakuSourceChain.Options options = options();
        options.apiServers = List.of("https://empty.example.com", "https://api.dandanplay.net", "https://good.example.com");
        DanmakuSourceChain.Result result = DanmakuSourceChain.forUrl(http, "https://example.com/video.mp4", options);
        assertEquals("https://good.example.com", result.server);
        assertEquals("hi", result.comments.get(0).text);
        assertFalse(http.calls.stream().anyMatch(call -> call.url.contains("api.dandanplay.net")));
    }

    @Test
    public void fallbackServersRunWhenNoApiNodeAnswers() throws Exception {
        FakeDanmakuHttp http = new FakeDanmakuHttp()
                .on("https://first.example.com", "{}")
                .on("?ac=dm", "{\"danum\":1,\"danmuku\":[[1.5,\"top\",\"#FF0000\",null,\"fallback\"]]}");
        DanmakuSourceChain.Options options = options();
        options.apiServers = List.of("https://first.example.com");
        options.fallbackServers = List.of("https://f1.example.com", "https://f2.example.com");
        DanmakuSourceChain.Result result = DanmakuSourceChain.forUrl(http, "https://example.com/video.mp4", options);
        assertEquals(DanmakuSourceChain.MODE_FALLBACK, result.mode);
        assertEquals("https://f1.example.com", result.server);
        assertEquals("fallback", result.comments.get(0).text);
    }

    @Test
    public void collectAllKeepsEverySourceIncludingFallbackNodes() throws Exception {
        FakeDanmakuHttp http = new FakeDanmakuHttp()
                .on("player/pagelist", "{\"data\":[{\"cid\":999}]}")
                .on("comment.bilibili.com/999.xml", "<i><d p=\"1,1,25,16777215\">hi</d></i>")
                .on("?ac=dm", "{\"danum\":1,\"danmuku\":[[1.5,\"top\",\"#FF0000\",null,\"fallback\"]]}");
        DanmakuSourceChain.Options options = options();
        options.fallbackServers = List.of("https://f1.example.com");
        List<DanmakuSourceChain.Result> results =
                DanmakuSourceChain.collectAll(http, "https://www.bilibili.com/video/BV1xx411c7mD", options);
        assertEquals(2, results.size());
        assertEquals(DanmakuSourceChain.MODE_SITE, results.get(0).mode);
        assertEquals("bilibili", results.get(0).server);
        assertEquals("hi", results.get(0).comments.get(0).text);
        assertEquals(DanmakuSourceChain.MODE_FALLBACK, results.get(1).mode);
        assertEquals("https://f1.example.com", results.get(1).server);
        assertEquals("fallback", results.get(1).comments.get(0).text);
    }

    @Test
    public void collectAllReturnsEveryExtcommentNodeThatAnswered() throws Exception {
        FakeDanmakuHttp http = new FakeDanmakuHttp()
                .on("a.example.com", "{\"count\":1,\"comments\":[{\"p\":\"1,1,16777215\",\"m\":\"a\"}]}")
                .on("b.example.com", "{\"count\":1,\"comments\":[{\"p\":\"1,1,16777215\",\"m\":\"b\"}]}");
        DanmakuSourceChain.Options options = options();
        options.apiServers = List.of("https://a.example.com", "https://b.example.com");
        List<DanmakuSourceChain.Result> results =
                DanmakuSourceChain.collectAll(http, "https://example.com/video.mp4", options);
        assertEquals(2, results.size());
        assertEquals("https://a.example.com", results.get(0).server);
        assertEquals("a", results.get(0).comments.get(0).text);
        assertEquals("https://b.example.com", results.get(1).server);
        assertEquals("b", results.get(1).comments.get(0).text);
        assertTrue(results.stream().allMatch(result -> DanmakuSourceChain.MODE_API.equals(result.mode)));
    }

    @Test
    public void collectAllProbesTheAffinityNodeOnlyOnce() throws Exception {
        FakeDanmakuHttp http = new FakeDanmakuHttp()
                .on("remembered.example.com", "{\"count\":1,\"comments\":[{\"p\":\"1,1,16777215\",\"m\":\"remembered\"}]}")
                .on("other.example.com", "{\"count\":1,\"comments\":[{\"p\":\"1,1,16777215\",\"m\":\"other\"}]}");
        DanmakuSourceChain.Options options = options();
        options.apiServers = List.of("https://remembered.example.com", "https://other.example.com");
        options.affinityServer = "https://remembered.example.com";
        options.affinityMode = ResolverAffinityStore.MODE_API;
        List<DanmakuSourceChain.Result> results =
                DanmakuSourceChain.collectAll(http, "https://example.com/video.mp4", options);
        assertEquals(2, results.size());
        assertEquals("https://remembered.example.com", results.get(0).server);
        assertEquals("https://other.example.com", results.get(1).server);
        assertEquals(1, http.calls.stream().filter(call -> call.url.contains("remembered.example.com")).count());
    }

    @Test
    public void collectAllReturnsEmptyForAnEmptyQuery() throws Exception {
        FakeDanmakuHttp http = new FakeDanmakuHttp().on("?ac=dm", "{\"danum\":1,\"danmuku\":[]}");
        assertTrue(DanmakuSourceChain.collectAll(http, "", options()).isEmpty());
        assertEquals(0, http.calls.size());
    }

    @Test
    public void resolveReusesTheRememberedFallbackNode() throws Exception {
        FakeDanmakuHttp http = new FakeDanmakuHttp()
                .on("?ac=dm", "{\"danum\":1,\"danmuku\":[[1.5,\"top\",\"#FF0000\",null,\"remembered\"]]}");
        DanmakuSourceChain.Options options = options();
        options.fallbackServers = List.of("https://f1.example.com", "https://f2.example.com");
        DanmakuSourceChain.Result result = DanmakuSourceChain.resolve(http,
                "https://example.com/v.mp4", options, "fallback:https://f2.example.com");
        assertEquals(DanmakuSourceChain.MODE_FALLBACK, result.mode);
        assertEquals("https://f2.example.com", result.server);
        assertEquals("remembered", result.comments.get(0).text);
        assertTrue(http.calls.stream().allMatch(call -> call.url.contains("f2.example.com")));
    }

    @Test
    public void resolveReusesTheRememberedSiteSource() throws Exception {
        FakeDanmakuHttp http = new FakeDanmakuHttp()
                .on("player/pagelist", "{\"data\":[{\"cid\":999}]}")
                .on("comment.bilibili.com/999.xml", "<i><d p=\"1,1,25,16777215\">hi</d></i>");
        DanmakuSourceChain.Result result = DanmakuSourceChain.resolve(http,
                "https://www.bilibili.com/video/BV1xx411c7mD", options(), "site:bilibili");
        assertEquals(DanmakuSourceChain.MODE_SITE, result.mode);
        assertEquals("bilibili", result.server);
        assertEquals("hi", result.comments.get(0).text);
    }

    @Test
    public void resolveIgnoresANodeTheUserRemoved() throws Exception {
        FakeDanmakuHttp http = new FakeDanmakuHttp()
                .on("?ac=dm", "{\"danum\":1,\"danmuku\":[[1.5,\"top\",\"#FF0000\",null,\"kept\"]]}");
        DanmakuSourceChain.Options options = options();
        options.fallbackServers = List.of("https://kept.example.com");
        assertTrue(DanmakuSourceChain.resolve(http, "https://example.com/v.mp4", options,
                "fallback:https://removed.example.com").isEmpty());
        assertFalse(http.calls.stream().anyMatch(call -> call.url.contains("removed.example.com")));
    }

    @Test
    public void resolveReturnsEmptyForANonChainSource() throws Exception {
        assertTrue(DanmakuSourceChain.resolve(new FakeDanmakuHttp(), "https://example.com/v.mp4",
                options(), "dandanplay").isEmpty());
    }

    @Test
    public void anExhaustedChainIsEmptyRatherThanAnError() throws Exception {
        DanmakuSourceChain.Result result = DanmakuSourceChain.forUrl(new FakeDanmakuHttp(), "https://example.com/v.mp4", options());
        assertTrue(result.isEmpty());
        assertNull(result.server);
        assertNull(result.mode);
    }

    @Test
    public void storedExtraAssociationResolvesTheNextEpisodeWithoutASearch() throws Exception {
        String episodes = "{\"code\":0,\"data\":[{\"seriesHTML\":{\"seriesPlaylinks\":["
                + "{\"url\":\"https://example.com/ep1\"},{\"url\":\"https://example.com/ep2\"}]}}]}";
        FakeDanmakuHttp http = new FakeDanmakuHttp()
                .on("episodesv2", episodes)
                .on("?ac=dm", "{\"danum\":1,\"danmuku\":[[1.5,\"top\",\"#FF0000\",null,\"reused\"]]}");
        DanmakuSourceChain.Options options = options();
        options.fallbackServers = List.of("https://f1.example.com");
        DanmakuHistoryStore.Extra extra = new DanmakuHistoryStore.Extra();
        extra.classType = "动漫";
        extra.id = "8216636";
        extra.site = "qq";
        extra.title = "非人哉";
        extra.year = "2024";
        extra.episodeNumber = 1;
        extra.playlink = "https://example.com/ep1";
        DanmakuSourceChain.Result result = DanmakuSourceChain.forStoredExtra(http, extra, 2, options);
        assertEquals(DanmakuSourceChain.MODE_EXTRA, result.mode);
        assertEquals("https://f1.example.com", result.server);
        assertEquals("reused", result.comments.get(0).text);
        // The stored candidate identifies the work, so the strict 360kan search is never run again.
        assertFalse(http.calls.stream().anyMatch(call -> call.url.contains("api.so.360kan.com/index")));
    }

    @Test
    public void storedExtraMovieUsesTheStoredPage() throws Exception {
        FakeDanmakuHttp http = new FakeDanmakuHttp()
                .on("?ac=dm", "{\"danum\":1,\"danmuku\":[[1.5,\"top\",\"#FF0000\",null,\"movie\"]]}");
        DanmakuSourceChain.Options options = options();
        options.fallbackServers = List.of("https://f1.example.com");
        DanmakuHistoryStore.Extra extra = new DanmakuHistoryStore.Extra();
        extra.classType = "电影";
        extra.id = "1";
        extra.site = "qq";
        extra.title = "某电影";
        extra.playlink = "https://example.com/movie";
        DanmakuSourceChain.Result result = DanmakuSourceChain.forStoredExtra(http, extra, 1, options);
        assertEquals(DanmakuSourceChain.MODE_EXTRA, result.mode);
        assertEquals("movie", result.comments.get(0).text);
    }

    @Test
    public void storedExtraWithoutAnIdentityIsEmpty() throws Exception {
        DanmakuHistoryStore.Extra extra = new DanmakuHistoryStore.Extra();
        extra.classType = "动漫";
        extra.title = "非人哉";
        assertTrue(DanmakuSourceChain.forStoredExtra(new FakeDanmakuHttp(), extra, 1, options()).isEmpty());
    }

    @Test
    public void titleAssociationResolvesTheEpisodeAndReentersTheUrlChain() throws Exception {
        // A cached seriesPlaylinks set lets the association resolve without extra API calls.
        String search = "{\"data\":{\"longData\":{\"rows\":[{\"cat_name\":\"动漫\",\"en_id\":\"55\",\"titleTxt\":\"某番\","
                + "\"year\":\"2024\",\"playlinks\":{\"qq\":\"https://example.com/ep1\"},"
                + "\"seriesSite\":\"qq\",\"seriesPlaylinks\":[\"https://example.com/ep1\"]}]}}}";
        FakeDanmakuHttp http = new FakeDanmakuHttp()
                .on("api.so.360kan.com/index", search)
                .on("?ac=dm", "{\"danum\":1,\"danmuku\":[[1.5,\"top\",\"#FF0000\",null,\"assoc\"]]}");
        DanmakuSourceChain.Options options = options();
        options.fallbackServers = List.of("https://f1.example.com");
        DanmakuSourceChain.Result result = DanmakuSourceChain.forTitleAssociation(http, "某番", 1, options);
        assertEquals(DanmakuSourceChain.MODE_EXTRA, result.mode);
        assertEquals("https://example.com/ep1", result.playlink);
        assertNotNull(result.candidate);
        assertEquals("某番", result.label);
        assertEquals("assoc", result.comments.get(0).text);
    }

    @Test
    public void titleAssociationRefusesAmbiguousOrDisabledMatches() throws Exception {
        String twoWorks = "{\"data\":{\"longData\":{\"rows\":["
                + "{\"cat_name\":\"动漫\",\"en_id\":\"1\",\"titleTxt\":\"某番\",\"year\":\"2024\",\"playlinks\":{\"qq\":\"https://a\"}},"
                + "{\"cat_name\":\"动漫\",\"en_id\":\"2\",\"titleTxt\":\"某番\",\"year\":\"2024\",\"playlinks\":{\"qq\":\"https://b\"}}"
                + "]}}}";
        FakeDanmakuHttp http = new FakeDanmakuHttp().on("api.so.360kan.com/index", twoWorks);
        assertTrue(DanmakuSourceChain.forTitleAssociation(http, "某番", 1, options()).isEmpty());

        DanmakuSourceChain.Options disabled = options();
        disabled.autoSearchAssociate = false;
        FakeDanmakuHttp untouched = new FakeDanmakuHttp().on("api.so.360kan.com/index", twoWorks);
        assertTrue(DanmakuSourceChain.forTitleAssociation(untouched, "某番", 1, disabled).isEmpty());
        assertEquals(0, untouched.calls.size());
    }

    @Test
    public void titleAssociationNeedsAConcreteEpisode() throws Exception {
        FakeDanmakuHttp http = new FakeDanmakuHttp();
        assertTrue(DanmakuSourceChain.forTitleAssociation(http, "某番", null, options()).isEmpty());
        assertTrue(DanmakuSourceChain.forTitleAssociation(http, "", 1, options()).isEmpty());
        assertEquals(0, http.calls.size());
    }
}
