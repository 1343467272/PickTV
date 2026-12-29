package com.fongmi.android.tv.model;

import androidx.annotation.Nullable;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-site playback stream speed, measured by actively probing a real play URL.
 *
 * <p>Where {@link SiteSpeed} ranks sites by how fast their <em>search</em> answers, this ranks them
 * by how fast their <em>playback CDN</em> delivers bytes. A probe downloads a bounded prefix of the
 * site's resolved stream and records the observed throughput; the value kept per site is an
 * exponentially weighted moving average, so one unusually fast or slow probe cannot flip the whole
 * ordering.</p>
 *
 * <p>{@link #compare} prefers a site that has a playback measurement over one that does not, and
 * falls back to {@link SiteSpeed#compare} (search speed) whenever playback speed cannot decide, so
 * a list is never left in an arbitrary order merely because nothing was probed yet.</p>
 *
 * <p>Pure logic with no Android surface, so the ordering policy can be unit-tested.</p>
 */
public final class StreamSpeed {

    /** Weight of the newest sample; the previous average keeps the remaining {@code 1 - ALPHA}. */
    private static final double ALPHA = 0.4;

    /** Returned for sites that have never been probed. */
    public static final long UNKNOWN = -1L;

    private static final Map<String, Long> SPEEDS = new ConcurrentHashMap<>();
    private static final Map<String, Long> PROBED_AT = new ConcurrentHashMap<>();

    private StreamSpeed() {
    }

    /** Records one successful probe's throughput for {@code siteKey}, in bytes per second. */
    public static void record(@Nullable String siteKey, long bytesPerSecond) {
        if (siteKey == null || siteKey.isEmpty() || bytesPerSecond <= 0) return;
        SPEEDS.merge(siteKey, bytesPerSecond, (old, sample) -> Math.round(ALPHA * sample + (1 - ALPHA) * old));
    }

    /** The measured throughput in bytes per second, or {@link #UNKNOWN} when never probed. */
    public static long get(@Nullable String siteKey) {
        if (siteKey == null || siteKey.isEmpty()) return UNKNOWN;
        Long value = SPEEDS.get(siteKey);
        return value == null ? UNKNOWN : value;
    }

    public static boolean isKnown(@Nullable String siteKey) {
        return get(siteKey) != UNKNOWN;
    }

    /** Remembers that a probe finished (successfully or not), so it is not retried immediately. */
    public static void markProbed(@Nullable String siteKey, long now) {
        if (siteKey == null || siteKey.isEmpty()) return;
        PROBED_AT.put(siteKey, now);
    }

    /** Whether {@code siteKey} was probed less than {@code cooldownMs} ago. */
    public static boolean isFresh(@Nullable String siteKey, long now, long cooldownMs) {
        if (siteKey == null || siteKey.isEmpty()) return false;
        Long at = PROBED_AT.get(siteKey);
        return at != null && now - at < cooldownMs;
    }

    /**
     * Playback speed first (higher throughput wins), then search speed. A site with a playback
     * measurement ranks before one without, and two unmeasured sites keep the search-speed order.
     */
    public static int compare(@Nullable String left, @Nullable String right) {
        long l = get(left);
        long r = get(right);
        boolean leftKnown = l != UNKNOWN;
        boolean rightKnown = r != UNKNOWN;
        if (leftKnown && rightKnown && l != r) return Long.compare(r, l);
        if (leftKnown != rightKnown) return leftKnown ? -1 : 1;
        return SiteSpeed.compare(left, right);
    }

    /** Forgets every measurement (used when the source configuration changes and by tests). */
    public static void clear() {
        SPEEDS.clear();
        PROBED_AT.clear();
    }

    /** How many sites have a measurement; exposed for diagnostics. */
    public static int size() {
        return SPEEDS.size();
    }
}
