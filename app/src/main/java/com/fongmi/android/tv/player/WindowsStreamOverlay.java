package com.fongmi.android.tv.player;

import androidx.annotation.NonNull;
import androidx.media3.common.ForwardingPlayer;
import androidx.media3.common.Player;

/**
 * Presents the real timeline of a stream the LAN host is still transcoding.
 *
 * <p>While the host transcodes, its HLS playlist is an EVENT playlist that only holds what has been
 * produced so far, so the player's own duration is the length of that head rather than the episode's,
 * and positions are relative to the point the stream started at. This wrapper hides that: the
 * duration is the length the host reported, positions are absolute within the episode, and a seek
 * outside the part the host has already produced is handed to {@link SeekOutside} so a new stream can
 * be started at that position.</p>
 *
 * <p>Everything delegates straight through while inactive, which is the case for ordinary playback —
 * the wrapper is installed once and stays a pure pass-through there.</p>
 */
public final class WindowsStreamOverlay extends ForwardingPlayer {

    /** Asked to start a new stream at an absolute position, because this one does not reach it. */
    public interface SeekOutside {
        void onSeekOutside(long positionMs);
    }

    /**
     * Leave the last sliver of the produced head alone: seeking right at the edge would sit on a
     * segment the host is still writing, and the player would show a spinner until it lands.
     */
    private static final long EDGE_MARGIN_MS = 2000;

    private final Player wrapped;
    private final SeekOutside outside;

    private volatile boolean active;
    private volatile long baseMs;
    private volatile long durationMs;

    public WindowsStreamOverlay(@NonNull Player player, @NonNull SeekOutside outside) {
        super(player);
        this.wrapped = player;
        this.outside = outside;
    }

    /** Presents a stream that begins at {@code baseMs} inside the episode. */
    public void start(long baseMs) {
        this.baseMs = baseMs;
        this.durationMs = 0;
        this.active = true;
    }

    /** Back to plain delegation: ordinary playback. */
    public void stop() {
        this.active = false;
        this.baseMs = 0;
        this.durationMs = 0;
    }

    /** Real length of the episode, as reported by the host; 0 while unknown. */
    public void setDurationMs(long durationMs) {
        this.durationMs = durationMs;
    }

    public boolean active() {
        return active;
    }

    public long baseMs() {
        return baseMs;
    }

    /** Absolute end of what the host has produced for the stream being played. */
    public long producedEndMs() {
        long produced = wrapped.getDuration();
        return baseMs + Math.max(0, produced);
    }

    @Override
    public long getDuration() {
        if (!active) return super.getDuration();
        if (durationMs > 0) return durationMs;
        // Without the host's number, fall back to the growing length of the produced head, which is
        // exactly what the player itself reports.
        long produced = wrapped.getDuration();
        return produced > 0 ? baseMs + produced : produced;
    }

    @Override
    public long getCurrentPosition() {
        return active ? baseMs + Math.max(0, super.getCurrentPosition()) : super.getCurrentPosition();
    }

    @Override
    public long getBufferedPosition() {
        return active ? baseMs + Math.max(0, super.getBufferedPosition()) : super.getBufferedPosition();
    }

    /**
     * Whether {@code targetMs} is inside the part of the episode the current stream can serve.
     *
     * <p>A stream that has not produced anything yet can still serve its own start: without that rule
     * the very seek onto a freshly started stream looked "outside" and started yet another stream,
     * which looped. Once there is a produced head, its last moments are left alone so a seek never
     * lands on a segment the host is still writing.</p>
     *
     * @param headMs how much of the episode the current stream holds, unknown or 0 when nothing yet
     */
    static boolean insideStream(long baseMs, long headMs, long targetMs) {
        if (targetMs < baseMs) return false;
        long produced = Math.max(0, headMs);
        if (produced <= EDGE_MARGIN_MS) return targetMs - baseMs <= produced + EDGE_MARGIN_MS;
        return targetMs <= baseMs + produced - EDGE_MARGIN_MS;
    }

    @Override
    public void seekTo(long positionMs) {
        if (!active) {
            super.seekTo(positionMs);
            return;
        }
        long target = Math.max(0, positionMs);
        if (insideStream(baseMs, wrapped.getDuration(), target)) {
            super.seekTo(target - baseMs);
        } else {
            outside.onSeekOutside(target);
        }
    }

    @Override
    public void seekTo(int mediaItemIndex, long positionMs) {
        if (!active || mediaItemIndex != getCurrentMediaItemIndex()) {
            super.seekTo(mediaItemIndex, positionMs);
            return;
        }
        seekTo(positionMs);
    }

    /** The episode is presented as an on-demand title, however live the growing playlist looks. */
    @Override
    public boolean isCurrentMediaItemLive() {
        return !active && super.isCurrentMediaItemLive();
    }
}
