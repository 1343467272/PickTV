package com.fongmi.android.tv.watchparty;

public final class DriftCorrector {

    /** Start correcting once drift reaches this. Below it the local position is left alone. */
    public static final long ENTER_THRESHOLD_MS = 200;
    /**
     * Once a catch-up is running, keep correcting until drift falls below this.
     * The gap between the two thresholds is deliberate hysteresis: using one
     * threshold for both start and stop makes every correction settle at the
     * threshold instead of closing, and lets each buffer hiccup ratchet the
     * residual offset up.
     */
    public static final long EXIT_THRESHOLD_MS = 80;
    /** Beyond this a temporary speed nudge cannot catch up in reasonable time, so seek. */
    public static final long HARD_SEEK_THRESHOLD_MS = 1500;
    /** Paused playback cannot be caught up by changing speed, so seek past this instead. */
    public static final long PAUSED_SEEK_THRESHOLD_MS = 300;
    /** Gentlest temporary speed correction (+/-3%). */
    public static final float MIN_SPEED_STEP = 0.03f;
    /** Strongest temporary speed correction (+/-8%). */
    public static final float MAX_SPEED_STEP = 0.08f;

    public enum Type { NONE, SPEED, SEEK }

    public record Correction(Type type, long targetPositionMs, float speed) {
    }

    public Correction calculate(long localPosition, WatchPartyModels.PlaybackState remote, long serverNow) {
        return calculate(localPosition, remote, serverNow, false);
    }

    /**
     * @param correcting whether a catch-up is already running for this player. When
     *                   true the smaller {@link #EXIT_THRESHOLD_MS} is used so the
     *                   correction closes instead of stopping at the start threshold.
     */
    public Correction calculate(long localPosition, WatchPartyModels.PlaybackState remote, long serverNow, boolean correcting) {
        long target = remote.positionMs;
        if (remote.playing) target += Math.max(0, serverNow - remote.updatedAt) * remote.speed;
        long drift = target - localPosition;
        long absolute = Math.abs(drift);
        long threshold = remote.playing
                ? (correcting ? EXIT_THRESHOLD_MS : ENTER_THRESHOLD_MS)
                : PAUSED_SEEK_THRESHOLD_MS;
        if (absolute < threshold) return new Correction(Type.NONE, target, (float) remote.speed);
        // A paused player, or a gap too large for a speed nudge, needs a seek.
        if (!remote.playing || absolute > HARD_SEEK_THRESHOLD_MS) return new Correction(Type.SEEK, target, (float) remote.speed);
        float step = speedStep(absolute);
        float correction = drift > 0 ? 1f + step : 1f - step;
        return new Correction(Type.SPEED, target, (float) (remote.speed * correction));
    }

    /** Scale the correction from {@link #MIN_SPEED_STEP} at the enter threshold to {@link #MAX_SPEED_STEP} at the seek threshold. */
    private static float speedStep(long absoluteDrift) {
        if (absoluteDrift <= ENTER_THRESHOLD_MS) return MIN_SPEED_STEP;
        float ratio = (float) (absoluteDrift - ENTER_THRESHOLD_MS) / (HARD_SEEK_THRESHOLD_MS - ENTER_THRESHOLD_MS);
        return MIN_SPEED_STEP + (MAX_SPEED_STEP - MIN_SPEED_STEP) * Math.min(1f, ratio);
    }
}
