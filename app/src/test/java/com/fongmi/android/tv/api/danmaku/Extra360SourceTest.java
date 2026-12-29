package com.fongmi.android.tv.api.danmaku;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

public class Extra360SourceTest {

    private static final String SEARCH = "{\"data\":{\"longData\":{\"rows\":[{"
            + "\"cat_name\":\"电视剧\",\"en_id\":\"123\",\"titleTxt\":\"某剧\",\"year\":\"2024\","
            + "\"playlinks\":{\"qq\":\"https://v.qq.com/x/cover/aaa.html\",\"youku\":\"https://v.youku.com/v_show/id_bbb.html\"},"
            + "\"seriesSite\":\"qq\","
            + "\"seriesPlaylinks\":[\"https://v.qq.com/x/cover/aaa/1.html\",{\"url\":\"https://v.qq.com/x/cover/aaa/2.html\"}]"
            + "}]}}}";

    @Test
    public void parsesSearchRowsIntoCandidatesAndCachesSeries() {
        Extra360Source.SearchResult result = Extra360Source.parseSearch(SEARCH);
        assertEquals(2, result.items.size());
        assertEquals("qq", result.items.get(0).site);
        assertEquals("腾讯", result.items.get(0).siteName);
        assertEquals("youku", result.items.get(1).site);
        assertEquals("电视剧", result.items.get(0).classType);
        assertEquals("2024", result.items.get(0).year);
        assertNotNull(result.series.get("123"));
    }

    @Test
    public void rejectsUnsafePlaylinksAndNonObjectiveClasses() {
        String json = "{\"data\":{\"longData\":{\"rows\":[{\"cat_name\":\"综艺\",\"en_id\":\"9\",\"titleTxt\":\"某综艺\","
                + "\"playlinks\":{\"qq\":\"ftp://x\"}}]}}}";
        Extra360Source.SearchResult result = Extra360Source.parseSearch(json);
        assertEquals(0, result.items.size());
    }

    @Test
    public void strictSelectionNeedsAnExactUniqueWork() {
        Extra360Source.SearchResult result = Extra360Source.parseSearch(SEARCH);
        Extra360Source.Candidate candidate = Extra360Source.chooseStrict(result, "某剧");
        assertNotNull(candidate);
        // 腾讯 is first in the script's preference order.
        assertEquals("qq", candidate.site);
        assertNull(Extra360Source.chooseStrict(result, "别的剧"));

        String twoWorks = "{\"data\":{\"longData\":{\"rows\":["
                + "{\"cat_name\":\"电视剧\",\"en_id\":\"1\",\"titleTxt\":\"某剧\",\"year\":\"2024\",\"playlinks\":{\"qq\":\"https://a\"}},"
                + "{\"cat_name\":\"电视剧\",\"en_id\":\"2\",\"titleTxt\":\"某剧\",\"year\":\"2024\",\"playlinks\":{\"qq\":\"https://b\"}}"
                + "]}}}";
        assertNull(Extra360Source.chooseStrict(Extra360Source.parseSearch(twoWorks), "某剧"));
    }

    @Test
    public void titleNormalisationAndYearSplitting() {
        // Bracketed remarks are stripped; a fully bracketed title collapses to empty (script behaviour).
        assertEquals("某剧", Extra360Source.normalizeAutoTitle("某剧【完结】 (2024)"));
        assertEquals("", Extra360Source.normalizeAutoTitle("【某剧】 (2024)"));
        String[] parts = Extra360Source.splitAutoTitleYear("某剧 (2024)");
        assertEquals("某剧", parts[0]);
        assertEquals("2024", parts[1]);
        assertEquals("某剧", Extra360Source.leadingChineseTitle("某剧S01E02"));
        assertNull(Extra360Source.leadingChineseTitle("Some Show"));
        assertTrue(Extra360Source.isChinese("某剧"));
        assertFalse(Extra360Source.isChinese("Show"));
    }

    @Test
    public void autoSearchTitlesPreferTheLeadingChineseRun() {
        // The leading CJK run only becomes a separate candidate when it differs from the clean title.
        assertEquals(List.of("某剧", "某剧 S02"), Extra360Source.buildAutoSearchTitles("某剧 S02 (2024)", false, null));
        assertEquals(List.of("某剧第二季"), Extra360Source.buildAutoSearchTitles("某剧第二季 (2024)", false, null));
        assertEquals(List.of("Some Show"), Extra360Source.buildAutoSearchTitles("Some Show (2024)", false, null));
        assertEquals(List.of("某剧", "Some Show"), Extra360Source.buildAutoSearchTitles("Some Show", true, "某剧"));
    }

    @Test
    public void buildsEpisodeRowsFromStringsAndObjects() {
        String json = "{\"code\":0,\"data\":[{\"seriesHTML\":{\"seriesPlaylinks\":[\"https://row\",{\"url\":\"https://obj\"}]}}]}";
        List<Extra360Source.Episode> episodes = Extra360Source.parseEpisodesV2(json, "https://playlink");
        assertEquals(2, episodes.size());
        assertEquals(1, episodes.get(0).index);
        // A string row prefers the row level playlink, exactly like extract_episode_url.
        assertEquals("https://playlink", episodes.get(0).url);
        assertEquals("https://obj", episodes.get(1).url);
        assertEquals(0, Extra360Source.parseEpisodesV2("{\"code\":1}", "https://x").size());
    }

