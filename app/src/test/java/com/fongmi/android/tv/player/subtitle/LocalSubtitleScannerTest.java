package com.fongmi.android.tv.player.subtitle;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

/** Selection rules for subtitles sitting next to a local video. */
public class LocalSubtitleScannerTest {

    @Test
    public void prefersSubtitlesWithTheSameBaseName() {
        List<String> picked = LocalSubtitleScanner.pick(List.of(
                "Show.S01E01.zh.ass",
                "Show.S01E02.zh.ass",
                "Show.S01E02.mkv"
        ), "Show.S01E02.mkv");
        assertEquals(List.of("Show.S01E02.zh.ass"), picked);
    }

    @Test
    public void acceptsLanguageSuffixes() {
        List<String> picked = LocalSubtitleScanner.pick(List.of(
                "movie.chs.srt",
                "movie.en.vtt",
                "other.srt"
        ), "movie.mp4");
        assertEquals(List.of("movie.chs.srt", "movie.en.vtt"), picked);
    }

    @Test
    public void fallsBackToEverySubtitleInTheFolder() {
        List<String> picked = LocalSubtitleScanner.pick(List.of(
                "b.srt",
                "a.ass",
                "movie.mkv"
        ), "unrelated.mkv");
        assertEquals(List.of("a.ass", "b.srt"), picked);
    }

    @Test
    public void ignoresNonSubtitleFiles() {
        assertTrue(LocalSubtitleScanner.pick(List.of("poster.jpg", "movie.nfo", "movie.mkv"), "movie.mkv").isEmpty());
    }

    @Test
    public void handlesUrlSuffixedNames() {
        List<String> picked = LocalSubtitleScanner.pick(List.of("movie.srt?token=1"), "movie.mkv");
        assertEquals(1, picked.size());
    }
}
