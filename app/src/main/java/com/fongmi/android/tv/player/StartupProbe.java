package com.fongmi.android.tv.player;

import android.os.SystemClock;
import android.text.TextUtils;

import androidx.annotation.Nullable;

import com.fongmi.android.tv.setting.StartupSetting;
import com.github.catvod.net.OkHttp;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * First-byte probe used by {@link StartupRace}.
 *
 * <p>{@link #probe} opens the candidate URL over the <em>same</em> {@link OkHttpClient}
 * connection pool the player uses ({@code OkHttp.player()}), so a successful probe both
 * validates the line and leaves a warm DNS + TCP + TLS connection for ExoPlayer to reuse
 * when it starts fetching the manifest / first segment.</p>
 *
 * <p>Progressive URLs are validated with a cheap HEAD first; a ranged GET is the fallback
 * for servers that reject HEAD. HLS playlists are fetched (bounded) and checked for the
 * {@code #EXTM3U} tag. Nothing here throws: every failure is reported as an unhealthy
 * result so a race can simply move on to the next line.</p>
 */
public final class StartupProbe {

    private static final int HLS_READ_LIMIT = 16 * 1024;
    private static final int PROGRESSIVE_READ_LIMIT = 32 * 1024;

    public record Result(boolean ok, long elapsedMs, int code, String detail) {
    }

    private StartupProbe() {
    }

    /** Whether the URL/format describes an HLS playlist (needs a body check instead of HEAD). */
    public static boolean isHls(@Nullable String url, @Nullable String format) {
        if (format != null) {
            String value = format.toLowerCase();
            if (value.contains("mpegurl") || value.contains("m3u")) return true;
        }
        if (url == null || url.isEmpty()) return false;
        // Proxied playlists carry the real extension in the query (e.g. ...&type=xxx.m3u8),
        // so check the whole URL instead of only the (stripped) path.
        String lower = url.toLowerCase();
        return lower.contains(".m3u8") || lower.contains(".m3u");
    }

    public static Result probe(@Nullable String url, @Nullable Map<String, String> headers, @Nullable String format, long timeoutMs) {
        if (TextUtils.isEmpty(url) || !url.startsWith("http")) return new Result(false, 0, 0, "bad-url");
        long timeout = Math.max(500, timeoutMs);
        boolean hls = isHls(url, format);
        long start = SystemClock.elapsedRealtime();
        if (!hls && StartupSetting.isPreconnect()) {
            Result head = execute(client(timeout), request(url, headers, true), false);
            if (head.ok()) return new Result(true, SystemClock.elapsedRealtime() - start, head.code(), "head");
            // A transport-level failure will fail the ranged GET too: don't spend a second timeout.
            if (head.code() == 0) return new Result(false, SystemClock.elapsedRealtime() - start, 0, head.detail());
        }
        Result get = execute(client(timeout), request(url, headers, false), hls);
        return new Result(get.ok(), SystemClock.elapsedRealtime() - start, get.code(), get.detail());
    }

    private static OkHttpClient client(long timeoutMs) {
        return OkHttp.player().newBuilder()
                .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .build();
    }

    private static Request request(String url, @Nullable Map<String, String> headers, boolean head) {
        Request.Builder builder = new Request.Builder().url(url);
        if (head) builder.head();
        else builder.header("Range", "bytes=0-" + (PROGRESSIVE_READ_LIMIT - 1));
        applyHeaders(builder, headers);
        return builder.build();
    }

    private static Result execute(OkHttpClient client, Request request, boolean validateHls) {
        long start = SystemClock.elapsedRealtime();
        try (Response response = client.newCall(request).execute()) {
            long elapsed = SystemClock.elapsedRealtime() - start;
            int code = response.code();
            if (!response.isSuccessful()) return new Result(false, elapsed, code, "http-" + code);
            // A successful HEAD has no body; treat the successful status as reachable.
            if ("HEAD".equalsIgnoreCase(request.method())) return new Result(true, elapsed, code, "head");
            ResponseBody body = response.body();
            if (body == null) return new Result(true, elapsed, code, "empty");
            if (validateHls) {
                String text = readText(body, HLS_READ_LIMIT);
                boolean ok = text != null && text.contains("#EXTM3U");
                return new Result(ok, elapsed, code, ok ? "hls" : "not-hls");
            }
            byte[] data = readBytes(body, PROGRESSIVE_READ_LIMIT);
            return new Result(data.length > 0, elapsed, code, "bytes-" + data.length);
        } catch (Throwable e) {
            return new Result(false, SystemClock.elapsedRealtime() - start, 0, e.getClass().getSimpleName());
        }
    }

    @Nullable
    private static String readText(ResponseBody body, int limit) {
        try {
            byte[] data = readBytes(body, limit);
            if (data.length == 0) return null;
            return new String(data, StandardCharsets.UTF_8);
        } catch (Throwable e) {
            return null;
        }
    }

    private static byte[] readBytes(ResponseBody body, int limit) throws Exception {
        byte[] buffer = new byte[8192];
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int total = 0;
        try (InputStream in = body.byteStream()) {
            while (total < limit) {
                int read = in.read(buffer, 0, Math.min(buffer.length, limit - total));
                if (read <= 0) break;
                out.write(buffer, 0, read);
                total += read;
            }
        }
        return out.toByteArray();
    }

    private static void applyHeaders(Request.Builder builder, @Nullable Map<String, String> headers) {
        if (headers == null) return;
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (TextUtils.isEmpty(entry.getKey()) || TextUtils.isEmpty(entry.getValue())) continue;
            try {
                builder.header(entry.getKey(), entry.getValue());
            } catch (Throwable ignored) {
            }
        }
    }
}