    @Test
    public void parsesV1EpisodeBatchesAndNumbers() {
        String v1 = "{\"data\":{\"allepidetail\":{\"qq\":[{\"playlink_num\":\"1\",\"url\":\"https://e1\"},{\"playlink_num\":\"2\",\"url\":\"https://e2\"}]}}}";
        List<Extra360Source.Episode> episodes = Extra360Source.parseEpisodesV1(v1, "qq");
        assertEquals(2, episodes.size());
        assertEquals("https://e2", episodes.get(1).url);
        assertEquals(Integer.valueOf(30), Extra360Source.parseNumber("{\"data\":{\"allupinfo\":{\"qq\":30}}}", "qq"));
        assertNull(Extra360Source.parseNumber("{}", "qq"));
    }

    @Test
    public void resolveEpisodeWalksTheCachedSeries() {
        Extra360Source.SearchResult result = Extra360Source.parseSearch(SEARCH);
        Extra360Source.Candidate candidate = Extra360Source.chooseStrict(result, "某剧");
        assertNotNull(candidate);
        FakeDanmakuHttp http = new FakeDanmakuHttp();
        assertEquals("https://v.qq.com/x/cover/aaa/2.html",
                Extra360Source.resolveEpisode(http, result, candidate, 2));
        assertNull(Extra360Source.resolveEpisode(http, result, candidate, 9));
        // The cached series covers everything, so no network call is needed.
        assertEquals(0, http.calls.size());
    }

    @Test
    public void resolveEpisodeFallsBackToTheV2Endpoint() {
        String row = "{\"data\":{\"longData\":{\"rows\":[{\"cat_name\":\"动漫\",\"en_id\":\"77\",\"titleTxt\":\"某番\","
                + "\"playlinks\":{\"qq\":\"https://v.qq.com/x/cover/c.html\"}}]}}}";
        Extra360Source.SearchResult result = Extra360Source.parseSearch(row);
        Extra360Source.Candidate candidate = Extra360Source.chooseStrict(result, "某番");
        assertNotNull(candidate);
        // Object rows carry their own url; string rows would fall back to the row playlink.
        FakeDanmakuHttp http = new FakeDanmakuHttp().on("episodesv2",
                "{\"code\":0,\"data\":[{\"seriesHTML\":{\"seriesPlaylinks\":[{\"url\":\"https://e1\"},{\"url\":\"https://e2\"}]}}]}");
        assertEquals("https://e2", Extra360Source.resolveEpisode(http, result, candidate, 2));
        assertEquals(1, http.calls.size());
    }

    @Test
    public void tmdbParsesLocalizedTitles() {
        assertEquals("某剧", TmdbClient.parseTitle("{\"results\":[{\"name\":\"某剧\"}]}", "tv"));
        assertEquals("某电影", TmdbClient.parseTitle("{\"results\":[{\"title\":\"某电影\"}]}", "movie"));
        assertNull(TmdbClient.parseTitle("{\"results\":[]}", "tv"));
    }

    @Test
    public void tmdbAcceptsOnlyASingleSameYearChineseCandidate() {
        String unique = "{\"results\":[{\"name\":\"某剧\",\"first_air_date\":\"2024-01-01\"},"
                + "{\"name\":\"Other Show\",\"first_air_date\":\"2024-02-02\"}]}";
        assertEquals("某剧", TmdbClient.parseUniqueTvTitle(unique, "2024"));

        String ambiguous = "{\"results\":[{\"name\":\"某剧\",\"first_air_date\":\"2024-01-01\"},"
                + "{\"name\":\"另一剧\",\"first_air_date\":\"2024-03-03\"}]}";
        assertNull(TmdbClient.parseUniqueTvTitle(ambiguous, "2024"));

        String wrongYear = "{\"results\":[{\"name\":\"某剧\",\"first_air_date\":\"2020-01-01\"}]}";
        assertNull(TmdbClient.parseUniqueTvTitle(wrongYear, "2024"));
    }

    @Test
    public void tmdbKeyIsStoredBase64() {
        assertTrue(TmdbClient.isConfigured(DanmakuSettingDefaults.TMDB_KEY));
        assertFalse(TmdbClient.isConfigured("short"));
        assertEquals(32, TmdbClient.decodeKey(DanmakuSettingDefaults.TMDB_KEY).length());
    }

    @Test
    public void tmdbSearchCallCarriesTheExpectedParameters() {
        DanmakuHttp.Call call = TmdbClient.searchCall("key", "某剧", "tv");
        assertTrue(call.url.startsWith(TmdbClient.SEARCH_API + "tv?"));
        assertTrue(call.url.contains("api_key=key"));
        assertTrue(call.url.contains("&language=zh-CN"));
        assertTrue(TmdbClient.autoTvCall("k", "q", "2024").url.contains("first_air_date_year=2024"));
    }
}
