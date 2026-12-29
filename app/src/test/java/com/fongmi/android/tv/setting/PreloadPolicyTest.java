package com.fongmi.android.tv.setting;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * The 片头/片尾 marks must only trim the window the preload trigger and the pre-cache budget are
 * measured against — never delay the trigger past the end or shrink the cache to nothing. These
 * cases pin the arithmetic both settings rely on.
 */
public class PreloadPolicyTest {

    private static final long DURATION = 30 * 60_000L;
    private static final long OPENING = 90_000L;
    private static final long ENDING = 60_000L;
    /** History stores an unset mark as {@code C.TIME_UNSET}. */
    private static final long UNSET = -9_223_372_036_854_775_807L;

    @Test
    public void noMarksKeepTheFullEpisode() {
        assertEquals(0, PreloadPolicy.contentStart(DURATION, 0));
        assertEquals(DURATION, PreloadPolicy.contentDuration(DURATION, 0, 0));
        assertFalse(PreloadPolicy.hasContentWindow(DURATION, 0, 0));
        assertEquals(DURATION * 80 / 100, PreloadPolicy.triggerPosition(DURATION, 0, 0, 80));
        assertTrue(PreloadPolicy.triggerReached(DURATION * 80 / 100, DURATION, 0, 0, 80));
    }

    @Test
    public void openingMovesTheContentStart() {
        assertEquals(OPENING, PreloadPolicy.contentStart(DURATION, OPENING));
        assertEquals(DURATION - OPENING, PreloadPolicy.contentDuration(DURATION, OPENING, 0));
        assertTrue(PreloadPolicy.hasContentWindow(DURATION, OPENING, 0));
    }

    @Test
    public void endingShortensTheContentFromTheEnd() {
        assertEquals(0, PreloadPolicy.contentStart(DURATION, 0));
        assertEquals(DURATION - ENDING, PreloadPolicy.contentDuration(DURATION, 0, ENDING));
        assertTrue(PreloadPolicy.hasContentWindow(DURATION, 0, ENDING));
    }

    @Test
    public void bothMarksRemoveIntroAndOutro() {
        assertEquals(OPENING, PreloadPolicy.contentStart(DURATION, OPENING));
        assertEquals(DURATION - OPENING - ENDING, PreloadPolicy.contentDuration(DURATION, OPENING, ENDING));
    }

    @Test
    public void triggerUsesTheMainContent() {
        long content = DURATION - OPENING - ENDING;
        long trigger = PreloadPolicy.triggerPosition(DURATION, OPENING, ENDING, 80);
        assertEquals(OPENING + content * 80 / 100, trigger);
        // The whole point of the change: the same 80% now lands earlier than the raw episode 80%.
        assertTrue(trigger < DURATION * 80 / 100);
    }

    @Test
    public void triggerReachedComparesAgainstTheContent() {
        long trigger = PreloadPolicy.triggerPosition(DURATION, OPENING, ENDING, 80);
        assertFalse(PreloadPolicy.triggerReached(trigger - 1, DURATION, OPENING, ENDING, 80));
        assertTrue(PreloadPolicy.triggerReached(trigger, DURATION, OPENING, ENDING, 80));
        assertTrue(PreloadPolicy.triggerReached(trigger + 1, DURATION, OPENING, ENDING, 80));
    }

    @Test
    public void precacheWindowCoversTheConfiguredContentShare() {
        long content = DURATION - OPENING - ENDING;
        assertEquals(OPENING, PreloadPolicy.precacheStart(DURATION, OPENING));
        assertEquals(content * 10 / 100, PreloadPolicy.precacheSpan(DURATION, OPENING, ENDING, 10));
    }

    @Test
    public void unsetMarksAreIgnored() {
        assertEquals(0, PreloadPolicy.contentStart(DURATION, UNSET));
        assertEquals(DURATION, PreloadPolicy.contentDuration(DURATION, UNSET, UNSET));
        assertFalse(PreloadPolicy.hasContentWindow(DURATION, UNSET, UNSET));
    }

    @Test
    public void overlappingMarksFallBackToTheFullEpisode() {
        assertEquals(DURATION, PreloadPolicy.contentDuration(DURATION, DURATION, DURATION));
        assertFalse(PreloadPolicy.hasContentWindow(DURATION, DURATION, DURATION));
        long trigger = PreloadPolicy.triggerPosition(DURATION, DURATION, DURATION, 80);
        assertEquals(DURATION * 80 / 100, trigger);
        assertTrue(trigger <= DURATION);
    }

    @Test
    public void marksPastTheEndAreIgnored() {
        assertFalse(PreloadPolicy.hasContentWindow(DURATION, DURATION + 1, 0));
        assertEquals(0, PreloadPolicy.contentStart(DURATION, DURATION + 1));
        assertEquals(DURATION * 80 / 100, PreloadPolicy.triggerPosition(DURATION, DURATION + 1, 0, 80));
    }

    @Test
    public void zeroDurationNeverTriggers() {
        assertFalse(PreloadPolicy.triggerReached(10, 0, 0, 0, 10));
        assertEquals(0, PreloadPolicy.triggerPosition(0, 0, 0, 10));
    }
}
