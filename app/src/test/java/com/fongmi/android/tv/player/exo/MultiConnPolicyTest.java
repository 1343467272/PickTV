package com.fongmi.android.tv.player.exo;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.media3.common.C;

import org.junit.Test;

/**
 * Pure-logic coverage for the multi-connection decision policy: which URLs may be split, when a
 * probe result allows it, and how the byte ranges are laid out. The data source itself is only
 * the transport around this policy, so these are the rules that must not regress.
 */
public class MultiConnPolicyTest {

    private static final long MIB = 1024L * 1024;

    @Test
    public void playlistsAreNeverParallelised() {
        assertTrue(MultiConnPolicy.isPlaylistUrl("http://cdn/a.m3u8"));
        assertTrue(MultiConnPolicy.isPlaylistUrl("http://cdn/a.M3U8?token=1"));
        assertTrue(MultiConnPolicy.isPlaylistUrl("http://cdn/a.mpd#frag"));
        assertTrue(MultiConnPolicy.isPlaylistUrl("http://cdn/live/index.m3u"));
        assertFalse(MultiConnPolicy.isPlaylistUrl("http://cdn/a.mp4"));
        assertFalse(MultiConnPolicy.isPlaylistUrl("http://cdn/a.mp4?file=b.m3u8"));
        assertFalse(MultiConnPolicy.isPlaylistUrl("http://cdn/stream?id=1"));
        assertFalse(MultiConnPolicy.isPlaylistUrl(""));
        assertFalse(MultiConnPolicy.isPlaylistUrl(null));
    }

    @Test
    public void manifestMimeTypesAreDetected() {
        assertTrue(MultiConnPolicy.isManifestMime("application/vnd.apple.mpegurl"));
        assertTrue(MultiConnPolicy.isManifestMime("APPLICATION/DASH+XML"));
        assertTrue(MultiConnPolicy.isManifestMime("application/vnd.ms-sstr+xml"));
        assertFalse(MultiConnPolicy.isManifestMime("video/mp4"));
        assertFalse(MultiConnPolicy.isManifestMime("video/mp2t"));
        assertFalse(MultiConnPolicy.isManifestMime(null));
    }

    @Test
    public void streamingSourcesStayOnOneConnection() {
        assertTrue(MultiConnPolicy.isStreamingSource(null, "http://cdn/a.m3u8?t=1"));
        assertTrue(MultiConnPolicy.isStreamingSource("application/vnd.apple.mpegurl", "http://cdn/a"));
        assertFalse(MultiConnPolicy.isStreamingSource("video/mp4", "http://cdn/a.mp4"));
        // A "***|||"-split URL keeps only its first part for the decision.
        assertFalse(MultiConnPolicy.isStreamingSource(null, "http://cdn/a.mp4***http://cdn/b.mp4|||600000"));
        assertTrue(MultiConnPolicy.isStreamingSource(null, "http://cdn/a.m3u8***http://cdn/b.mp4|||600000"));
    }

    @Test
    public void onlyWholeFileReadsAreCandidates() {
        assertTrue(MultiConnPolicy.isParallelCandidate(0, C.LENGTH_UNSET));
        assertTrue(MultiConnPolicy.isParallelCandidate(8 * MIB, C.LENGTH_UNSET));
        assertFalse(MultiConnPolicy.isParallelCandidate(0, MIB));
        assertFalse(MultiConnPolicy.isParallelCandidate(-1, C.LENGTH_UNSET));
    }

    @Test
    public void probeMustHonourRangesAndReportSize() {
        assertTrue(MultiConnPolicy.shouldParallelize(206, 10 * MIB, 0, "video/mp4"));
        assertTrue(MultiConnPolicy.shouldParallelize(206, 10 * MIB, 4 * MIB, "video/mp4"));
        assertFalse("a plain 200 means the server ignored Range", MultiConnPolicy.shouldParallelize(200, 10 * MIB, 0, "video/mp4"));
        assertFalse("ranged but too short to be worth splitting", MultiConnPolicy.shouldParallelize(206, MIB, 0, "video/mp4"));
        assertFalse("unknown total", MultiConnPolicy.shouldParallelize(206, -1, 0, "video/mp4"));
        assertFalse("still a playlist", MultiConnPolicy.shouldParallelize(206, 10 * MIB, 0, "application/vnd.apple.mpegurl"));
        assertFalse("position past the end", MultiConnPolicy.shouldParallelize(206, 4 * MIB, 4 * MIB, "video/mp4"));
    }

    @Test
    public void totalLengthComesFromContentRangeThenContentLength() {
        assertEquals(12_345L, MultiConnPolicy.parseTotalLength("bytes 0-0/12345", "999"));
        assertEquals(4_096L, MultiConnPolicy.parseTotalLength(null, "4096"));
        assertEquals(4_096L, MultiConnPolicy.parseTotalLength("", " 4096 "));
        assertEquals(-1L, MultiConnPolicy.parseTotalLength("bytes 0-0/*", null));
        assertEquals(-1L, MultiConnPolicy.parseTotalLength("bytes 0-0/0", null));
        assertEquals(-1L, MultiConnPolicy.parseTotalLength("bytes 0-0/abc", null));
        assertEquals(-1L, MultiConnPolicy.parseTotalLength(null, null));
    }

    @Test
    public void connectionCountNeverExceedsWhatTheFileCanKeepBusy() {
        assertEquals(3, MultiConnPolicy.planSegmentCount(10 * MIB, 3, MIB));
        assertEquals(3, MultiConnPolicy.planSegmentCount(3 * MIB, 3, MIB));
        assertEquals(2, MultiConnPolicy.planSegmentCount(2 * MIB, 3, MIB));
        assertEquals(1, MultiConnPolicy.planSegmentCount(MIB, 3, MIB));
        assertEquals(6, MultiConnPolicy.planSegmentCount(100 * MIB, 6, MIB));
        assertEquals(0, MultiConnPolicy.planSegmentCount(0, 3, MIB));
    }

    @Test
    public void rangesTileTheWindowWithoutGapsOrOverlap() {
        long[] windows = {3 * MIB, 10 * MIB + 7, 5_000_000L};
        for (long remaining : windows) {
            for (int count = 1; count <= 4; count++) {
                long expected = 0;
                for (int index = 0; index < count; index++) {
                    assertEquals("start of segment " + index, expected, MultiConnPolicy.segmentStart(remaining, index, count));
                    long length = MultiConnPolicy.segmentLength(remaining, index, count);
                    assertTrue("segment " + index + " must not be empty", length > 0);
                    expected += length;
                }
                assertEquals("segments must cover the window exactly", remaining, expected);
            }
        }
    }

    @Test
    public void rangesStayInsideTheWindow() {
        long remaining = 3 * MIB + 1;
        // The remainder is added to the first segments, so they are one byte longer.
        assertEquals(0, MultiConnPolicy.segmentStart(remaining, 0, 3));
        assertEquals(MIB + 1, MultiConnPolicy.segmentStart(remaining, 1, 3));
        assertEquals(2 * MIB + 1, MultiConnPolicy.segmentStart(remaining, 2, 3));
        assertEquals(MIB + 1, MultiConnPolicy.segmentLength(remaining, 0, 3));
        assertEquals(MIB, MultiConnPolicy.segmentLength(remaining, 1, 3));
        assertEquals(MIB, MultiConnPolicy.segmentLength(remaining, 2, 3));
        assertEquals(0, MultiConnPolicy.segmentLength(remaining, 3, 3));
    }
}
