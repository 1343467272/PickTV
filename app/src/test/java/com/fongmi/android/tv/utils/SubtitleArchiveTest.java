package com.fongmi.android.tv.utils;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class SubtitleArchiveTest {

    @Test
    public void detectsZipArchivesByNameOrUrl() {
        assertTrue(SubtitleArchive.isZip("bundle.zip", ""));
        assertTrue(SubtitleArchive.isZip("", "https://example.com/bundle.ZIP"));
        assertTrue(SubtitleArchive.isZip("movie.srt", "https://example.com/a.zip?v=1"));
        // A ".zip" that only appears in the query string is not the downloaded file name.
        assertFalse(SubtitleArchive.isZip("movie.srt", "https://example.com/download?id=1&file=a.zip"));
        assertFalse(SubtitleArchive.isZip("movie.srt", "https://example.com/a.srt"));
        assertFalse(SubtitleArchive.isZip(null, null));
    }

    @Test
    public void acceptsSupportedSubtitlesAndArchivesOnly() {
        assertTrue(SubtitleArchive.isSupported("movie.srt", ""));
        assertTrue(SubtitleArchive.isSupported("", "https://example.com/a.ass?token=1"));
        assertTrue(SubtitleArchive.isSupported("movie.vtt", ""));
        assertTrue(SubtitleArchive.isSupported("", "https://example.com/a.ttml#frag"));
        assertTrue(SubtitleArchive.isSupported("bundle.zip", ""));
        assertFalse(SubtitleArchive.isSupported("movie.mp4", "https://example.com/a.mkv"));
        assertFalse(SubtitleArchive.isSupported("", ""));
    }

    @Test
    public void ignoresUrlQueryAndFragmentWhenMatching() {
        assertTrue(SubtitleArchive.isSupported("", "https://example.com/a.srt?name=x.zip"));
        assertFalse(SubtitleArchive.isSupported("", "https://example.com/readme.txt?v=.srt"));
    }
}
