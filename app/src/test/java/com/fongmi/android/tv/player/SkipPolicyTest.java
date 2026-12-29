package com.fongmi.android.tv.player;

import static org.junit.Assert.assertEquals;

import com.fongmi.android.tv.bean.SkipSegment;

import org.junit.Test;

import java.util.List;

/** Pure-logic coverage for source-provided intro/credits jumps. */
public class SkipPolicyTest {

    private static final long DURATION = 1_440_000;
    private static final List<SkipSegment> SEGMENTS = List.of(
            new SkipSegment("opening", 90_000, 180_000L),
            new SkipSegment("middle", 600_000, 640_000L),
            new SkipSegment("ending", 1_300_000, null)
    );

    @Test
    public void jumpsWhenEnteringTheIntro() {
        SkipPolicy policy = new SkipPolicy();
        assertEquals(180_000, policy.target(SEGMENTS, 90_000, DURATION));
    }

    @Test
    public void triggersAnywhereInsideTheEntryWindow() {
        SkipPolicy policy = new SkipPolicy();
        assertEquals(180_000, policy.target(SEGMENTS, 90_000 + SkipPolicy.TRIGGER_WINDOW_MS - 1, DURATION));
    }

    @Test
    public void doesNotDragOutAUserWhoSeekedIntoTheMiddleOfASegment() {
        SkipPolicy policy = new SkipPolicy();
        assertEquals(-1, policy.target(SEGMENTS, 120_000, DURATION));
    }

    @Test
    public void eachSegmentIsUsedOncePerEpisode() {
        SkipPolicy policy = new SkipPolicy();
        assertEquals(180_000, policy.target(SEGMENTS, 90_000, DURATION));
        assertEquals(-1, policy.target(SEGMENTS, 90_000, DURATION));
        policy.reset();
        assertEquals(180_000, policy.target(SEGMENTS, 90_000, DURATION));
    }

    @Test
    public void endingWithoutEndGoesToTheEndOfTheEpisode() {
        SkipPolicy policy = new SkipPolicy();
        assertEquals(DURATION, policy.target(SEGMENTS, 1_300_000, DURATION));
    }

    @Test
    public void endingWithoutEndIsIgnoredWhileDurationIsUnknown() {
        SkipPolicy policy = new SkipPolicy();
        assertEquals(-1, policy.target(SEGMENTS, 1_300_000, 0));
    }

    @Test
    public void ignoresSegmentsBeyondTheRealDuration() {
        SkipPolicy policy = new SkipPolicy();
        assertEquals(-1, policy.target(SEGMENTS, 1_300_000, 1_000_000));
    }

    @Test
    public void ignoresMissingOrEmptyInput() {
        SkipPolicy policy = new SkipPolicy();
        assertEquals(-1, policy.target(null, 90_000, DURATION));
        assertEquals(-1, policy.target(List.of(), 90_000, DURATION));
        assertEquals(-1, policy.target(SEGMENTS, -1, DURATION));
    }
}
