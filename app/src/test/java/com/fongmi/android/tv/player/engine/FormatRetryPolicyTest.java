package com.fongmi.android.tv.player.engine;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

/** Pure-logic coverage for the bounded container retry used on disguised streams. */
public class FormatRetryPolicyTest {

    private static final String M3U8 = "application/x-mpegURL";
    private static final String OCTET = "application/octet-stream";

    @Test
    public void ignoresSuggestionThatChangesNothing() {
        FormatRetryPolicy policy = new FormatRetryPolicy();
        assertNull(policy.next(M3U8, M3U8));
        assertNull(policy.next(null, null));
        assertNull(policy.next(null, ""));
        assertEquals(0, policy.attempts());
    }

    @Test
    public void retriesWhenContainerChanges() {
        FormatRetryPolicy policy = new FormatRetryPolicy();
        assertEquals(M3U8, policy.next(null, M3U8));
        assertEquals(1, policy.attempts());
        assertEquals(OCTET, policy.next(M3U8, OCTET));
        assertEquals(2, policy.attempts());
    }

    @Test
    public void stopsAfterMaxAttempts() {
        FormatRetryPolicy policy = new FormatRetryPolicy();
        assertEquals(M3U8, policy.next(null, M3U8));
        assertEquals(OCTET, policy.next(M3U8, OCTET));
        assertNull(policy.next(OCTET, M3U8));
        assertEquals(FormatRetryPolicy.MAX_ATTEMPTS, policy.attempts());
    }

    @Test
    public void stopsOnRepeatedFailureWithSameContainer() {
        FormatRetryPolicy policy = new FormatRetryPolicy();
        assertEquals(M3U8, policy.next(null, M3U8));
        // the retried attempt failed again with the container already in use
        assertNull(policy.next(M3U8, M3U8));
        assertEquals(1, policy.attempts());
    }

    @Test
    public void resetAllowsRetryingAgainForTheNextMedia() {
        FormatRetryPolicy policy = new FormatRetryPolicy();
        policy.next(null, M3U8);
        policy.next(M3U8, OCTET);
        assertNull(policy.next(OCTET, M3U8));
        policy.reset();
        assertEquals(0, policy.attempts());
        assertEquals(M3U8, policy.next(null, M3U8));
    }
}
