package com.fongmi.android.tv.player;

import java.util.concurrent.TimeUnit;

/**
 * One-slot registry of a transcode session the client created ahead of time for the next episode.
 *
 * <p>The host only allows a couple of concurrent sessions, so the client keeps at most one waiting
 * preload. When the user advances to the preloaded episode, playback adopts that session instead of
 * asking the host to start encoding from scratch — the host has already produced the episode's
 * opening segments, which is the whole point of preloading. A preload is not adopted when the player
 * starts somewhere else (a resume needs its own stream), when it was made for another profile, or
 * when it is too old; it is closed instead.</p>
 *
 * <p>Kept free of Android and network dependencies so the matching rules can be unit tested.</p>
 */
final class WindowsPreloads {

    /** A preload only serves playback that starts at the beginning; a resume needs its own stream. */
    static final double MAX_ADOPT_START_SECONDS = 1.0;

    /** Give up on a preload nobody used, so a player left paused cannot pin a host encoder forever. */
    static final long MAX_AGE_MS = TimeUnit.MINUTES.toMillis(30);

    /** One session the host created ahead of time. */
    static final class Entry {

        /** Identity of the episode it belongs to ({@code PreloadCache.key}), not the signed stream URL. */
        final String key;
        /** Profile the host was asked for; a session made for another profile cannot be reused. */
        final String profile;
        final String id;
        final String playlist;
        final long durationMs;
        final long createdAtMs;

        Entry(String key, String profile, String id, String playlist, long durationMs, long createdAtMs) {
            this.key = key;
            this.profile = profile;
            this.id = id;
            this.playlist = playlist;
            this.durationMs = durationMs;
            this.createdAtMs = createdAtMs;
        }
    }

    private Entry entry;

    /**
     * Whether {@code preload} can serve playback that starts at {@code startSeconds} with the current
     * {@code profile}. The episode identity is matched by the caller through {@link #remove(String)}.
     */
    static boolean adoptable(Entry preload, String profile, double startSeconds, long now) {
        return preload != null
                && preload.profile.equals(profile)
                && startSeconds <= MAX_ADOPT_START_SECONDS
                && now - preload.createdAtMs <= MAX_AGE_MS;
    }

    /** The waiting preload, or {@code null}. */
    synchronized Entry current() {
        return entry;
    }

    synchronized void put(Entry next) {
        entry = next;
    }

    /** Removes the waiting preload only when it belongs to {@code key}; another episode's is left alone. */
    synchronized Entry remove(String key) {
        if (entry == null || !entry.key.equals(key)) return null;
        Entry removed = entry;
        entry = null;
        return removed;
    }

    /** Removes whatever is waiting, regardless of its episode. */
    synchronized Entry remove() {
        Entry removed = entry;
        entry = null;
        return removed;
    }
}
