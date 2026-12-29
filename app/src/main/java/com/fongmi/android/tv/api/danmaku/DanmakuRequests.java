package com.fongmi.android.tv.api.danmaku;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;

/**
 * Networking helpers shared by the ported sources: the Lua {@code url_encode} /
 * {@code url_decode} semantics, host matching and the bounded parallel request fan-out used for
 * segmented danmaku APIs.
 */
public final class DanmakuRequests {

    private DanmakuRequests() {
    }

    /** {@code utils.url_encode}: percent-encodes everything outside {@code [A-Za-z0-9-_.~]}. */
    public static String urlEncode(String value) {
        if (value == null) return "";
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        StringBuilder builder = new StringBuilder(bytes.length * 3);
        for (byte b : bytes) {
            int c = b & 0xff;
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '-' || c == '.' || c == '_' || c == '~') {
                builder.append((char) c);
            } else {
                builder.append('%').append(hex((c >> 4) & 0xf)).append(hex(c & 0xf));
            }
        }
        return builder.toString();
    }

    /** {@code utils.url_decode}: decodes {@code %xx} sequences as UTF-8. */
    public static String percentDecode(String value) {
        if (value == null) return "";
        ByteArrayOutputStream output = new ByteArrayOutputStream(value.length());
        byte[] raw = value.getBytes(StandardCharsets.UTF_8);
        for (int i = 0; i < raw.length; i++) {
            int c = raw[i] & 0xff;
            if (c == '%' && i + 2 < raw.length) {
                int high = Character.digit((char) (raw[i + 1] & 0xff), 16);
                int low = Character.digit((char) (raw[i + 2] & 0xff), 16);
                if (high >= 0 && low >= 0) {
                    output.write((high << 4) | low);
                    i += 2;
                    continue;
                }
            }
            output.write(c);
        }
        return new String(output.toByteArray(), StandardCharsets.UTF_8);
    }

    /** Plain substring match, mirroring the script's {@code path:find('host')} dispatch. */
    public static boolean matches(String query, String... needles) {
        if (query == null) return false;
        for (String needle : needles) if (needle != null && query.contains(needle)) return true;
        return false;
    }

    /**
     * Runs every call with at most {@code concurrency} in flight and returns the responses in the
     * original order. A failing call yields {@code null} instead of aborting the batch, matching
     * {@code parallel_requests} behaviour.
     */
    public static List<DanmakuHttp.Response> collect(DanmakuHttp http, List<DanmakuHttp.Call> calls, int concurrency) {
        List<DanmakuHttp.Response> results = new ArrayList<>(Collections.nCopies(calls == null ? 0 : calls.size(), null));
        if (calls == null || calls.isEmpty()) return results;
        int threads = Math.max(1, Math.min(concurrency, calls.size()));
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<DanmakuHttp.Response>> futures = new ArrayList<>(calls.size());
            for (int i = 0; i < calls.size(); i++) {
                DanmakuHttp.Call call = calls.get(i);
                futures.add(pool.submit(() -> {
                    try {
                        return http.execute(call);
                    } catch (Exception e) {
                        return null;
                    }
                }));
            }
            for (int i = 0; i < futures.size(); i++) {
                try {
                    results.set(i, futures.get(i).get());
                } catch (Exception e) {
                    results.set(i, null);
                }
            }
        } finally {
            pool.shutdownNow();
        }
        return results;
    }

    /** Sequentially merges the successful responses, skipping failures and empty bodies. */
    public static <T> List<T> collectSequential(DanmakuHttp http, List<DanmakuHttp.Call> calls, Function<DanmakuHttp.Response, List<T>> mapper) {
        List<T> merged = new ArrayList<>();
        if (calls == null) return merged;
        for (DanmakuHttp.Call call : calls) {
            try {
                DanmakuHttp.Response response = http.execute(call);
                if (response == null || !response.isSuccessful()) continue;
                List<T> parsed = mapper.apply(response);
                if (parsed != null) merged.addAll(parsed);
            } catch (Exception ignored) {
                // 单个分段失败不影响其余分段，与脚本的 per_response 回调一致。
            }
        }
        return merged;
    }

    private static char hex(int value) {
        return "0123456789ABCDEF".charAt(value & 0xf);
    }
}
