package com.fongmi.android.tv.offline;

import android.net.Uri;

import androidx.annotation.Nullable;
import androidx.media3.common.MimeTypes;

import com.github.catvod.net.OkHttp;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Detects whether a resolved media URL is HLS.
 *
 * <p>Sources often hand out proxy URLs without a {@code .m3u8} path or a mime hint (for example
 * {@code http://127.0.0.1:9978/proxy?do=...}). Without a mime, media3's downloader treats them as
 * progressive and only fetches the playlist, so the "download" is a few KB and cannot play
 * offline. Probing the response lets the download use an {@code HlsDownloader} and fetch every
 * segment.</p>
 */
public final class OfflineMediaProbe {

    private static final int PROBE_BYTES = 512;

    private OfflineMediaProbe() {
    }

    /** Returns the best mime hint: the given one, an HLS detection, or null. */
    @Nullable
    public static String inferMime(String url, String hint) {
        if (hint != null && !hint.trim().isEmpty()) return hint.trim();
        if (url == null || !url.startsWith("http")) return null;
        try {
            String path = Uri.parse(url).getPath();
            if (path != null && path.toLowerCase(Locale.ROOT).endsWith(".m3u8")) {
                return MimeTypes.APPLICATION_M3U8;
            }
            Request request = new Request.Builder().url(url).header("Range", "bytes=0-" + PROBE_BYTES).build();
            try (Response response = OkHttp.player().newCall(request).execute()) {
                String contentType = response.header("Content-Type");
                if (contentType != null) {
                    String lower = contentType.toLowerCase(Locale.ROOT);
                    if (lower.contains("mpegurl") || lower.contains("m3u")) return MimeTypes.APPLICATION_M3U8;
                }
                ResponseBody body = response.body();
                if (body != null) {
                    byte[] head = new byte[PROBE_BYTES];
                    int read = body.byteStream().read(head);
                    if (read > 0) {
                        String text = new String(head, 0, read, StandardCharsets.UTF_8);
                        if (text.contains("#EXTM3U")) return MimeTypes.APPLICATION_M3U8;
                    }
                }
            }
        } catch (Throwable ignored) {
            // A failed probe only means we fall back to media3's own inference.
        }
        return null;
    }
}
