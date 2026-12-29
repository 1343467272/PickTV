package com.fongmi.android.tv.watchparty;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class WatchPartyPlaybackCoordinatorTest {

    private final WatchPartyPlaybackCoordinator coordinator = new WatchPartyPlaybackCoordinator();

    @Test
    public void appliesRemotePlayAndCatchesUpAfterBuffering() {
        FakePlayer player = new FakePlayer();
        WatchPartyModels.PlaybackState state = state(5000, true, 10000);

        coordinator.apply(player, state, 12000, 20000);

        assertEquals(7000, player.position);
        assertTrue(player.playing);
    }

    @Test
    public void appliesRemotePauseAtAuthoritativePosition() {
        FakePlayer player = new FakePlayer();
        player.position = 1000;
        player.playing = true;

        coordinator.apply(player, state(2000, false, 10000), 10000, 20000);

        assertEquals(2000, player.position);
        assertFalse(player.playing);
    }

    @Test
    public void mediumDriftUsesTemporarySpeedAndSuppressesLoopback() {
        FakePlayer player = new FakePlayer();
        player.position = 1000;

        WatchPartyPlaybackCoordinator.Result result = coordinator.apply(player, state(2000, true, 10000), 10000, 20000);

        assertTrue(result.temporarySpeed());
        assertEquals(1.0608f, player.speed, 0.001f);
        assertFalse(coordinator.shouldPublishLocalEvent(20499));
        assertTrue(coordinator.shouldPublishLocalEvent(20500));
    }

    @Test
    public void keepsCorrectingBelowEnterThresholdOnceStarted() {
        FakePlayer player = new FakePlayer();
        player.position = 1000;
        // drift 1000 ms starts a catch-up
        coordinator.apply(player, state(2000, true, 10000), 10000, 20000);

        // drift 150 ms is under the 200 ms enter threshold but above the 80 ms exit threshold
        player.position = 1850;
        WatchPartyPlaybackCoordinator.Result result = coordinator.apply(player, state(2000, true, 10000), 10000, 22000);

        assertEquals(DriftCorrector.Type.SPEED, result.correction());
        assertTrue(result.temporarySpeed());
    }

    @Test
    public void stopsCorrectingOnceDriftCloses() {
        FakePlayer player = new FakePlayer();
        player.position = 1000;
        coordinator.apply(player, state(2000, true, 10000), 10000, 20000);

        // drift 40 ms is below the 80 ms exit threshold
        player.position = 1960;
        WatchPartyPlaybackCoordinator.Result result = coordinator.apply(player, state(2000, true, 10000), 10000, 22000);

        assertEquals(DriftCorrector.Type.NONE, result.correction());
        assertFalse(result.temporarySpeed());
        assertEquals(1f, player.speed, 0.001f);
    }

    private WatchPartyModels.PlaybackState state(long position, boolean playing, long updatedAt) {
        WatchPartyModels.PlaybackState state = new WatchPartyModels.PlaybackState();
        state.positionMs = position;
        state.playing = playing;
        state.speed = 1;
        state.updatedAt = updatedAt;
        return state;
    }

    private static final class FakePlayer implements WatchPartyPlaybackCoordinator.Player {
        long position;
        boolean playing;
        float speed = 1;

        @Override public long position() { return position; }
        @Override public boolean isPlaying() { return playing; }
        @Override public float speed() { return speed; }
        @Override public void seekTo(long positionMs) { position = positionMs; }
        @Override public void setSpeed(float speed) { this.speed = speed; }
        @Override public void play() { playing = true; }
        @Override public void pause() { playing = false; }
    }
}
