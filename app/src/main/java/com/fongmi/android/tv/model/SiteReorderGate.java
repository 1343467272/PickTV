package com.fongmi.android.tv.model;

/**
 * Keeps a site list from being re-sorted out from under the user's finger.
 *
 * <p>Search results stream in one site at a time. Sorting on every arrival makes the list jump
 * constantly and turns taps into mis-taps — the item under the finger changes before the touch
 * lands. The gate therefore allows a reorder only when the list has been quiet for
 * {@code quietMs}, at most {@code maxReorders} times, and never once the user has touched the
 * list ({@link #freeze()} wins for good). Timing comes from an injected {@link Clock} so the
 * policy is pure logic and unit-testable.</p>
 */
public final class SiteReorderGate {

    /** Defaults for a list that streams in search results: brief quiet, bounded, spaced reorders. */
    public static final long DEFAULT_QUIET_MS = 700;
    public static final long DEFAULT_INTERVAL_MS = 2500;
    public static final int DEFAULT_MAX_REORDERS = 2;

    public interface Clock {
        long now();
    }

    private final Clock clock;
    private final long quietMs;
    private final long intervalMs;
    private final int maxReorders;

    private long lastChangeAt = -1;
    private long lastReorderAt = Long.MIN_VALUE;
    private int reorders;
    private boolean frozen;

    public SiteReorderGate(Clock clock, long quietMs, long intervalMs, int maxReorders) {
        this.clock = clock;
        this.quietMs = Math.max(0, quietMs);
        this.intervalMs = Math.max(0, intervalMs);
        this.maxReorders = Math.max(1, maxReorders);
    }

    /** A site entered (or left) the list: restart the quiet timer. */
    public synchronized void onListChanged() {
        lastChangeAt = clock.now();
    }

    /** The user touched the list: the current order is final. */
    public synchronized void freeze() {
        frozen = true;
    }

    public synchronized boolean isFrozen() {
        return frozen;
    }

    public synchronized boolean canReorder() {
        if (frozen || reorders >= maxReorders) return false;
        long now = clock.now();
        if (lastChangeAt < 0 || now - lastChangeAt < quietMs) return false;
        return reorders == 0 || now - lastReorderAt >= intervalMs;
    }

    public synchronized void onReordered() {
        lastReorderAt = clock.now();
        reorders++;
    }

    public synchronized int reorders() {
        return reorders;
    }

    /** Starts a new search / screen: forgets freeze, timings and the reorder budget. */
    public synchronized void reset() {
        lastChangeAt = -1;
        lastReorderAt = Long.MIN_VALUE;
        reorders = 0;
        frozen = false;
    }
}
