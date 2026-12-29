package com.fongmi.android.tv.ui.custom;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class RichDanmakuPlaybackStateTest {
    @Test
    public void advancesFromMonotonicAnchorAtPlaybackRate() {
        RichDanmakuPlaybackState state = new RichDanmakuPlaybackState();
        state.update(2_000, true, 1.5f, 10_000);

        assertEquals(3_500, state.positionAt(11_000));
    }

    @Test
    public void pauseFreezesAndResumeReanchorsPosition() {
        RichDanmakuPlaybackState state = new RichDanmakuPlaybackState();
        state.update(2_000, false, 1f, 10_000);
        assertEquals(2_000, state.positionAt(50_000));

        state.update(2_000, true, 1f, 50_000);
        assertEquals(2_750, state.positionAt(50_750));
    }

    @Test
    public void seekReplacesPreviousAnchor() {
        RichDanmakuPlaybackState state = new RichDanmakuPlaybackState();
        state.update(2_000, true, 1f, 10_000);
        state.update(40_000, true, 1f, 10_500);

        assertEquals(40_250, state.positionAt(10_750));
    }

    @Test
    public void normalPlaybackSyncDoesNotMoveAnchorBackwards() {
        RichDanmakuPlaybackState state = new RichDanmakuPlaybackState();
        state.update(2_000, true, 1f, 10_000);
        state.update(2_100, true, 1f, 11_000);

        assertEquals(3_000, state.positionAt(11_000));
    }

    @Test
    public void pauseSyncDoesNotMoveAnchorBackwards() {
        RichDanmakuPlaybackState state = new RichDanmakuPlaybackState();
        state.update(2_000, true, 1f, 10_000);
        state.update(2_800, false, 1f, 11_000);

        assertEquals(3_000, state.positionAt(20_000));
    }

    @Test
    public void itemExpiresAtDurationBoundary() {
        assertTrue(RichDanmakuPlaybackState.isActive(5_999, 1_000, 5_000));
        assertFalse(RichDanmakuPlaybackState.isActive(6_000, 1_000, 5_000));
        assertFalse(RichDanmakuPlaybackState.isActive(999, 1_000, 5_000));
    }

    @Test
    public void onlyOneFrameCanBePending() {
        RichDanmakuPlaybackState state = new RichDanmakuPlaybackState();
        assertTrue(state.requestFrame());
        assertFalse(state.requestFrame());

        state.consumeFrame();
        assertTrue(state.requestFrame());
        assertTrue(state.cancelFrame());
        assertFalse(state.cancelFrame());
    }
}
