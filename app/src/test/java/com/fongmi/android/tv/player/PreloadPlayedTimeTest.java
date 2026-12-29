package com.fongmi.android.tv.player;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class PreloadPlayedTimeTest {

    private static final long TICK = 1_000;

    @Test
    public void countsOnlyPlayingTicks() {
        PreloadPlayedTime time = new PreloadPlayedTime();
        time.tick(0, true);
        time.tick(TICK, true);
        time.tick(TICK * 2, false);
        // Two seconds of playing out of three seconds of wall time; the paused tick does not count.
        assertEquals(2 * TICK, time.tick(TICK * 3, true));
    }

    @Test
    public void ignoresSuspendedGap() {
        PreloadPlayedTime time = new PreloadPlayedTime();
        time.tick(0, true);
        // The app was in the background for a minute; that is not watched time.
        assertEquals(0, time.tick(60_000, true));
        assertEquals(TICK, time.tick(61_000, true));
    }

    @Test
    public void resetForgetsPreviousEpisode() {
        PreloadPlayedTime time = new PreloadPlayedTime();
        time.tick(0, true);
        time.tick(TICK, true);
        assertEquals(2 * TICK, time.tick(TICK * 2, true));
        time.reset();
        time.tick(10_000, true);
        assertEquals(TICK, time.tick(11_000, true));
    }

    @Test
    public void firstTickNeverCounts() {
        PreloadPlayedTime time = new PreloadPlayedTime();
        assertEquals(0, time.tick(123_456, true));
    }
}
