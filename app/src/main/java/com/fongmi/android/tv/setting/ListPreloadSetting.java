package com.fongmi.android.tv.setting;

import com.github.catvod.utils.Prefers;

/**
 * Settings and policy for preloading list screens:
 * <ul>
 *   <li>aggregated search results ({@code CollectFragment}) — resolve the first result of the
 *       top N sites;</li>
 *   <li>watch history ({@code HistoryActivity}) — resolve the newest M entries.</li>
 * </ul>
 *
 * <p>Preloading only resolves the play link and stores it in
 * {@code PreloadCache}; when {@link #isContentEnabled()} is on the opening seconds of the
 * media are also written into the shared ExoPlayer cache, bounded by
 * {@link #getContentSeconds()}.</p>
 */
public final class ListPreloadSetting {

    private static final String KEY_ENABLED = "list_preload_enabled";
    private static final String KEY_SEARCH_SITES = "list_preload_search_sites";
    private static final String KEY_HISTORY_COUNT = "list_preload_history_count";
    private static final String KEY_CONTENT_ENABLED = "list_preload_content_enabled";
    private static final String KEY_CONTENT_SECONDS = "list_preload_content_seconds";
    private static final String KEY_AUTO_CLEAR = "list_preload_auto_clear";

    public static final int DEFAULT_SEARCH_SITES = 10;
    public static final int MIN_SEARCH_SITES = 1;
    public static final int MAX_SEARCH_SITES = 30;

    public static final int DEFAULT_HISTORY_COUNT = 5;
    public static final int MIN_HISTORY_COUNT = 1;
    public static final int MAX_HISTORY_COUNT = 30;

    public static final int DEFAULT_CONTENT_SECONDS = 15;
    public static final int MIN_CONTENT_SECONDS = 5;
    public static final int MAX_CONTENT_SECONDS = 600;

    private ListPreloadSetting() {
    }

    public static boolean isEnabled() {
        return Prefers.getBoolean(KEY_ENABLED, true);
    }

    public static void putEnabled(boolean enabled) {
        Prefers.put(KEY_ENABLED, enabled);
    }

    /** How many search-result sites are resolved up front on the aggregated search screen. */
    public static int getSearchSites() {
        return clamp(Prefers.getInt(KEY_SEARCH_SITES, DEFAULT_SEARCH_SITES), MIN_SEARCH_SITES, MAX_SEARCH_SITES);
    }

    public static void putSearchSites(int sites) {
        Prefers.put(KEY_SEARCH_SITES, clamp(sites, MIN_SEARCH_SITES, MAX_SEARCH_SITES));
    }

    /** How many of the newest history entries are resolved up front. */
    public static int getHistoryCount() {
        return clamp(Prefers.getInt(KEY_HISTORY_COUNT, DEFAULT_HISTORY_COUNT), MIN_HISTORY_COUNT, MAX_HISTORY_COUNT);
    }

    public static void putHistoryCount(int count) {
        Prefers.put(KEY_HISTORY_COUNT, clamp(count, MIN_HISTORY_COUNT, MAX_HISTORY_COUNT));
    }

    /** Whether the opening seconds of the media are also cached, not just the resolved link. */
    public static boolean isContentEnabled() {
        return Prefers.getBoolean(KEY_CONTENT_ENABLED, true);
    }

    public static void putContentEnabled(boolean enabled) {
        Prefers.put(KEY_CONTENT_ENABLED, enabled);
    }

    /** How many seconds of the media are pre-cached when content pre-caching is on. */
    public static int getContentSeconds() {
        return clamp(Prefers.getInt(KEY_CONTENT_SECONDS, DEFAULT_CONTENT_SECONDS), MIN_CONTENT_SECONDS, MAX_CONTENT_SECONDS);
    }

    public static void putContentSeconds(int seconds) {
        Prefers.put(KEY_CONTENT_SECONDS, clamp(seconds, MIN_CONTENT_SECONDS, MAX_CONTENT_SECONDS));
    }

    /** Whether expired / oversized caches are trimmed automatically. */
    public static boolean isAutoClear() {
        return Prefers.getBoolean(KEY_AUTO_CLEAR, true);
    }

    public static void putAutoClear(boolean autoClear) {
        Prefers.put(KEY_AUTO_CLEAR, autoClear);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
