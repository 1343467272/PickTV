package com.fongmi.android.tv.api;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.fongmi.android.tv.bean.Danmaku;

import org.junit.Test;

import java.util.List;

import okhttp3.HttpUrl;

public class DanmakuApiTest {

    @Test
    public void identifiesTokenizedLogVarEntry() {
        assertTrue(DanmakuApi.looksLikeLogVar("http://192.168.1.2:9321/kyc134346"));
        assertFalse(DanmakuApi.looksLikeLogVar("http://example.com/api/v2/search/anime"));
        assertFalse(DanmakuApi.looksLikeLogVar("https://example.com/danmaku"));
    }

    @Test
    public void preservesTokenPrefixWhenBuildingLogVarApi() {
        HttpUrl entry = HttpUrl.get("http://192.168.1.2:9321/kyc134346");
        assertEquals("http://192.168.1.2:9321/kyc134346/api/v2/search/anime",
                DanmakuApi.append(entry, "api/v2/search/anime").toString());
        assertEquals("http://192.168.1.2:9321/kyc134346/api/v2/comment/12194",
                DanmakuApi.append(entry, "api/v2/comment/12194").toString());
    }

    @Test
    public void extractsEpisodeNumberFromCommonNames() {
        assertEquals(Integer.valueOf(12), DanmakuApi.episodeNumber("第12集"));
        assertEquals(Integer.valueOf(3), DanmakuApi.episodeNumber("EP03"));
        assertEquals(Integer.valueOf(2), DanmakuApi.episodeNumber("S01E02"));
        assertEquals(Integer.valueOf(10), DanmakuApi.episodeNumber("第2季 第10集"));
        assertEquals(Integer.valueOf(12), DanmakuApi.episodeNumber("12集"));
        assertEquals(Integer.valueOf(10), DanmakuApi.episodeNumber("10. 某种标题"));
        assertNull(DanmakuApi.episodeNumber("特别篇"));
        assertNull(DanmakuApi.episodeNumber("2024"));
    }

    @Test
    public void extractsEpisodeNumberFromBracketedSpiderNames() {
        // Regression (汉化日记 第一季): the spider returns episode names that look like
        // "[341.4MB][P03]3 我爱工作使我快乐！.mp4 【汉化日记】" and carry no plain
        // 第N集/EPn marker. Those used to parse to null, which made pickEpisode fall back
        // to the first catalogue entry, so episode 2 played episode 1's danmaku.
        assertEquals(Integer.valueOf(1),
                DanmakuApi.episodeNumber("[306.5MB][P01]1 人人都是垃圾堆里捡来的.mp4 【汉化日记】"));
        assertEquals(Integer.valueOf(2),
                DanmakuApi.episodeNumber("[306.5MB][P02]2 房子租了不住是浪费！.mp4 【汉化日记】"));
        assertEquals(Integer.valueOf(10),
                DanmakuApi.episodeNumber("[461.7MB][P10]10 人类是恒温动物.mp4【汉化日记】"));
    }

    @Test
    public void matchesBracketedSpiderNameToItsOwnEpisode() {
        Danmaku first = item("汉化日记", 1, 0);
        Danmaku second = item("汉化日记", 2, 0);
        assertEquals(second, DanmakuApi.matchEpisode(List.of(first, second), "汉化日记",
                "[306.5MB][P02]2 房子租了不住是浪费！.mp4 【汉化日记】"));
    }

    @Test
    public void selectsExactThenNearestEpisodeInProviderOrder() {
        Danmaku one = item("1", 1, 0);
        Danmaku six = item("6", 6, 1);
        Danmaku ten = item("10", 10, 2);
        assertEquals(six, DanmakuApi.matchEpisode(List.of(one, six, ten), "第6集"));
        assertEquals(six, DanmakuApi.matchEpisode(List.of(one, six, ten), "第8集"));
        assertEquals(one, DanmakuApi.matchEpisode(List.of(one, six, ten), "特别篇"));
    }

