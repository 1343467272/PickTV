package com.fongmi.android.tv.watchparty;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Pure-logic coverage for the playback service's automatic next-episode advance rule. */
public class WatchPartyNavigationPolicyTest {

    @Test
    public void advancesWhenNobodyIsDrivingNavigation() {
        assertTrue(WatchPartyNavigationPolicy.shouldAutoAdvance(false, false, false));
        assertTrue(WatchPartyNavigationPolicy.shouldAutoAdvance(false, true, false));
    }

    @Test
    public void leavesNavigationToTheOwningActivity() {
        assertFalse(WatchPartyNavigationPolicy.shouldAutoAdvance(false, true, true));
    }

    @Test
    public void neverAdvancesInsideARoom() {
        assertFalse(WatchPartyNavigationPolicy.shouldAutoAdvance(true, false, false));
        assertFalse(WatchPartyNavigationPolicy.shouldAutoAdvance(true, true, false));
        assertFalse(WatchPartyNavigationPolicy.shouldAutoAdvance(true, true, true));
    }
}
