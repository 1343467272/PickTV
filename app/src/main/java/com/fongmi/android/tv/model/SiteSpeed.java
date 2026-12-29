package com.fongmi.android.tv.model;

import androidx.annotation.Nullable;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-site response time measured from real searches, used to rank sites fastest-first.
 *
 * <p>Every completed site search records its wall-clock cost. The value kept per site is an
 * exponentially weighted moving average, so a single unusually slow (or unusually fast)
 * request cannot flip the whole ordering, and the ranking stays stable from one search to
 * the next. This is deliberately pure logic with no Android surface, so the ordering policy
 * can be unit-tested.</p>
 */
public final class SiteSpeed {

    /** Weight of the newest sample; the previous average keeps the remaining {@code 1 - ALPHA}. */
    private static final double ALPHA = 0.4;

    /** Returned for sites that have never been measured. {@link Long#MAX_VALUE} sorts them last. */
    public static final long UNKNOWN = Long.MAX_VALUE;

    private static final Map<String, Long> SPEEDS = new ConcurrentHashMap<>();

    private SiteSpeed() {
    }

    /** Records one search round trip for {@code siteKey}. */
    public static void record(@Nullable String siteKey, long elapsedMs) {
        if (siteKey == null || siteKey.isEmpty() || elapsedMs < 0) return;
        SPEEDS.merge(siteKey, elapsedMs, (old, sample) -> Math.round(ALPHA * sample + (1 - ALPHA) * old));
    }

    /** The measured cost in milliseconds, or {@link #UNKNOWN} when the site was never measured. */
    public static long get(@Nullable String siteKey) {
        if (siteKey == null || siteKey.isEmpty()) return UNKNOWN;
        Long value = SPEEDS.get(siteKey);
        return value == null ? UNKNOWN : value;
    }

    public static boolean isKnown(@Nullable String siteKey) {
        return get(siteKey) != UNKNOWN;
    }

    /** Fastest first; unmeasured sites sort last. Equal speeds keep their current order. */
    public static int compare(@Nullable String left, @Nullable String right) {
        return Long.compare(get(left), get(right));
    }

    /** Forgets every measurement (used when the source configuration changes and by tests). */
    public static void clear() {
        SPEEDS.clear();
    }

    /** How many sites have a measurement; exposed for diagnostics. */
    public static int size() {
        return SPEEDS.size();
    }
}