    @Test
    public void staysInsideTheBestAnimeInsteadOfCrossingShows() {
        Danmaku otherShow = item("海贼王", 5, 0);
        Danmaku first = item("火影忍者", 1, 1);
        Danmaku ninth = item("火影忍者", 9, 1);
        // The old catalogue-wide search returned 海贼王 第5集 for 第5集; the title-aware
        // match must stay inside 火影忍者 and pick its closest episode instead.
        assertEquals(first, DanmakuApi.matchEpisode(List.of(otherShow, first, ninth), "火影忍者", "第5集"));
    }

    @Test
    public void respectsSeasonWhenBothTitlesDeclareOne() {
        Danmaku season1 = item("斗破苍穹", 1, 0);
        Danmaku season2 = item("斗破苍穹 第二季", 1, 1);
        assertEquals(season2, DanmakuApi.matchEpisode(List.of(season1, season2), "斗破苍穹 第二季", "第1集"));
        assertEquals(season1, DanmakuApi.matchEpisode(List.of(season1, season2), "斗破苍穹", "第1集"));
    }

    /**
     * A show's 集数修正 (learned from the manual-search long-press reference) shifts the parsed video
     * episode number before matching: video episode 5 with delta +4 has to find catalogue episode 9.
     */
    @Test
    public void appliesTheShowEpisodeCorrectionToTheParsedNumber() {
        assertEquals(Integer.valueOf(9), DanmakuApi.adjustEpisodeNumber("第5集", 4));
        assertEquals(Integer.valueOf(1), DanmakuApi.adjustEpisodeNumber("第5集", -4));
        assertEquals(Integer.valueOf(12), DanmakuApi.adjustEpisodeNumber("第10集", 2));
        assertEquals(Integer.valueOf(3), DanmakuApi.adjustEpisodeNumber("EP03", 0));
        assertNull(DanmakuApi.adjustEpisodeNumber("特别篇", 4));
        assertNull(DanmakuApi.adjustEpisodeNumber(null, 4));
    }

    /** The corrected number is what the episode picker receives, still inside the best anime. */
    @Test
    public void correctedTargetPicksTheShiftedEpisodeInsideTheSameAnime() {
        Danmaku five = item("某剧", 5, 0);
        Danmaku nine = item("某剧", 9, 0);
        assertEquals(nine, DanmakuMatcher.match(List.of(five, nine), "某剧", Integer.valueOf(9)));
        assertEquals(five, DanmakuMatcher.match(List.of(five, nine), "某剧", Integer.valueOf(5)));
    }

    @Test
    public void blankNameKeepsLegacyCatalogueWideBehaviour() {
        Danmaku otherShow = item("海贼王", 5, 0);
        Danmaku first = item("火影忍者", 1, 1);
        assertEquals(otherShow, DanmakuApi.matchEpisode(List.of(otherShow, first), "第5集"));
    }

    @Test
    public void derivesASearchKeywordFromARememberedCatalogueTitle() {
        // The user often searches with a more specific keyword ("斗破苍穹 第1季") than the vod
        // name ("斗破苍穹"), and the catalogue title carries a year/tag/from-site suffix. Strip
        // them so an older record without a stored work id can still find its work again.
        assertEquals("斗破苍穹 第1季",
                DanmakuApi.deriveCatalogueQuery("斗破苍穹 第1季(2017)【3D动漫】from tencent"));
        assertEquals("斗破苍穹年番",
                DanmakuApi.deriveCatalogueQuery("斗破苍穹年番(2022)【3D动漫】from tencent"));
        assertEquals("", DanmakuApi.deriveCatalogueQuery(""));
        assertEquals("", DanmakuApi.deriveCatalogueQuery(null));
    }

    private Danmaku item(String anime, int episode, int order) {
        return item(anime, anime + "-" + episode, episode, order);
    }

    private Danmaku item(String anime, String id, int episode, int order) {
        return Danmaku.catalog("第" + episode + "集", "http://example.com/" + id, "test", anime,
                "第" + episode + "集", episode, id, order);
    }
}
