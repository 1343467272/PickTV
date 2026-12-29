package com.fongmi.android.tv.watchparty;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class DriftCorrectorTest {

    private final DriftCorrector corrector = new DriftCorrector();

    @Test
    public void ignoresSmallDrift() {
        WatchPartyModels.PlaybackState state = state(1000, false, 10000);
        assertEquals(DriftCorrector.Type.NONE, corrector.calculate(1200, state, 10000).type());
    }

    @Test
    public void adjustsMediumDrift() {
        WatchPartyModels.PlaybackState state = state(1000, true, 10000);
        assertEquals(DriftCorrector.Type.SPEED, corrector.calculate(1500, state, 11000).type());
    }

    @Test
    public void seeksLargeDrift() {
        WatchPartyModels.PlaybackState state = state(5000, false, 10000);
        assertEquals(DriftCorrector.Type.SEEK, corrector.calculate(1000, state, 10000).type());
    }

    @Test
    public void usesSpeedAtHardSeekBoundary() {
        WatchPartyModels.PlaybackState state = state(2500, true, 10000);
        assertEquals(DriftCorrector.Type.SPEED, corrector.calculate(1000, state, 10000).type());
    }

    @Test
    public void seeksMediumDriftWhilePaused() {
        WatchPartyModels.PlaybackState state = state(2000, false, 10000);
        assertEquals(DriftCorrector.Type.SEEK, corrector.calculate(1000, state, 10000).type());
    }

    @Test
    public void startsCorrectingAtEnterThreshold() {
        WatchPartyModels.PlaybackState state = state(1000, true, 10000);
        assertEquals(DriftCorrector.Type.NONE, corrector.calculate(801, state, 10000).type());
        assertEquals(DriftCorrector.Type.SPEED, corrector.calculate(800, state, 10000).type());
    }

    @Test
    public void keepsCorrectingBetweenExitAndEnterWhenAlreadyCatchingUp() {
        WatchPartyModels.PlaybackState state = state(1000, true, 10000);
        assertEquals(DriftCorrector.Type.NONE, corrector.calculate(900, state, 10000, false).type());
        assertEquals(DriftCorrector.Type.SPEED, corrector.calculate(900, state, 10000, true).type());
    }

    @Test
    public void stopsWhenCorrectionHasClosed() {
        WatchPartyModels.PlaybackState state = state(1000, true, 10000);
        assertEquals(DriftCorrector.Type.NONE, corrector.calculate(950, state, 10000, true).type());
    }

    @Test
    public void pausedPlaybackIgnoresCatchUpHysteresis() {
        WatchPartyModels.PlaybackState state = state(1000, false, 10000);
        assertEquals(DriftCorrector.Type.NONE, corrector.calculate(900, state, 10000, true).type());
    }

    @Test
    public void slowsDownWhenAheadOfTheRoom() {
        WatchPartyModels.PlaybackState state = state(1000, true, 10000);
        DriftCorrector.Correction correction = corrector.calculate(1800, state, 10000);
        assertEquals(DriftCorrector.Type.SPEED, correction.type());
        assertTrue(correction.speed() < 1f);
    }

    @Test
    public void scalesSpeedFromMinToMaxWithDrift() {
        WatchPartyModels.PlaybackState entering = state(1000, true, 10000);
        assertEquals(1.03f, corrector.calculate(800, entering, 10000).speed(), 0.0005f);

        WatchPartyModels.PlaybackState large = state(2500, true, 10000);
        assertEquals(1.08f, corrector.calculate(1000, large, 10000).speed(), 0.0005f);
    }

    private WatchPartyModels.PlaybackState state(long position, boolean playing, long updatedAt) {
        WatchPartyModels.PlaybackState state = new WatchPartyModels.PlaybackState();
        state.positionMs = position;
        state.playing = playing;
        state.speed = 1;
        state.updatedAt = updatedAt;
        return state;
    }
}
