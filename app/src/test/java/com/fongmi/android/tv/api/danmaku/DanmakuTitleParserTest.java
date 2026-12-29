package com.fongmi.android.tv.api.danmaku;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class DanmakuTitleParserTest {

    @Test
    public void formatsEpisodeSuffixNames() {
        assertEquals("名侦探柯南 E123", DanmakuTitleParser.formatFileName("名侦探柯南 - 第123话"));
        assertEquals("Anime E01", DanmakuTitleParser.formatFileName("Anime - 01 [1080p]"));
        // The script keeps the raw digit capture, so "S02E05" stays padded.
        assertEquals("Some Show S02E05", DanmakuTitleParser.formatFileName("Some Show S02E05 1080p"));
        assertEquals("Movie (2019)", DanmakuTitleParser.formatFileName("Movie.2019.1080p"));
        assertNull(DanmakuTitleParser.formatFileName("plain-name-without-episode"));
    }

    @Test
    public void parsesSeasonAndEpisodeOutOfAFileName() {
        DanmakuTitleParser.Title title = DanmakuTitleParser.parseFileName("Some Show S02E05 1080p");
        assertEquals("Some Show", title.name);
        assertEquals(2, title.season);
        assertEquals(5, title.episode);

        DanmakuTitleParser.Title chinese = DanmakuTitleParser.parseFileName("名侦探柯南 - 第123话");
        assertEquals("名侦探柯南", chinese.name);
        assertEquals(0, chinese.season);
        assertEquals(123, chinese.episode);
        assertEquals("名侦探柯南", chinese.full());
    }

    @Test
    public void extractsEpisodeNumberFromAFileName() {
        assertEquals(Integer.valueOf(2), DanmakuTitleParser.episodeNumber("Show.S01E02.1080p.mkv"));
        assertEquals(Integer.valueOf(123), DanmakuTitleParser.episodeNumber("名侦探柯南 - 第123话"));
        // Bracketed spider names tag the page as [Pxx]; the formatter reads the P-tag number.
        assertEquals(Integer.valueOf(2),
                DanmakuTitleParser.episodeNumber("[306.5MB][P02]2 房子租了不住是浪费！.mp4 【汉化日记】"));
        assertNull(DanmakuTitleParser.episodeNumber("no-episode-here"));
    }

    @Test
    public void detectsTheChangingNumberAcrossSiblingFiles() {
        assertArrayEquals(new int[]{2, 3},
                DanmakuTitleParser.getSeriesEpisodes("Show.S01E02.mkv", "Show.S01E03.mkv"));
        assertArrayEquals(new int[]{1, 12},
                DanmakuTitleParser.getSeriesEpisodes("Show E01", "Show E12"));
        assertNull(DanmakuTitleParser.getSeriesEpisodes("Show.S01E02.mkv", "Other.S01E03.mkv"));
        assertNull(DanmakuTitleParser.getSeriesEpisodes("Show.S01E02.mkv", "Show.S02E02.mkv"));
    }

    @Test
    public void appliesWinuiAndJavaStyleTitleReplaceRules() {
        String winui = "[{\"rules\":[{\"^〔(.-)〕\":\"%1\"},{\"^.*《(.-)》\":\"%1\"}]}]";
        assertEquals("测试动画", DanmakuTitleParser.titleReplace("〔测试动画〕", winui));
        assertEquals("动画名", DanmakuTitleParser.titleReplace("前缀《动画名》", winui));
        assertEquals("动画名", DanmakuTitleParser.titleReplace("动画名", winui));

        // Java users may prefer the $n form; backslashes are kept out of the fixture because a
        // JSON string needs them doubled, which is a property of JSON rather than of this parser.
        String javaStyle = "[{\"rules\":[{\"^《(.*?)》\":\"$1\"}]}]";
        assertEquals("动画名", DanmakuTitleParser.titleReplace("《动画名》", javaStyle));

        // A rule pasted from a JSON file arrives with the backslash already doubled; the parser
        // must compile the decoded form and leave the escape intact.
        String escaped = "[{\"rules\":[{\"^\\\\[(.*?)\\\\]\":\"$1\"}]}]";
        assertEquals("动画名", DanmakuTitleParser.titleReplace("[动画名]", escaped));
        assertEquals("动画名", DanmakuTitleParser.titleReplace("动画名", "not-json"));
    }

    @Test
    public void convertsChineseNumeralsForSeasonTitles() {
        assertEquals(2, DanmakuTitleParser.chineseToNumber("二"));
        assertEquals(12, DanmakuTitleParser.chineseToNumber("十二"));
        assertEquals(20, DanmakuTitleParser.chineseToNumber("二十"));
        assertEquals(2, DanmakuTitleParser.chineseToNumber("2"));
        assertEquals("二", DanmakuTitleParser.numberToChinese(2));
        assertEquals("十二", DanmakuTitleParser.numberToChinese(12));
        assertEquals("一", DanmakuTitleParser.numberToChinese(1));
    }

    @Test
    public void mediaTitleIgnoresTheTrailingClassSegment() {
        DanmakuTitleParser.Title title = DanmakuTitleParser.parseMediaTitle("Some Show S02E05|电视剧");
        assertEquals("Some Show", title.name);
        assertEquals(5, title.episode);
    }
}
