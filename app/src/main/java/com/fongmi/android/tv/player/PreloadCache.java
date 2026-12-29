package com.fongmi.android.tv.player;

import android.text.TextUtils;
import android.util.Log;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.setting.PreloadSetting;
import com.fongmi.android.tv.utils.Task;
import com.google.gson.Gson;
import com.google.gson.annotations.SerializedName;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Persistent cache of resolved "next episode" play results.
 *
 * <p>While an episode plays, {@link NextEpisodePreloader} resolves the following episode through
 * the normal spider API and stores the resulting {@link Result} here. When the user advances to
 * that episode, playback can start from this snapshot instead of doing another network round trip
 * through the spider.</p>
 *
 * <p>The cache is bounded in two dimensions — age ({@link PreloadSetting#getExpireMillis()}) and
 * entry count ({@link PreloadSetting#getMaxEntries()}) — and is pruned periodically plus on every
 * write, so it can never grow without bound. Users can also clear it manually from settings.</p>
 */
public class PreloadCache {

    private static final String TAG = "PickTVPreload";
    private static final int FILE_VERSION = 1;
    private static final String DIR = "preload";
    private static final String FILE = "next_episode.json";

    /** First cleanup runs shortly after launch; afterwards cleanup runs every 6 hours. */
    private static final long INITIAL_CLEAN_DELAY_MS = TimeUnit.MINUTES.toMillis(1);
    private static final long CLEAN_INTERVAL_MS = TimeUnit.HOURS.toMillis(6);

    private static final AtomicBoolean PERIODIC_SCHEDULED = new AtomicBoolean();
    private static volatile PreloadCache instance;

    private final LinkedHashMap<String, Entry> entries = new LinkedHashMap<>();
    private final File file;
    private final Gson gson;
    private boolean loaded;

    private PreloadCache() {
        this.file = new File(new File(App.get().getCacheDir(), DIR), FILE);
        this.gson = App.gson();
    }

    public static PreloadCache get() {
        if (instance == null) {
            synchronized (PreloadCache.class) {
                if (instance == null) instance = new PreloadCache();
            }
        }
        return instance;
    }

    /** Stable cache key for one episode of one line of one site. */
    public static String key(String siteKey, String flag, String episodeUrl) {
        return (siteKey == null ? "" : siteKey) + "|" + (flag == null ? "" : flag) + "|" + (episodeUrl == null ? "" : episodeUrl);
    }

    /**
     * Returns the cached result for {@code key}, or {@code null} when missing/expired.
     * A hit refreshes the entry's last-access time so the least recently used entries are pruned
     * first when the cache is full.
     */
    public synchronized Result get(String key) {
        if (TextUtils.isEmpty(key)) return null;
        load();
        Entry entry = entries.get(key);
        if (entry == null) return null;
        if (isExpired(entry, System.currentTimeMillis())) {
            entries.remove(key);
            save();
            return null;
        }
        // Update access metadata in memory only; a hot-path hit must not write the cache file on
        // the caller's thread. The next Put/Prune persists it.
        entry.lastAccessAt = System.currentTimeMillis();
        entry.hitCount++;
        return deserialize(entry.result);
    }

    /** Whether a fresh entry exists without refreshing its access time. */
    public synchronized boolean has(String key) {
        if (TextUtils.isEmpty(key)) return false;
        load();
        Entry entry = entries.get(key);
        if (entry == null) return false;
        if (isExpired(entry, System.currentTimeMillis())) {
            entries.remove(key);
            save();
            return false;
        }
        return true;
    }

    /** Stores {@code result} under {@code key}, pruning expired/overflow entries first. */
    public synchronized void put(String key, Result result) {
        if (TextUtils.isEmpty(key) || result == null) return;
        String json = serialize(result);
        if (TextUtils.isEmpty(json)) {
            Log.w(TAG, "put: serialize returned empty key=" + key);
            return;
        }
        load();
        pruneLocked(System.currentTimeMillis());
        long now = System.currentTimeMillis();
        Entry entry = new Entry();
        entry.key = key;
        entry.result = json;
        entry.createdAt = now;
        entry.lastAccessAt = now;
        entry.hitCount = 0;
        entries.put(key, entry);
        pruneLocked(now);
        save();
    }

    public synchronized void remove(String key) {
        if (TextUtils.isEmpty(key)) return;
        load();
        if (entries.remove(key) != null) save();
    }

    /** Removes every cached entry; returns how many were dropped. */
    public synchronized int clear() {
        load();
        int removed = entries.size();
        entries.clear();
        //noinspection ResultOfMethodCallIgnored
        if (file.exists()) file.delete();
        loaded = false;
        return removed;
    }

    /** Drops expired and overflow entries; returns how many were dropped. */
    public synchronized int prune() {
        load();
        int removed = pruneLocked(System.currentTimeMillis());
        if (removed > 0) save();
        return removed;
    }

    public synchronized int size() {
        load();
        return entries.size();
    }

    /** Disk usage of the cache file in bytes. */
    public synchronized long getSizeBytes() {
        load();
        return file.exists() ? file.length() : 0L;
    }

    public synchronized long getTotalHits() {
        load();
        long hits = 0;
        for (Entry entry : entries.values()) hits += entry.hitCount;
        return hits;
    }

    private boolean isExpired(Entry entry, long now) {
        return now - entry.createdAt > PreloadSetting.getExpireMillis();
    }

    private int pruneLocked(long now) {
        int removed = 0;
        Iterator<Map.Entry<String, Entry>> iterator = entries.entrySet().iterator();
        while (iterator.hasNext()) {
            if (isExpired(iterator.next().getValue(), now)) {
                iterator.remove();
                removed++;
            }
        }
        int maxEntries = PreloadSetting.getMaxEntries();
        if (entries.size() > maxEntries) {
            List<Entry> sorted = new ArrayList<>(entries.values());
            sorted.sort(Comparator.comparingLong(entry -> entry.lastAccessAt));
            int overflow = entries.size() - maxEntries;
            for (int i = 0; i < overflow && i < sorted.size(); i++) {
                entries.remove(sorted.get(i).key);
                removed++;
            }
        }
        return removed;
    }

    private void load() {
        if (loaded) return;
        loaded = true;
        entries.clear();
        Log.i(TAG, "load file=" + file.getAbsolutePath() + " exists=" + file.exists() + " size=" + (file.exists() ? file.length() : -1));
        if (!file.exists()) return;
        try (InputStreamReader reader = new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8)) {
            Store store = gson.fromJson(reader, Store.class);
            if (store == null || store.entries == null) return;
            for (Entry entry : store.entries) {
                if (entry == null || TextUtils.isEmpty(entry.key) || TextUtils.isEmpty(entry.result)) continue;
                entries.put(entry.key, entry);
            }
        } catch (Exception ignored) {
            // A corrupt cache must never break playback; start from an empty cache.
            entries.clear();
        }
    }

    private void save() {
        try {
            File parent = file.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) return;
            Store store = new Store();
            store.version = FILE_VERSION;
            store.entries = new ArrayList<>(entries.values());
            try (OutputStreamWriter writer = new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8)) {
                gson.toJson(store, writer);
            }
        } catch (Exception e) {
            Log.w(TAG, "save failed file=" + file.getAbsolutePath() + " : " + e.getClass().getSimpleName() + " " + e.getMessage(), e);
        }
    }

    private String serialize(Result result) {
        try {
            return gson.toJson(result);
        } catch (Exception e) {
            return null;
        }
    }

    private Result deserialize(String json) {
        try {
            return gson.fromJson(json, Result.class);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Installs a low-frequency background cleanup. Safe to call repeatedly; only the first call
     * schedules anything.
     */
    public static void schedulePeriodicCleanup() {
        if (!PERIODIC_SCHEDULED.compareAndSet(false, true)) return;
        Task.schedule(() -> {
            Task.execute(() -> get().prune());
            scheduleNextCleanup();
        }, INITIAL_CLEAN_DELAY_MS, TimeUnit.MILLISECONDS);
    }

    private static void scheduleNextCleanup() {
        Task.schedule(() -> {
            Task.execute(() -> get().prune());
            scheduleNextCleanup();
        }, CLEAN_INTERVAL_MS, TimeUnit.MILLISECONDS);
    }

    private static class Store {
        @SerializedName("version")
        int version;
        @SerializedName("entries")
        List<Entry> entries;
    }

    private static class Entry {
        @SerializedName("key")
        String key;
        @SerializedName("result")
        String result;
        @SerializedName("createdAt")
        long createdAt;
        @SerializedName("lastAccessAt")
        long lastAccessAt;
        @SerializedName("hitCount")
        int hitCount;
    }
}
