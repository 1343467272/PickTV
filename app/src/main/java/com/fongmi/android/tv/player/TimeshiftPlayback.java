package com.fongmi.android.tv.player;

import androidx.annotation.Nullable;

import com.fongmi.android.tv.bean.Timeshift;
import com.fongmi.android.tv.player.engine.PlaySpec;

/**
 * Re-opens a live stream at an earlier wall-clock instant using the source's time-shift template.
 *
 * <p>Live playback has no timeline of its own, so "rewind" cannot be a seek. Instead the stream is
 * re-requested at the target instant (the source serves the rest of the window from there) and
 * position 0 of that request maps to {@link #getSegmentStart()}. Everything here is wall-clock
 * arithmetic; the caller owns the player.</p>
 */
public final class TimeshiftPlayback {

    /** Guard against sources promising an absurd window (weeks of media). */
    private static final long MAX_WINDOW_MS = 24L * 60 * 60 * 1000;

    private final Timeshift config;
    private final PlaySpec template;
    private long segmentStart;

    public TimeshiftPlayback(Timeshift config, PlaySpec template) {
        this.config = config;
        this.template = template == null ? null : template.snapshot();
    }

    @Nullable
    public static TimeshiftPlayback of(@Nullable PlaySpec spec, long now) {
        if (spec == null || spec.getTimeshift() == null) return null;
        Timeshift config = spec.getTimeshift();
        if (!config.isAvailable(now) || config.getWindow() > MAX_WINDOW_MS) return null;
        return new TimeshiftPlayback(config, spec);
    }

    public Timeshift getConfig() {
        return config;
    }

    /** Wall-clock instant the current request starts at; 0 until the first {@link #replay}. */
    public long getSegmentStart() {
        return segmentStart;
    }

    /**
     * Builds the request that starts {@code backMs} before now, clamped into the window.
     *
     * @return the spec to play, or null when the source cannot serve that instant
     */
    @Nullable
    public PlaySpec back(long backMs, long now) {
        return replay(now - Math.max(0, backMs), now);
    }

    /** Builds the request for an explicit wall-clock instant, clamped into the window. */
    @Nullable
    public PlaySpec replay(long wallClockMs, long now) {
        if (template == null) return null;
        long target = config.clamp(wallClockMs, now);
        String url = config.getUrl(target);
        if (url == null) return null;
        segmentStart = target;
        PlaySpec spec = template.snapshot();
        spec.setUrl(url);
        return spec;
    }

    /** Wall-clock instant currently being watched, given the position inside the current request. */
    public long wallClockAt(long positionMs) {
        return segmentStart + Math.max(0, positionMs);
    }

    /** How far behind live the stream is, in milliseconds. */
    public long delayMs(long positionMs, long now) {
        if (segmentStart <= 0) return 0;
        return Math.max(0, now - wallClockAt(positionMs));
    }
}
