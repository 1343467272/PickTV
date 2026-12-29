package com.fongmi.android.tv.ui.custom;

final class RichDanmakuPlaybackState {
    private long anchorPositionMs;
    private long anchorRealtimeMs;
    private float rate = 1f;
    private boolean playing;
    private boolean framePending;

    void update(long positionMs, boolean playing, float rate, long realtimeMs) {
        update(positionMs, playing, rate, realtimeMs, false);
    }

    void update(long positionMs, boolean playing, float rate, long realtimeMs, boolean allowRewind) {
        long requested = Math.max(0, positionMs);
        if (!allowRewind && requested < positionAt(realtimeMs)) {
            requested = positionAt(realtimeMs);
        }
        anchorPositionMs = requested;
        anchorRealtimeMs = realtimeMs;
        this.rate = Float.isFinite(rate) && rate > 0 ? rate : 1f;
        this.playing = playing;
    }

    long positionAt(long realtimeMs) {
        if (!playing) return anchorPositionMs;
        long elapsedMs = Math.max(0, realtimeMs - anchorRealtimeMs);
        double positionMs = anchorPositionMs + elapsedMs * (double) rate;
        return positionMs >= Long.MAX_VALUE ? Long.MAX_VALUE : (long) positionMs;
    }

    boolean isPlaying() {
        return playing;
    }

    boolean requestFrame() {
        if (framePending) return false;
        framePending = true;
        return true;
    }

    void consumeFrame() {
        framePending = false;
    }

    boolean cancelFrame() {
        boolean pending = framePending;
        framePending = false;
        return pending;
    }

    static boolean isActive(long positionMs, long timeMs, long durationMs) {
        long elapsedMs = positionMs - timeMs;
        return elapsedMs >= 0 && elapsedMs < durationMs;
    }
}
