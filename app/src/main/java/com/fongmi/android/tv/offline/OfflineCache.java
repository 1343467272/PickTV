package com.fongmi.android.tv.offline;

import androidx.media3.database.StandaloneDatabaseProvider;
import androidx.media3.datasource.cache.ContentMetadata;
import androidx.media3.datasource.cache.NoOpCacheEvictor;
import androidx.media3.datasource.cache.SimpleCache;

import com.fongmi.android.tv.App;

import java.io.File;

/**
 * Dedicated, app-private media3 cache for user-requested offline downloads.
 *
 * <p>It is deliberately separate from the playback/preload cache under {@code Path.exo()}: the
 * streaming cache is an LRU that may evict anything at any time, while a download must survive
 * until the user deletes it. A {@link NoOpCacheEvictor} therefore keeps downloaded content, and
 * {@code OfflineDownloader.remove} is the only thing that reclaims space.</p>
 */
public final class OfflineCache {

    private static final String DIR = "offline";
    private static volatile SimpleCache cache;
    private static volatile StandaloneDatabaseProvider database;

    private OfflineCache() {
    }

    public static File dir() {
        File file = new File(App.get().getFilesDir(), DIR);
        if (!file.exists()) //noinspection ResultOfMethodCallIgnored
            file.mkdirs();
        return file;
    }

    public static synchronized StandaloneDatabaseProvider database() {
        if (database == null) database = new StandaloneDatabaseProvider(App.get());
        return database;
    }

    public static synchronized SimpleCache get() {
        if (cache == null) cache = new SimpleCache(dir(), new NoOpCacheEvictor(), database());
        return cache;
    }

    /** On-disk size of all downloads in bytes. */
    public static long sizeBytes() {
        return get().getCacheSpace();
    }

    /**
     * Size of one downloaded resource.
     *
     * <p>For HLS the download itself often carries no length, but media3 stores the summed segment
     * length in the cache content metadata of the manifest key, which is the download request URI.
     * Progressive downloads fall back to the bytes actually present under that key.</p>
     */
    public static long cachedSize(String uri) {
        if (uri == null || uri.isEmpty()) return 0;
        try {
            SimpleCache cache = get();
            long length = ContentMetadata.getContentLength(cache.getContentMetadata(uri));
            if (length > 0) return length;
            long bytes = cache.getCachedBytes(uri, 0, Long.MAX_VALUE);
            return Math.max(0, bytes);
        } catch (Throwable e) {
            return 0;
        }
    }
}
