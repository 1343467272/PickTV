package com.fongmi.android.tv.player.exo;

import androidx.media3.datasource.HttpDataSource;

import com.github.catvod.net.OkHttp;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Wraps the ordinary player HTTP source so progressive media can be fetched over several
 * byte-range connections (多连接加速) while everything else keeps using it unchanged.
 *
 * <p>{@link #setParallelAllowed(boolean)} is set per media item by {@code MediaSourceFactory}:
 * playlist/manifest sources (HLS/DASH) must stay single-connection, so the wrapper checks it
 * before it decides anything.</p>
 */
public final class MultiConnDataSourceFactory implements HttpDataSource.Factory {

    private final HttpDataSource.Factory delegate;
    private volatile Map<String, String> defaultProperties = Collections.emptyMap();
    private volatile boolean parallelAllowed;

    public MultiConnDataSourceFactory(HttpDataSource.Factory delegate) {
        this.delegate = delegate;
    }

    /** Whether the media item currently being opened may use parallel byte ranges at all. */
    public void setParallelAllowed(boolean allowed) {
        this.parallelAllowed = allowed;
    }

    public boolean isParallelAllowed() {
        return parallelAllowed;
    }

    /** The request headers ExoPlayer set for the current media item, shared with worker requests. */
    public Map<String, String> getDefaultProperties() {
        return defaultProperties;
    }

    @Override
    public HttpDataSource createDataSource() {
        return new MultiConnDataSource(delegate.createDataSource(), this::getDefaultProperties, parallelAllowed, OkHttp.player());
    }

    @Override
    public HttpDataSource.Factory setDefaultRequestProperties(Map<String, String> properties) {
        Map<String, String> copy = new LinkedHashMap<>(properties);
        this.defaultProperties = copy;
        delegate.setDefaultRequestProperties(copy);
        return this;
    }
}
