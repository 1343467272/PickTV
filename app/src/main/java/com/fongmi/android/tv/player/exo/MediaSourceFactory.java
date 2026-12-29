package com.fongmi.android.tv.player.exo;

import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.database.StandaloneDatabaseProvider;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.datasource.cache.Cache;
import androidx.media3.datasource.cache.CacheDataSource;
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor;
import androidx.media3.datasource.cache.SimpleCache;
import androidx.media3.datasource.okhttp.OkHttpDataSource;
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider;
import androidx.media3.exoplayer.source.ConcatenatingMediaSource2;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy;
import androidx.media3.extractor.DefaultExtractorsFactory;
import androidx.media3.extractor.ExtractorsFactory;
import androidx.media3.extractor.ts.TsExtractor;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.offline.OfflineCache;
import com.github.catvod.net.OkHttp;
import com.github.catvod.utils.Path;

public class MediaSourceFactory implements MediaSource.Factory {

    private final DefaultMediaSourceFactory defaultMediaSourceFactory;
    private MultiConnDataSourceFactory multiConnFactory;
    private HttpDataSource.Factory httpDataSourceFactory;
    private DataSource.Factory dataSourceFactory;
    private ExtractorsFactory extractorsFactory;
    private static SimpleCache cache;

    /** Upper bound for the shared playback/pre-cache store; oldest entries are evicted first. */
    private static final long MAX_CACHE_BYTES = 2L * 1024 * 1024 * 1024;

    public MediaSourceFactory() {
        defaultMediaSourceFactory = new DefaultMediaSourceFactory(getDataSourceFactory(), getExtractorsFactory());
    }

    @NonNull
    @Override
    public MediaSource.Factory setDrmSessionManagerProvider(@NonNull DrmSessionManagerProvider drmSessionManagerProvider) {
        // Delegate instead of ignoring: the preload manager builds its own factory and must share the
        // player's DRM policy, otherwise a DRM source could play but never be preloaded.
        defaultMediaSourceFactory.setDrmSessionManagerProvider(drmSessionManagerProvider);
        return this;
    }

    @NonNull
    @Override
    public MediaSource.Factory setLoadErrorHandlingPolicy(@NonNull LoadErrorHandlingPolicy loadErrorHandlingPolicy) {
        return this;
    }

    @NonNull
    @Override
    public @C.ContentType int[] getSupportedTypes() {
        return defaultMediaSourceFactory.getSupportedTypes();
    }

    @NonNull
    @Override
    public MediaSource createMediaSource(@NonNull MediaItem mediaItem) {
        HttpDataSource.Factory http = getHttpDataSourceFactory();
        http.setDefaultRequestProperties(ExoUtil.extractHeaders(mediaItem));
        String url = mediaItem.requestMetadata.mediaUri != null ? mediaItem.requestMetadata.mediaUri.toString() : "";
        // Progressive files may be pulled over several byte-range connections (多连接加速);
        // playlists/manifests are already segmented and must stay on one connection.
        if (multiConnFactory != null) {
            String mimeType = mediaItem.localConfiguration != null ? mediaItem.localConfiguration.mimeType : null;
            multiConnFactory.setParallelAllowed(!MultiConnPolicy.isStreamingSource(mimeType, url));
        }
        String license = LocalClearKey.license(mediaItem);
        if (license != null) {
            // Inline ClearKey: answer the key request with the key set itself instead of letting
            // media3 fetch the JSON string as if it were a licence URL.
            DefaultMediaSourceFactory local = new DefaultMediaSourceFactory(getDataSourceFactory(), getExtractorsFactory());
            local.setDrmSessionManagerProvider(ignored -> LocalClearKey.create(license));
            return local.createMediaSource(mediaItem);
        }
        if (url.contains("***") && url.contains("|||")) return createConcatenatingMediaSource(mediaItem, url);
        else return defaultMediaSourceFactory.createMediaSource(mediaItem);
    }

    private MediaSource createConcatenatingMediaSource(MediaItem mediaItem, String url) {
        ConcatenatingMediaSource2.Builder builder = new ConcatenatingMediaSource2.Builder();
        for (String split : url.split("\\*\\*\\*")) {
            String[] info = split.split("\\|\\|\\|");
            if (info.length >= 2) builder.add(defaultMediaSourceFactory.createMediaSource(mediaItem.buildUpon().setUri(Uri.parse(info[0])).build()), Long.parseLong(info[1]));
        }
        return builder.build();
    }

    private ExtractorsFactory getExtractorsFactory() {
        if (extractorsFactory == null) extractorsFactory = new DefaultExtractorsFactory().setTsExtractorTimestampSearchBytes(TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES * 10);
        return extractorsFactory;
    }

    private DataSource.Factory getDataSourceFactory() {
        if (dataSourceFactory == null) {
            DataSource.Factory network = new DefaultDataSource.Factory(App.get(), getHttpDataSourceFactory());
            DataSource.Factory streaming = getCacheDataSource(getCache(), network);
            // Downloads are consulted before the LRU streaming cache, so content the user cached
            // for offline use plays entirely from disk even when the network is unavailable.
            dataSourceFactory = getCacheDataSource(OfflineCache.get(), streaming);
        }
        return dataSourceFactory;
    }

    private CacheDataSource.Factory getCacheDataSource(Cache cache, DataSource.Factory upstreamFactory) {
        return new CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(upstreamFactory).setCacheWriteDataSinkFactory(null).setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR);
    }

    private HttpDataSource.Factory getHttpDataSourceFactory() {
        if (httpDataSourceFactory == null) {
            multiConnFactory = new MultiConnDataSourceFactory(new OkHttpDataSource.Factory(OkHttp.player()));
            httpDataSourceFactory = multiConnFactory;
        }
        return httpDataSourceFactory;
    }

    /**
     * Shared playback cache. Exposed so the next-episode media pre-cache can write into exactly the
     * same cache (and cache keys) the player reads from, so pre-cached data is reused on switch.
     */
    public static synchronized SimpleCache getCache() {
        if (cache == null) cache = new SimpleCache(Path.exo(), new LeastRecentlyUsedCacheEvictor(MAX_CACHE_BYTES), new StandaloneDatabaseProvider(App.get()));
        return cache;
    }
}
