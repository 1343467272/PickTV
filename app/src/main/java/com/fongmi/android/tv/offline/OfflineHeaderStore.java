package com.fongmi.android.tv.offline;

import java.net.URI;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-download request headers.
 *
 * <p>media3's {@code DownloadRequest} has no header field, and the {@code DownloadManager} owns a
 * single upstream {@code DataSource.Factory} for every download, so headers are registered here at
 * enqueue time and looked up when the manager actually opens a connection. HLS segments usually
 * live on the same origin as the playlist, so an origin-level fallback is kept in addition to the
 * exact-URL match. The map is rehydrated from the download index on startup for interrupted jobs.</p>
 */
public final class OfflineHeaderStore {

    private static final Map<String, Map<String, String>> BY_URL = new ConcurrentHashMap<>();
    private static final Map<String, Map<String, String>> BY_ORIGIN = new ConcurrentHashMap<>();

    private OfflineHeaderStore() {
    }

    public static void put(String url, Map<String, String> headers) {
        if (url == null || url.isEmpty() || headers == null || headers.isEmpty()) return;
        Map<String, String> copy = new HashMap<>(headers);
        BY_URL.put(url, copy);
        String origin = origin(url);
        if (origin != null) BY_ORIGIN.put(origin, copy);
    }

    public static Map<String, String> headersFor(String url) {
        if (url == null || url.isEmpty()) return Collections.emptyMap();
        Map<String, String> headers = BY_URL.get(url);
        if (headers != null) return headers;
        String origin = origin(url);
        if (origin == null) return Collections.emptyMap();
        headers = BY_ORIGIN.get(origin);
        return headers == null ? Collections.emptyMap() : headers;
    }

    public static void clear() {
        BY_URL.clear();
        BY_ORIGIN.clear();
    }

    static String origin(String url) {
        try {
            URI uri = new URI(url);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || host == null) return null;
            int port = uri.getPort();
            return port > 0 ? scheme + "://" + host + ":" + port : scheme + "://" + host;
        } catch (Exception e) {
            return null;
        }
    }
}
