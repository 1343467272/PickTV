package com.fongmi.android.tv.watchparty;

/**
 * Pure rule for the playback service's automatic next-episode advance on {@code STATE_ENDED}.
 *
 * <p>Outside a watch party the service advances only when no player activity is driving navigation
 * (none attached, or another activity owns the session). Inside a room the room owns episode
 * switching, so the service must never advance on its own: a backgrounded member would otherwise
 * move to the next episode while nobody publishes {@code CHANGE_EPISODE}, leaving it out of sync
 * with the room.</p>
 */
public final class WatchPartyNavigationPolicy {

    private WatchPartyNavigationPolicy() {
    }

    public static boolean shouldAutoAdvance(boolean joined, boolean hasNavigationCallback, boolean navigationOwner) {
        if (joined) return false;
        return !(hasNavigationCallback && navigationOwner);
    }
}
