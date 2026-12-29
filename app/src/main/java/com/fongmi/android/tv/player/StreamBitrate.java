package com.fongmi.android.tv.player;

import android.text.TextUtils;

import androidx.annotation.Nullable;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.utils.Task;
import com.github.catvod.net.OkHttp;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * Estimates the bitrate of a stream whose container does not declare one.
 *
 * <p>Cloud-drive sites hand the player either a single-rendition playlist or a remuxed file served
 * through a proxy; neither carries a {@code BANDWIDTH} attribute nor an {@code btrt} box, so media3
 * reports a resolution but no bitrate. The file size combined with the duration is the same number
 * a user would compute by hand, so it is reported honestly as an estimate.</p>
 *
 * <p>Deliberately cheap: one {@code HEAD} (plus a one-byte ranged request for CDNs that refuse
 * HEAD), a hard timeout, no download, and a per-URL cache so reopening the dialog costs nothing.
 * Playlists are skipped because their own size says nothing about the media they describe.</p>
 */
public final class StreamBitrate {

    private static final long BUDGET_MS = 1500L;
    /** Below this the number is meaningless (a fake length, an audio-only stub). */
    private static final long MIN_BPS = 50_000L;
    /** Above this the length was almost certainly a bogus proxy report. */
    private static final long MAX_BPS = 300_000_000L;

    /** "" means "looked, nothing usable" - cached so a failing URL is not probed again. */
    private static final Map<String, String> CACHE = new ConcurrentHashMap<>();

    public interface Callback {

        void onResult(String text);
    }

    private StreamBitrate() {
    }

    /** Resolves on the main thread with "8.4 Mbps", or "" when no estimate is possible. */
    public static void estimate(@Nullable String url, @Nullable Map<String, String> headers, long durationMs, Callback callback) {
        if (TextUtils.isEmpty(url) || !url.startsWith("http") || durationMs <= 0) {
            callback.onResult("");
            return;
        }
        if (isPlaylist(url)) {
            callback.onResult("");
            return;
        }
        String key = key(url, durationMs);
        String cached = CACHE.get(key);
        if (cached != null) {
            callback.onResult(cached);
            return;
        }
        Map<String, String> requestHeaders = headers;
        Task.executor().submit(() -> {
            String text = measure(url, requestHeaders, durationMs);
            CACHE.put(key, text);
            App.post(() -> callback.onResult(text));
        });
    }

    private static String measure(String url, @Nullable Map<String, String> headers, long durationMs) {
        long bytes = size(url, headers);
        if (bytes <= 0) return "";
        long bitsPerSecond = bytes * 8000L / durationMs;
        if (bitsPerSecond < MIN_BPS || bitsPerSecond > MAX_BPS) return "";
        return VideoProbe.bitrateText((int) Math.min(Integer.MAX_VALUE, bitsPerSecond));
    }

    /** Total size of the resource, or a non-positive value when the server will not say. */
    private static long size(String url, @Nullable Map<String, String> headers) {
        try {
            Request.Builder head = new Request.Builder().url(url).head();
            apply(head, headers);
            try (Response response = client().newCall(head.build()).execute()) {
                long length = sizeOf(response);
                if (length > 0) return length;
            }
            // Some CDNs answer HEAD with 206/no length; ask for two bytes and read Content-Range.
            Request.Builder range = new Request.Builder().url(url).header("Range", "bytes=0-1");
            apply(range, headers);
            try (Response response = client().newCall(range.build()).execute()) {
                return sizeOf(response);
            }
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static long sizeOf(Response response) {
        try {
            String contentRange = response.header("Content-Range");
            if (contentRange != null) {
                int slash = contentRange.lastIndexOf('/');
                if (slash >= 0) {
                    String total = contentRange.substring(slash + 1).trim();
                    long value = Long.parseLong(total);
                    if (value > 0) return value;
                }
            }
            return response.body() == null ? -1 : response.body().contentLength();
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static void apply(Request.Builder builder, @Nullable Map<String, String> headers) {
        if (headers == null) return;
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) continue;
            try {
                builder.header(entry.getKey(), entry.getValue());
            } catch (IllegalArgumentException ignored) {
                // A malformed header from a site config must not kill the estimate.
            }
        }
    }

    private static OkHttpClient client() {
        return OkHttp.player().newBuilder()
                .connectTimeout(BUDGET_MS, TimeUnit.MILLISECONDS)
                .readTimeout(BUDGET_MS, TimeUnit.MILLISECONDS)
                .callTimeout(BUDGET_MS + 500L, TimeUnit.MILLISECONDS)
                .build();
    }

    private static boolean isPlaylist(String url) {
        String lower = url.toLowerCase(java.util.Locale.ROOT);
        return lower.contains(".m3u8") || lower.contains(".m3u");
    }

    private static String key(String url, long durationMs) {
        return url + "|" + durationMs;
    }

    /** Forgets cached estimates (source configuration changed, and by tests). */
    public static void clear() {
        CACHE.clear();
    }
}
