package com.fongmi.android.tv.player;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Rules for reusing the session the host pre-transcoded for the next episode: only the episode it was
 * made for, only when playback starts at the beginning, only with the same profile, and only while
 * the preload is fresh. Getting this wrong either plays the wrong episode or leaves a host encoder
 * running for a stream nobody adopts.
 */
public class WindowsPreloadsTest {

    private static final long NOW = 1_000_000_000L;
    private static final String PROFILE = "off";

    private static WindowsPreloads.Entry entry(String key, String profile, long createdAtMs) {
        return new WindowsPreloads.Entry(key, profile, "s1", "http://host:8099/hls/s1/index.m3u8", 0, createdAtMs);
    }

    @Test
    public void freshPreloadAtTheStartIsAdoptable() {
        assertTrue(WindowsPreloads.adoptable(entry("ep", PROFILE, NOW), PROFILE, 0, NOW));
        assertTrue(WindowsPreloads.adoptable(entry("ep", PROFILE, NOW), PROFILE, 0.5, NOW));
    }

    @Test
    public void resumePositionIsNotAdoptable() {
        assertFalse(WindowsPreloads.adoptable(entry("ep", PROFILE, NOW), PROFILE, 28.4, NOW));
    }

    @Test
    public void anotherProfileIsNotAdoptable() {
        assertFalse(WindowsPreloads.adoptable(entry("ep", "anime4k-lite", NOW), PROFILE, 0, NOW));
    }

    @Test
    public void stalePreloadIsNotAdoptable() {
        long old = NOW - WindowsPreloads.MAX_AGE_MS - 1;
        assertFalse(WindowsPreloads.adoptable(entry("ep", PROFILE, old), PROFILE, 0, NOW));
        assertTrue(WindowsPreloads.adoptable(entry("ep", PROFILE, NOW - WindowsPreloads.MAX_AGE_MS), PROFILE, 0, NOW));
    }

    @Test
    public void nullIsNotAdoptable() {
        assertFalse(WindowsPreloads.adoptable(null, PROFILE, 0, NOW));
    }

    @Test
    public void removeOnlyMatchesTheSameEpisode() {
        WindowsPreloads preloads = new WindowsPreloads();
        WindowsPreloads.Entry waiting = entry("ep-b", PROFILE, NOW);
        preloads.put(waiting);

        assertNull(preloads.remove("ep-a"));
        assertSame(waiting, preloads.current());
        assertSame(waiting, preloads.remove("ep-b"));
        assertNull(preloads.current());
    }

    @Test
    public void removeWithoutAKeyClearsWhateverIsWaiting() {
        WindowsPreloads preloads = new WindowsPreloads();
        WindowsPreloads.Entry waiting = entry("ep-b", PROFILE, NOW);
        preloads.put(waiting);

        assertSame(waiting, preloads.remove());
        assertNull(preloads.current());
    }
}
