package com.fongmi.android.tv.player;

import androidx.annotation.Nullable;

import com.fongmi.android.tv.bean.Result;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Small in-memory cache of {@code detailContent} results, used by the list preloaders.
 *
 * <p>Opening a video from the search screen otherwise refetches the detail (site → id) before
 * the episodes are known. Preloading puts that result here so the detail screen renders
 * instantly; entries are consumed on first use so a stale episode list is never replayed, and
 * the map is strictly bounded (LRU) so it can never grow without bound.</p>
 */
public final class DetailCache {

    private static final int MAX_ENTRIES = 40;

    private static final LinkedHashMap<String, Result> CACHE = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Result> eldest) {
            return size() > MAX_ENTRIES;
        }
    };

    private DetailCache() {
    }

    public static String key(String siteKey, String id) {
        return (siteKey == null ? "" : siteKey) + "|" + (id == null ? "" : id);
    }

    /** Returns and consumes the cached detail, or {@code null} when nothing was preloaded. */
    @Nullable
    public static synchronized Result take(String siteKey, String id) {
        return CACHE.remove(key(siteKey, id));
    }

    public static synchronized void put(String siteKey, String id, Result result) {
        if (result == null || result.getList().isEmpty()) return;
        CACHE.put(key(siteKey, id), result);
    }

    public static synchronized void clear() {
        CACHE.clear();
    }
}
