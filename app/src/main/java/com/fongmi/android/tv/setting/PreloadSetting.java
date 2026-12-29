package com.fongmi.android.tv.setting;

import com.github.catvod.utils.Prefers;

import java.util.concurrent.TimeUnit;

/**
 * Settings and policy for the "preload next episode" feature.
 *
 * <p>The preload cache is deliberately bounded and time-limited so it can never grow without
 * bound; {@code PreloadCache} enforces these values while pruning.</p>
 */
public class PreloadSetting {

    /** Preloading the next episode is on by default; it only warms the resolver, never plays. */
    private static final String KEY_ENABLED = "preload_next_enabled";
    private static final String KEY_EXPIRE_MINUTES = "preload_next_expire_minutes";
    private static final String KEY_MAX_ENTRIES = "preload_next_max_entries";
    private static final String KEY_PROGRESS_PERCENT = "preload_next_progress_percent";
    private static final String KEY_CACHE_PERCENT = "preload_next_cache_percent";
    private static final String KEY_NETDISK_MB = "preload_netdisk_mb";
    private static final String KEY_DECODER_PREWARM = "preload_decoder_prewarming";
    private static final String KEY_SEAMLESS = "preload_seamless_switch";

    public static final int DEFAULT_EXPIRE_MINUTES = 120;
    public static final int MIN_EXPIRE_MINUTES = 10;
    public static final int MAX_EXPIRE_MINUTES = 24 * 60;
    public static final int DEFAULT_MAX_ENTRIES = 20;
    public static final int MIN_MAX_ENTRIES = 2;
    public static final int MAX_MAX_ENTRIES = 200;

    /** 播放进度达到该百分比后，才开始真正缓存下一集的媒体内容。 */
    public static final int DEFAULT_PROGRESS_PERCENT = 80;
    public static final int MIN_PROGRESS_PERCENT = 10;
    public static final int MAX_PROGRESS_PERCENT = 99;

    /** 预缓存下一集内容的比例（按总时长/总字节算）。 */
    public static final int DEFAULT_CACHE_PERCENT = 10;
    public static final int MIN_CACHE_PERCENT = 1;
    public static final int MAX_CACHE_PERCENT = 100;

    /** 网盘中转代理不返回真实大小时的回退缓存量（MB）；0 表示不做网盘内容预加载。 */
    public static final int DEFAULT_NETDISK_MB = 16;
    public static final int MIN_NETDISK_MB = 0;
    public static final int MAX_NETDISK_MB = 256;

    private PreloadSetting() {
    }

    public static boolean isEnabled() {
        return Prefers.getBoolean(KEY_ENABLED, true);
    }

    public static void putEnabled(boolean enabled) {
        Prefers.put(KEY_ENABLED, enabled);
    }

    public static int getExpireMinutes() {
        return clamp(Prefers.getInt(KEY_EXPIRE_MINUTES, DEFAULT_EXPIRE_MINUTES), MIN_EXPIRE_MINUTES, MAX_EXPIRE_MINUTES);
    }

    public static void putExpireMinutes(int minutes) {
        Prefers.put(KEY_EXPIRE_MINUTES, clamp(minutes, MIN_EXPIRE_MINUTES, MAX_EXPIRE_MINUTES));
    }

    public static long getExpireMillis() {
        return TimeUnit.MINUTES.toMillis(getExpireMinutes());
    }

    public static int getMaxEntries() {
        return clamp(Prefers.getInt(KEY_MAX_ENTRIES, DEFAULT_MAX_ENTRIES), MIN_MAX_ENTRIES, MAX_MAX_ENTRIES);
    }

    public static void putMaxEntries(int entries) {
        Prefers.put(KEY_MAX_ENTRIES, clamp(entries, MIN_MAX_ENTRIES, MAX_MAX_ENTRIES));
    }

    public static int getProgressPercent() {
        return clamp(Prefers.getInt(KEY_PROGRESS_PERCENT, DEFAULT_PROGRESS_PERCENT), MIN_PROGRESS_PERCENT, MAX_PROGRESS_PERCENT);
    }

    public static void putProgressPercent(int percent) {
        Prefers.put(KEY_PROGRESS_PERCENT, clamp(percent, MIN_PROGRESS_PERCENT, MAX_PROGRESS_PERCENT));
    }

    public static int getCachePercent() {
        return clamp(Prefers.getInt(KEY_CACHE_PERCENT, DEFAULT_CACHE_PERCENT), MIN_CACHE_PERCENT, MAX_CACHE_PERCENT);
    }

    public static void putCachePercent(int percent) {
        Prefers.put(KEY_CACHE_PERCENT, clamp(percent, MIN_CACHE_PERCENT, MAX_CACHE_PERCENT));
    }

    public static float getCacheFraction() {
        return getCachePercent() / 100f;
    }

    public static int getNetdiskPrecacheMB() {
        return clamp(Prefers.getInt(KEY_NETDISK_MB, DEFAULT_NETDISK_MB), MIN_NETDISK_MB, MAX_NETDISK_MB);
    }

    public static void putNetdiskPrecacheMB(int mb) {
        Prefers.put(KEY_NETDISK_MB, clamp(mb, MIN_NETDISK_MB, MAX_NETDISK_MB));
    }

    /**
     * Warm a video decoder while the next episode is being preloaded, so the switch does not pay
     * for codec configuration on screen. Uses media3's experimental MediaCodec prewarming, which
     * some devices handle badly, so it can be turned off.
     *
     * <p>Off by default: the preload session holds a second MediaCodec while the current episode is
     * still decoding, and on devices with few hardware decoder instances that makes the on-screen
     * player lose its own codec - reported as {@code ERROR_CODE_FAILED_RUNTIME_CHECK} in the middle
     * of an episode.</p>
     */
    public static boolean isDecoderPrewarmingEnabled() {
        return Prefers.getBoolean(KEY_DECODER_PREWARM, false);
    }

    public static void putDecoderPrewarmingEnabled(boolean enabled) {
        Prefers.put(KEY_DECODER_PREWARM, enabled);
    }

    /** Prewarming only makes sense when the next episode is preloaded at all. */
    public static boolean shouldPrewarmDecoder() {
        return isEnabled() && isDecoderPrewarmingEnabled();
    }

    /**
     * Mount the next episode inside the running player ({@code PreloadMediaSource} in its playlist)
     * so switching is a seek instead of a re-prepare.
     *
     * <p>media3 asserts that such a source is prepared on the preload manager's own looper, so the
     * player and the manager must share one playback looper (see {@code ExoPlayerEngine}); with two
     * separate loopers the assertion fails mid-episode with
     * {@code ERROR_CODE_FAILED_RUNTIME_CHECK}. Can be turned off to fall back to the ordinary
     * pre-resolve/pre-cache path.</p>
     */
    public static boolean isSeamlessEnabled() {
        return isEnabled() && Prefers.getBoolean(KEY_SEAMLESS, true);
    }

    public static void putSeamlessEnabled(boolean enabled) {
        Prefers.put(KEY_SEAMLESS, enabled);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
