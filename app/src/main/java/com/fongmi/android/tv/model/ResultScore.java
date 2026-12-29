package com.fongmi.android.tv.model;

import androidx.annotation.Nullable;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-result playback measurements for the search result list: how good the picture is and how
 * fast the stream delivers.
 *
 * <p>A result is one VOD on one site, keyed by {@link #key(String, String)} (site key + vod id).
 * {@link VodStreamProbe} resolves a result's playable URL, measures a bounded prefix of it and
 * records the numbers here; the result list is then ordered by one of the three {@link Mode}s:
 * <ul>
 *   <li>{@link Mode#QUALITY} — resolution blended with bitrate density, because a 4K stream with
 *       four times fewer bits per pixel can look worse than a solid 1080P;</li>
 *   <li>{@link Mode#SPEED} — highest measured throughput first;</li>
 *   <li>{@link Mode#COMPOSITE} — a 0..100 blend, quality weighted slightly higher so a 4K stream
 *       crawling at dial-up speed does not outrank a smooth 1080p one.</li>
 * </ul>
 * A result that was probed outranks one that was not in the single-factor modes: an unmeasured
 * item is unknown, not bad, but it must not be pushed above something we know plays well.</p>
 *
 * <p>Pure logic with no Android surface (unit tested), mirroring {@link StreamSpeed}.</p>
 */
public final class ResultScore {

    /** How the result list is ordered. Ordinals are persisted, so append only. */
    public enum Mode {

        QUALITY, SPEED, COMPOSITE;

        public static Mode of(int ordinal) {
            Mode[] modes = values();
            return ordinal >= 0 && ordinal < modes.length ? modes[ordinal] : COMPOSITE;
        }
    }

    /** No resolution was observable (e.g. a plain MP4 whose bytes say nothing about size). */
    public static final int UNKNOWN_HEIGHT = 0;
    /** The stream declares no bitrate at all (progressive files, single-rendition cloud playlists). */
    public static final int UNKNOWN_BITRATE = 0;
    /** No throughput was measured. */
    public static final long UNKNOWN_BPS = -1L;

    /** Throughput that scores 0 on the speed axis; a phone plays nothing meaningfully below this. */
    private static final double SPEED_FLOOR = 300_000d;
    /** Ratio above {@link #SPEED_FLOOR} that scores a full 100 (300 KB/s * 20 = 6 MB/s). */
    private static final double SPEED_RANGE = 20d;
    /** Score assumed for an unmeasured axis, so one unknown does not zero the whole blend. */
    private static final double QUALITY_UNKNOWN = 30d;
    private static final double SPEED_UNKNOWN = 20d;
    /** Quality carries a bit more weight than speed in the composite score. */
    private static final double QUALITY_WEIGHT = 0.6d;
    /** Tallest resolution the quality axis normalises against. */
    private static final int MAX_HEIGHT = 2160;
    /**
     * Bits per pixel at which an encode counts as well fed - roughly 1080P at 2 Mbps or 4K at
     * 8 Mbps. Resolution is multiplied by how far a stream's density strays from this reference.
     */
    private static final double REFERENCE_BPP = 1d;
    /** A starved encode loses at most half of its resolution score. */
    private static final double FACTOR_MIN = 0.5d;
    /** A rich encode gains at most 15%, so resolution still leads the ordering. */
    private static final double FACTOR_MAX = 1.15d;
    /**
     * Neutral factor for a stream that declares no bitrate. Slightly below the reference, so a
     * measured stream of the same resolution ranks above an unmeasurable one.
     */
    private static final double FACTOR_UNKNOWN = 0.95d;

    private static final Map<String, Long> SPEEDS = new ConcurrentHashMap<>();
    private static final Map<String, Integer> WIDTHS = new ConcurrentHashMap<>();
    private static final Map<String, Integer> HEIGHTS = new ConcurrentHashMap<>();
    private static final Map<String, Integer> BITRATES = new ConcurrentHashMap<>();
    private static final Map<String, Long> PROBED_AT = new ConcurrentHashMap<>();

    private ResultScore() {
    }

    /** The identity of one search result: its site plus the site-local vod id. */
    public static String key(@Nullable String siteKey, @Nullable String vodId) {
        return (siteKey == null ? "" : siteKey) + "|" + (vodId == null ? "" : vodId);
    }

    /** Records one probe result. A zero size or bitrate keeps a previously known value. */
    public static void record(@Nullable String key, long bps, int width, int height, int bitrate) {
        if (key == null || key.isEmpty()) return;
        if (bps > 0) SPEEDS.put(key, bps);
        if (height > 0) HEIGHTS.merge(key, height, Math::max);
        if (width > 0) WIDTHS.merge(key, width, Math::max);
        if (bitrate > 0) BITRATES.merge(key, bitrate, Math::max);
    }

    /** Records a measurement without a known frame width; 16:9 is assumed. */
    public static void record(@Nullable String key, long bps, int height, int bitrate) {
        record(key, bps, estimatedWidth(height), height, bitrate);
    }

    /** Records a measurement whose stream declares no bitrate. */
    public static void record(@Nullable String key, long bps, int height) {
        record(key, bps, estimatedWidth(height), height, UNKNOWN_BITRATE);
    }

    public static long bps(@Nullable String key) {
        if (key == null || key.isEmpty()) return UNKNOWN_BPS;
        Long value = SPEEDS.get(key);
        return value == null ? UNKNOWN_BPS : value;
    }

    public static int height(@Nullable String key) {
        if (key == null || key.isEmpty()) return UNKNOWN_HEIGHT;
        Integer value = HEIGHTS.get(key);
        return value == null ? UNKNOWN_HEIGHT : value;
    }

    /** Frame width in pixels, or {@code 0} when it was never observed. */
    public static int width(@Nullable String key) {
        if (key == null || key.isEmpty()) return 0;
        Integer value = WIDTHS.get(key);
        return value == null ? 0 : value;
    }

    /** The bitrate the stream declares, in bits per second, or {@link #UNKNOWN_BITRATE}. */
    public static int bitrate(@Nullable String key) {
        if (key == null || key.isEmpty()) return UNKNOWN_BITRATE;
        Integer value = BITRATES.get(key);
        return value == null ? UNKNOWN_BITRATE : value;
    }

    /** Whether anything at all is known about this result. */
    public static boolean isKnown(@Nullable String key) {
        return bps(key) != UNKNOWN_BPS || height(key) != UNKNOWN_HEIGHT || bitrate(key) != UNKNOWN_BITRATE;
    }
    /** Remembers that a probe finished (successfully or not), so it is not retried immediately. */
    public static void markProbed(@Nullable String key, long now) {
        if (key == null || key.isEmpty()) return;
        PROBED_AT.put(key, now);
    }

    /** Whether {@code key} was probed less than {@code cooldownMs} ago. */
    public static boolean isFresh(@Nullable String key, long now, long cooldownMs) {
        if (key == null || key.isEmpty()) return false;
        Long at = PROBED_AT.get(key);
        return at != null && now - at < cooldownMs;
    }

    /**
     * Orders two results for {@code mode}. A probed result always sorts before an unprobed one;
     * within that, the mode decides, and every mode falls back to the other axis so the order is
     * total (a stable sort then keeps arrival order for genuine ties).
     */
    public static int compare(Mode mode, @Nullable String left, @Nullable String right) {
        boolean leftKnown = isKnown(left);
        boolean rightKnown = isKnown(right);
        if (leftKnown != rightKnown) return leftKnown ? -1 : 1;
        if (mode == Mode.SPEED) {
            int byBps = Long.compare(bps(right), bps(left));
            return byBps != 0 ? byBps : Integer.compare(height(right), height(left));
        }
        if (mode == Mode.COMPOSITE) {
            int byScore = Double.compare(composite(right), composite(left));
            return byScore != 0 ? byScore : byQuality(left, right);
        }
        return byQuality(left, right);
    }

    /**
     * Picture quality, in one number: the resolution score scaled by how much data backs each
     * pixel. A 4K stream at 3 Mbps lands at half of its resolution score (about the same as a rich
     * 1080P) because the picture is starved; a 4K stream at 12 Mbps keeps it all. Throughput only
     * breaks real ties, since it says how fast the file arrives, not how it looks.
     */
    private static int byQuality(@Nullable String left, @Nullable String right) {
        int byPicture = Double.compare(picture(right), picture(left));
        if (byPicture != 0) return byPicture;
        int byBitrate = Integer.compare(bitrate(right), bitrate(left));
        if (byBitrate != 0) return byBitrate;
        int byHeight = Integer.compare(height(right), height(left));
        if (byHeight != 0) return byHeight;
        return Long.compare(bps(right), bps(left));
    }

    /** The 0..100 picture score of a recorded result. */
    public static double picture(@Nullable String key) {
        return picture(width(key), height(key), bitrate(key));
    }

    /**
     * Resolution blended with bitrate density.
     *
     * <p>Resolution alone overrates a starved 4K: the same content at 1080P with four times the
     * bits per pixel genuinely looks cleaner. So the resolution score is multiplied by the density
     * relative to {@link #REFERENCE_BPP}, bounded on both sides - a starved encode keeps at most
     * half, a rich one gains at most 15% - which keeps resolution in charge while letting bitrate
     * decide between a thin 4K and a solid 1080P.</p>
     *
     * <p>A stream that declares no bitrate (cloud drives, plain MP4) is not punished for the
     * missing number; it takes the {@link #FACTOR_UNKNOWN} middle ground.</p>
     */
    public static double picture(int width, int height, int bitrate) {
        if (height <= 0) return QUALITY_UNKNOWN;
        double base = quality(height);
        if (bitrate <= 0) return Math.min(100d, base * FACTOR_UNKNOWN);
        int pixelsWide = width > 0 ? width : estimatedWidth(height);
        double bitsPerPixel = (double) bitrate / ((double) pixelsWide * height);
        double factor = Math.max(FACTOR_MIN, Math.min(FACTOR_MAX, bitsPerPixel / REFERENCE_BPP));
        return Math.min(100d, base * factor);
    }

    /** Width of a 16:9 frame of this height, used when only the height was observed. */
    private static int estimatedWidth(int height) {
        return height > 0 ? Math.max(1, Math.round(height * 16f / 9f)) : 0;
    }

    /** The 0..100 blend used by {@link Mode#COMPOSITE}. */
    public static double composite(@Nullable String key) {
        return composite(bps(key), picture(key));
    }

    /**
     * The 0..100 blend used by {@link Mode#COMPOSITE}: how good the picture is, and how fast it
     * arrives. The picture half already accounts for bitrate density, so the blend stays a single
     * judgement instead of double-counting the same number.
     */
    public static double composite(long bps, double pictureScore) {
        return QUALITY_WEIGHT * pictureScore + (1 - QUALITY_WEIGHT) * speed(bps);
    }

    /** Resolution on a 0..100 axis; unknown resolutions take a neutral prior below 720p. */
    public static double quality(int height) {
        if (height <= 0) return QUALITY_UNKNOWN;
        return Math.min(100d, 100d * height / MAX_HEIGHT);
    }

    /** Throughput on a 0..100 axis, logarithmic so 300 KB/s and 6 MB/s are the meaningful ends. */
    public static double speed(long bps) {
        if (bps <= 0) return SPEED_UNKNOWN;
        double ratio = bps / SPEED_FLOOR;
        double normalized = Math.log10(ratio) / Math.log10(SPEED_RANGE);
        return Math.max(0d, Math.min(1d, normalized)) * 100d;
    }

    /** Forgets every measurement (source configuration changed, and by tests). */
    public static void clear() {
        SPEEDS.clear();
        WIDTHS.clear();
        HEIGHTS.clear();
        BITRATES.clear();
        PROBED_AT.clear();
    }

    /** How many results have a measurement; exposed for diagnostics. */
    public static int size() {
        return Math.max(SPEEDS.size(), Math.max(HEIGHTS.size(), Math.max(WIDTHS.size(), BITRATES.size())));
    }
}
