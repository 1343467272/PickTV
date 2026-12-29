package com.fongmi.android.tv.watchparty;

public final class WatchPartyPlaybackCoordinator {

    public interface Player {
        long position();
        boolean isPlaying();
        float speed();
        void seekTo(long positionMs);
        void setSpeed(float speed);
        void play();
        void pause();
    }

    public record Result(DriftCorrector.Type correction, boolean temporarySpeed) {
    }

    private final DriftCorrector driftCorrector = new DriftCorrector();
    private long suppressLocalEventsUntil;
    /** Whether a catch-up is running, so the corrector can use its smaller exit threshold. */
    private boolean correcting;

    public Result apply(Player player, WatchPartyModels.PlaybackState state, long serverNow, long localNow) {
        suppressLocalEventsUntil = Math.max(suppressLocalEventsUntil, localNow + 500);
        DriftCorrector.Correction correction = driftCorrector.calculate(player.position(), state, serverNow, correcting);
        correcting = correction.type() != DriftCorrector.Type.NONE;
        if (correction.type() == DriftCorrector.Type.SEEK) player.seekTo(Math.max(0, correction.targetPositionMs()));
        if (correction.type() == DriftCorrector.Type.SPEED) player.setSpeed(correction.speed());
        else if (Math.abs(player.speed() - state.speed) > 0.001f) player.setSpeed((float) state.speed);
        if (state.playing && !player.isPlaying()) player.play();
        else if (!state.playing && player.isPlaying()) player.pause();
        return new Result(correction.type(), correction.type() == DriftCorrector.Type.SPEED);
    }

    public void suppressLocalEvents(long localNow, long durationMs) {
        suppressLocalEventsUntil = Math.max(suppressLocalEventsUntil, localNow + durationMs);
    }

    public boolean shouldPublishLocalEvent(long localNow) {
        return localNow >= suppressLocalEventsUntil;
    }
}
