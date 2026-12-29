package com.fongmi.android.tv.player;

/**
 * Counts how long the current episode has actually been playing.
 *
 * <p>Wall-clock time is the wrong base for "the viewer has watched enough to prepare the next
 * episode": buffering stalls, pauses and background time are not watching. Ticks therefore add the
 * time since the previous tick only while the player is playing, and ignore gaps long enough to mean
 * the app was suspended.</p>
 */
public final class PreloadPlayedTime {

    /** Ticks further apart than this are treated as a suspension, not as watched time. */
    static final long MAX_TICK_GAP_MS = 5_000;

    private long playedMs;
    private long lastTickMs = -1;

    public void reset() {
        playedMs = 0;
        lastTickMs = -1;
    }

    /**
     * Records one tick.
     *
     * @return the accumulated played time after this tick, in milliseconds
     */
    public long tick(long nowMs, boolean playing) {
        if (lastTickMs >= 0 && playing) {
            long delta = nowMs - lastTickMs;
            if (delta > 0 && delta <= MAX_TICK_GAP_MS) playedMs += delta;
        }
        lastTickMs = nowMs;
        return playedMs;
    }

    public long getPlayedMs() {
        return playedMs;
    }
}
