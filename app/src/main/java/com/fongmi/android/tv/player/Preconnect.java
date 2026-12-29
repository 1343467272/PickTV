package com.fongmi.android.tv.player;

import android.net.Uri;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Log;

import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.setting.StartupSetting;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Warms the player's DNS/TCP/TLS connection to the stream host before ExoPlayer fetches the
 * manifest and first segment.
 *
 * <p>{@link StartupProbe} was only used inside {@link StartupRace}; the measured "result to first
 * frame" time (0.7-2.8 s) is almost entirely that first fetch, so this runs the same first-byte
 * probe for every other start path — preload-cache hit and ordinary single-line resolve — on the
 * player's own {@code OkHttp.player()} pool. Hosts are de-duplicated for a short window so a race
 * winner is not probed twice. Fire and forget: failures are ignored and never affect playback.</p>
 */
public final class Preconnect {

    private static final String TAG = "PickTVStartup";
    private static final long DEDUPE_WINDOW_MS = 30_000L;
    private static final int MAX_HOSTS = 256;

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "picktv-preconnect");
        thread.setDaemon(true);
        return thread;
    });
    private static final Map<String, Long> RECENT = new ConcurrentHashMap<>();

    private Preconnect() {
    }

    /** Warms the host of a directly playable result (no parse, no extractor). */
    public static void warm(Result result) {
        if (result == null || result.needParse() || result.shouldUseParse()) return;
        String url = result.getRealUrl();
        if (TextUtils.isEmpty(url) || !url.startsWith("http")) return;
        if (Source.get().isExtractorUrl(url)) return;
        warm(url, result.getHeader(), result.getFormat());
    }

    private static void warm(String url, Map<String, String> headers, String format) {
        String host = Uri.parse(url).getHost();
        if (TextUtils.isEmpty(host)) return;
        // LAN proxy / loopback URLs are already local; there is nothing to warm.
        if ("127.0.0.1".equals(host) || "localhost".equalsIgnoreCase(host) || "::1".equals(host)) return;
        long now = SystemClock.elapsedRealtime();
        Long last = RECENT.get(host);
        if (last != null && now - last < DEDUPE_WINDOW_MS) return;
        if (RECENT.size() > MAX_HOSTS) RECENT.clear();
        RECENT.put(host, now);
        Log.i(TAG, "preconnect host=" + host);
        EXECUTOR.submit(() -> StartupProbe.probe(url, headers, format, StartupSetting.getProbeTimeoutMs()));
    }
}
