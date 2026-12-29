package com.fongmi.android.tv.player;

import androidx.annotation.Nullable;

import com.fongmi.android.tv.bean.SkipSegment;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Decides whether playback just reached the beginning of a source-provided skip interval.
 *
 * <p>Only the moment the playhead <em>enters</em> a segment is acted on, not the whole interval:
 * a user who deliberately seeks into the middle of the intro must not be dragged out of it. Each
 * segment is used at most once per episode, which also keeps a failed seek from looping.</p>
 *
 * <p>Pure logic on purpose: no player or Android dependency, so it is covered by JVM unit tests.</p>
 */
public final class SkipPolicy {

    /** How long after the segment start the jump is still considered "entering the segment". */
    public static final long TRIGGER_WINDOW_MS = 3000;

    private final Set<String> used = new HashSet<>();

    /** Forgets every jump already performed; call whenever a new episode starts. */
    public void reset() {
        used.clear();
    }

    /**
     * @param segments  source-provided intervals, may be null
     * @param position  current playback position in milliseconds
     * @param duration  episode duration in milliseconds, may be unknown ({@code <= 0})
     * @return the position to jump to, or {@code -1} when playback is not entering a segment now
     */
    public long target(@Nullable List<SkipSegment> segments, long position, long duration) {
        if (segments == null || segments.isEmpty() || position < 0) return -1;
        for (SkipSegment segment : segments) {
            if (!segment.isValid() || !isEntering(segment, position)) continue;
            long target = segment.isToEnd() ? duration : segment.getEnd();
            if (target <= 0 || target <= position) continue;
            // A stale "ending" mark beyond the real duration would jump past the end of the file.
            if (duration > 0 && segment.getStart() >= duration) continue;
            if (used.add(key(segment))) return target;
        }
        return -1;
    }

    private boolean isEntering(SkipSegment segment, long position) {
        long start = segment.getStart();
        if (position < start || position >= start + TRIGGER_WINDOW_MS) return false;
        // Without an end the segment runs to the end of the episode, so only its start matters.
        return segment.isToEnd() || position < segment.getEnd();
    }

    private String key(SkipSegment segment) {
        return segment.getType() + ":" + segment.getStart();
    }
}
