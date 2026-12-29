package com.fongmi.android.tv.player;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Which seeks the current stream can serve and which need a new one. Getting this wrong is not
 * cosmetic: judging a fresh stream's own start as "outside" restarted the transcode in a loop, and
 * judging a far target as "inside" left the player waiting for a segment that did not exist (which
 * the app reports as a playback timeout).
 */
public class WindowsStreamOverlayTest {

    @Test
    public void seekOntoAFreshStreamStaysInside() {
        // The seek that lands exactly on the position a stream was just started at.
        assertTrue(WindowsStreamOverlay.insideStream(28_400, 0, 28_400));
    }

    @Test
    public void aFreshStreamStillRejectsAFarTarget() {
        assertFalse(WindowsStreamOverlay.insideStream(300_000, 0, 900_000));
    }

    @Test
    public void targetInsideTheProducedHeadStaysInside() {
        assertTrue(WindowsStreamOverlay.insideStream(0, 600_000, 300_000));
    }

    @Test
    public void theVeryEndOfTheProducedHeadIsLeftAlone() {
        assertFalse(WindowsStreamOverlay.insideStream(0, 600_000, 599_500));
    }

    @Test
    public void beforeThePositionTheStreamStartedAtNeedsANewOne() {
        assertFalse(WindowsStreamOverlay.insideStream(300_000, 600_000, 100_000));
    }

    @Test
    public void farBeyondTheHeadNeedsANewOne() {
        // The field case: resuming an episode at 28s while the host had produced minutes only.
        assertFalse(WindowsStreamOverlay.insideStream(0, 108_000, 2_055_000));
    }
}
