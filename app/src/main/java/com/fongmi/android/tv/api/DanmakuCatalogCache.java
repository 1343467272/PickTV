package com.fongmi.android.tv.api;

import com.fongmi.android.tv.bean.Danmaku;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Small TTL cache for the flattened dandanplay anime catalogue.
 *
 * <p>Searching again for every episode can pick a different anime for the same
 * show. Reusing the previous catalogue keeps an "affinity" to the first successful
 * match (yaozhi-mpv keeps the chosen resolver) and removes one network round trip
 * for every later episode.
 */
final class DanmakuCatalogCache {

    private static final long DEFAULT_TTL_MS = 10 * 60 * 1000L;
    private static final int DEFAULT_MAX_ENTRIES = 32;

    private final Map<String, Cached> entries;
    private final long ttlMs;
    private final int maxEntries;

    DanmakuCatalogCache() {
        this(DEFAULT_TTL_MS, DEFAULT_MAX_ENTRIES);
    }

    DanmakuCatalogCache(long ttlMs, int maxEntries) {
        this.ttlMs = ttlMs;
        this.maxEntries = maxEntries;
        this.entries = new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Cached> eldest) {
                return size() > DanmakuCatalogCache.this.maxEntries;
            }
        };
    }

    synchronized List<Danmaku> get(String key, long now) {
        Cached entry = entries.get(key);
        if (entry == null) return null;
        if (now - entry.time > ttlMs) {
            entries.remove(key);
            return null;
        }
        return entry.catalog;
    }

    synchronized void put(String key, List<Danmaku> catalog, long now) {
        if (catalog == null || catalog.isEmpty()) return;
        entries.put(key, new Cached(catalog, now));
    }

    synchronized int size() {
        return entries.size();
    }

    static String key(String endpoint, String name) {
        return (endpoint == null ? "" : endpoint) + '\u0000' + DanmakuMatcher.key(name);
    }

    private static final class Cached {
        final List<Danmaku> catalog;
        final long time;

        Cached(List<Danmaku> catalog, long time) {
            this.catalog = catalog;
            this.time = time;
        }
    }
}
