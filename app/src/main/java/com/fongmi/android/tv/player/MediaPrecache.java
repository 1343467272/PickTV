package com.fongmi.android.tv.player;

import android.net.Uri;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Log;

import androidx.media3.common.C;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.cache.CacheDataSink;
import androidx.media3.datasource.cache.CacheDataSource;
import androidx.media3.datasource.cache.SimpleCache;
import androidx.media3.datasource.okhttp.OkHttpDataSource;

import com.fongmi.android.tv.model.ResultScore;
import com.fongmi.android.tv.player.exo.MediaSourceFactory;
import com.fongmi.android.tv.setting.PreloadPolicy;
import com.fongmi.android.tv.setting.PreloadSetting;
import com.fongmi.android.tv.setting.Setting;
import com.fongmi.android.tv.utils.Task;
import com.github.catvod.net.OkHttp;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * Pre-caches the beginning of the <em>next</em> episode into the very same ExoPlayer
 * {@link SimpleCache} the player reads from, so switching episodes can start from disk instead of
 * waiting for the CDN.
 *
 * <p>It is triggered once the current episode passes {@link PreloadSetting#getProgressPercent()}
 * and writes roughly {@link PreloadSetting#getCachePercent()} of the next episode. When the show
 * has 片头/片尾 marks the budget is measured against the main content instead of the full episode
 * and the window starts after the intro ({@link PreloadPolicy}), so the skipped intro is not
 * downloaded while the percentage still means the same share of what is actually watched:
 * <ul>
 *   <li>progressive files: a byte range mapped from that content window;</li>
 *   <li>HLS playlists: the segments covering that content window.</li>
 * </ul>
 * Pre-caching is best-effort: it never influences playback directly, and any failure just leaves
 * the cache cold.</p>
 */
public class MediaPrecache {

    private static final String TAG = "PickTVPreload";
    private static final int BUFFER_SIZE = 64 * 1024;
    /** Used for progressive files whose length cannot be determined up front. */
    private static final long FALLBACK_BYTES = 8L * 1024 * 1024;
    /** Below this the reported length is treated as unreliable (e.g. cloud-drive proxies). */
    private static final long MIN_RELIABLE_BYTES = 1024L * 1024L;
    /** Matches file sizes embedded in episode names, e.g. {@code [959.5MB]}. */
    private static final Pattern SIZE_PATTERN = Pattern.compile("\\[\\s*([0-9]+(?:\\.[0-9]+)?)\\s*([KMGT]?B)\\s*\\]", Pattern.CASE_INSENSITIVE);
    private static final AtomicInteger GENERATION = new AtomicInteger();
    private static final AtomicReference<Future<?>> PENDING = new AtomicReference<>();

    private MediaPrecache() {
    }

    /**
     * @param url          final playable URL of the next episode
     * @param headers      request headers the player would use (UA/Referer/Cookie...)
     * @param format       mime type hint, may be null
     * @param cachePercent how much of the next episode's main content to cache (1..100)
     * @param episodeName  episode name; only used to estimate size for cloud-drive proxies
     * @param durationMs   current episode's duration, used to map the show's marks onto bytes
     * @param openingMs    where the intro ends ({@code <= 0} when unset)
     * @param endingMs     length of the outro ({@code <= 0} when unset)
     */
    public static void precache(String url, Map<String, String> headers, String format, int cachePercent, String episodeName, long durationMs, long openingMs, long endingMs) {
        if (!PreloadSetting.isEnabled()) {
            Log.i(TAG, "media precache skip: disabled");
            return;
        }
        if (TextUtils.isEmpty(url) || !url.startsWith("http")) {
            Log.i(TAG, "media precache skip: bad url=" + url);
            return;
        }
        final boolean localProxy = isLocalProxy(url);
        if (localProxy && PreloadSetting.getNetdiskPrecacheMB() <= 0) {
            Log.i(TAG, "media precache skip: netdisk content precache disabled");
            return;
        }
        final long sizeHint = parseSizeHint(episodeName);
        Log.i(TAG, "media precache start url=" + url + " percent=" + cachePercent + " format=" + format + " localProxy=" + localProxy + " sizeHint=" + sizeHint);

        final float fraction = Math.min(Math.max(cachePercent / 100f, 0.01f), 1f);
        final Window window = window(durationMs, openingMs, endingMs, cachePercent);
        final Map<String, String> requestHeaders = headers == null ? new HashMap<>() : new HashMap<>(headers);
        final int generation = GENERATION.incrementAndGet();
        cancelPending();
        Future<?> future = Task.executor().submit(() -> {
            try {
                run(url, requestHeaders, format, fraction, window, generation, sizeHint, localProxy);
            } catch (Throwable ignored) {
                // Pre-caching is opportunistic; failures are silently ignored.
            }
        });
        PENDING.set(future);
    }

    /** Cancels any in-flight pre-cache (leaving the player, switching episodes, ...). */
    public static void cancel() {
        GENERATION.incrementAndGet();
        cancelPending();
    }

    private static void cancelPending() {
        Future<?> future = PENDING.getAndSet(null);
        if (future != null) future.cancel(true);
    }

    /** The content window to pre-cache, or {@code null} when the show has no usable 片头/片尾 marks. */
    private static Window window(long durationMs, long openingMs, long endingMs, int percent) {
        if (!PreloadPolicy.hasContentWindow(durationMs, openingMs, endingMs)) return null;
        long span = PreloadPolicy.precacheSpan(durationMs, openingMs, endingMs, percent);
        return span > 0 ? new Window(durationMs, PreloadPolicy.precacheStart(durationMs, openingMs), span) : null;
    }

    private static void run(String url, Map<String, String> headers, String format, float fraction, Window window, int generation, long sizeHintBytes, boolean localProxy) {
        SimpleCache cache = MediaSourceFactory.getCache();
        if (cache == null) return;

        DataSource.Factory upstream = new OkHttpDataSource.Factory(OkHttp.player()).setDefaultRequestProperties(headers);
        // NOTE: in this media3 fork `setCacheWriteDataSinkFactory(null)` flips the source to
        // read-only (cacheIsReadOnly = factory == null), which silently drops every write. Pass an
        // explicit CacheDataSink so pre-fetched bytes are actually persisted.
        DataSource cacheDataSource = new CacheDataSource.Factory()
                .setCache(cache)
                .setUpstreamDataSourceFactory(upstream)
                .setCacheWriteDataSinkFactory(new CacheDataSink.Factory().setCache(cache))
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                .createDataSource();

        boolean hls = isHls(url, format);
        Log.i(TAG, "media precache branch=" + (hls ? "hls" : "progressive") + " cacheSpaceBefore=" + cache.getCacheSpace());
        if (hls) precacheHls(url, headers, fraction, window, cacheDataSource, generation);
        else precacheProgressive(url, headers, fraction, window, cacheDataSource, generation, sizeHintBytes, localProxy);
        Log.i(TAG, "media precache done url=" + url + " cacheSpaceAfter=" + cache.getCacheSpace());
    }

    private static void precacheProgressive(String url, Map<String, String> headers, float fraction, Window window, DataSource cache, int generation, long sizeHintBytes, boolean localProxy) {
        long total = contentLength(url, headers);
        // With 片头/片尾 marks cache the content window instead of the head: the player resumes at
        // the opening, so bytes before it are dead weight. A small head prefix is still fetched so a
        // faststart moov (and other container init) is on disk.
        if (window != null && total > 0 && window.durationMs() > 0) {
            long offset = (long) ((double) total * window.startMs() / window.durationMs());
            long budget = (long) ((double) total * window.spanMs() / window.durationMs());
            if (offset < 0) offset = 0;
            if (offset > total) offset = total;
            if (offset + budget > total) budget = total - offset;
            if (budget <= 0) return;
            Log.i(TAG, "media progressive total=" + total + " contentStart=" + offset + " budget=" + budget);
            if (offset > 0) readIntoCache(cache, new DataSpec(Uri.parse(url), 0, Math.min(HEAD_BYTES, total)), generation);
            readIntoCache(cache, new DataSpec(Uri.parse(url), offset, budget), generation);
            if (total > offset + budget + TAIL_BYTES) {
                long tail = Math.min(TAIL_BYTES, total - offset - budget);
                Log.i(TAG, "media progressive tail=" + tail + " from=" + (total - tail));
                readIntoCache(cache, new DataSpec(Uri.parse(url), total - tail, tail), generation);
            }
            return;
        }
        long budget;
        if (localProxy && (total <= 0 || total < MIN_RELIABLE_BYTES)) {
            // Cloud-drive proxies stream in chunks and report a bogus (tiny) length; use the size
            // parsed from the episode name, otherwise a small bounded fallback.
            long fallback = PreloadSetting.getNetdiskPrecacheMB() * 1024L * 1024L;
            budget = sizeHintBytes > 0 ? (long) (sizeHintBytes * fraction) : fallback;
            Log.i(TAG, "media progressive (netdisk) total=" + total + " sizeHint=" + sizeHintBytes + " budget=" + budget);
        } else {
            budget = total > 0 ? (long) (total * fraction) : FALLBACK_BYTES;
            Log.i(TAG, "media progressive total=" + total + " budget=" + budget);
        }
        if (budget <= 0) return;
        readIntoCache(cache, new DataSpec(Uri.parse(url), 0, budget), generation);
        // A non-faststart MP4 keeps its moov atom at the end; the player must read it before it can
        // create decoders, so a head-only budget would leave that tail fetch on the network.
        if (total > 0 && total > budget + TAIL_BYTES) {
            long tail = Math.min(TAIL_BYTES, total - budget);
            Log.i(TAG, "media progressive tail=" + tail + " from=" + (total - tail));
            readIntoCache(cache, new DataSpec(Uri.parse(url), total - tail, tail), generation);
        }
    }

    private static void precacheHls(String url, Map<String, String> headers, float fraction, Window window, DataSource cache, int generation) {
        String base = url;
        String playlist = fetch(base, headers);
        if (playlist == null) return;

        // Master playlist: follow the highest-bandwidth variant (matches the player's
        // forceHighestSupportedBitrate preference) so segments use the same URLs the player will.
        if (playlist.contains("#EXT-X-STREAM-INF")) {
            String variant = pickVariant(playlist, base);
            if (variant == null) return;
            base = variant;
            playlist = fetch(base, headers);
            if (playlist == null) return;
        }

        // Cache the media playlist itself so the player does not refetch it.
        readIntoCache(cache, new DataSpec(Uri.parse(base)), generation);

        List<String> segments = new ArrayList<>();
        List<Double> durations = new ArrayList<>();
        parseMedia(playlist, base, segments, durations);
        double total = 0;
        for (double duration : durations) total += duration;
        if (total <= 0) return;

        double start = 0;
        double target = total * fraction;
        if (window != null && window.durationMs() > 0) {
            start = window.startMs() / 1000.0;
            target = start + window.spanMs() / 1000.0;
        }
        Log.i(TAG, "media hls segments=" + segments.size() + " totalDuration=" + total + " start=" + start + " target=" + target);
        double accumulated = 0;
        for (int i = 0; i < segments.size(); i++) {
            if (generation != GENERATION.get()) return;
            double end = accumulated + durations.get(i);
            if (end > start) readIntoCache(cache, new DataSpec(Uri.parse(segments.get(i))), generation);
            accumulated = end;
            if (accumulated >= target) break;
        }
    }

    /** Downloads a DataSpec fully into the cache, aborting early when superseded. */
    private static void readIntoCache(DataSource cache, DataSpec spec, int generation) {
        if (generation != GENERATION.get()) return;
        try {
            cache.open(spec);
            byte[] buffer = new byte[BUFFER_SIZE];
            while (generation == GENERATION.get()) {
                if (cache.read(buffer, 0, buffer.length) == -1) break;
            }
        } catch (Throwable ignored) {
            // Skip unreadable resources; the rest of the playlist may still be usable.
        } finally {
            try {
                cache.close();
            } catch (Throwable ignored) {
            }
        }
    }

    /** How much of a progressive file's head is cached so a faststart moov is available. */
    private static final long HEAD_BYTES = 2L * 1024L * 1024L;

    /** How much of a progressive file's tail is cached for a non-faststart moov atom. */
    private static final long TAIL_BYTES = 4L * 1024L * 1024L;

    /** Main-content window (ms) to pre-cache, measured from the beginning of the stream. */
    private record Window(long durationMs, long startMs, long spanMs) {
    }

    /** Bytes assumed per second of video when only a duration is known (about 2 Mbps). */
    private static final long ASSUMED_BYTES_PER_SECOND = 250L * 1024L;

    /**
     * Blocking, duration-bounded pre-cache for the list preloaders.
     *
     * <p>Unlike {@link #precache} this runs on the caller's thread and never touches the
     * next-episode {@code PENDING}/{@code GENERATION} state, so list preloading cannot cancel
     * (or be cancelled by) the next-episode pre-cache. It aborts when its thread is interrupted,
     * which is how {@code ListPreloader.cancel()} stops it.</p>
     *
     * @param openingMs where the intro ends; the window starts there so the configured seconds are
     *                  spent on content the player will actually reach ({@code <= 0} when unset)
     */
    public static void precacheDurationNow(String url, Map<String, String> headers, String format, int seconds, long openingMs) {
        if (TextUtils.isEmpty(url) || !url.startsWith("http") || seconds <= 0) return;
        try {
            Map<String, String> requestHeaders = headers == null ? new HashMap<>() : new HashMap<>(headers);
            runDuration(url, requestHeaders, format, seconds, openingMs);
        } catch (Throwable ignored) {
            // Opportunistic: a failure just leaves the cache cold.
        }
    }

    private static void runDuration(String url, Map<String, String> headers, String format, int seconds, long openingMs) {
        SimpleCache cache = MediaSourceFactory.getCache();
        if (cache == null) return;
        // The player adds a default User-Agent in PlaySpec.checkUa(); the probe/prefetch must send the
        // same one or a server that checks it returns a different body and HLS detection fails.
        headers = withDefaultUa(headers);
        DataSource.Factory upstream = new OkHttpDataSource.Factory(OkHttp.player()).setDefaultRequestProperties(headers);
        DataSource cacheDataSource = new CacheDataSource.Factory()
                .setCache(cache)
                .setUpstreamDataSourceFactory(upstream)
                .setCacheWriteDataSinkFactory(new CacheDataSink.Factory().setCache(cache))
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                .createDataSource();
        boolean hls = isHls(url, format) || isHlsContent(url, headers);
        Log.i(TAG, "media duration precache branch=" + (hls ? "hls" : "progressive") + " seconds=" + seconds + " opening=" + openingMs + " cacheSpaceBefore=" + cache.getCacheSpace());
        if (hls) {
            precacheHlsSeconds(url, headers, seconds, openingMs, cacheDataSource);
        } else {
            long span = Math.max(1, seconds) * ASSUMED_BYTES_PER_SECOND;
            long offset = openingMs > 0 ? openingMs * ASSUMED_BYTES_PER_SECOND / 1000 : 0;
            long total = contentLength(url, headers);
            // Cache a small head prefix as well, so a faststart moov is available even though the
            // intro itself is skipped.
            if (offset > 0 && total > 0) readIntoCacheNow(cacheDataSource, new DataSpec(Uri.parse(url), 0, Math.min(HEAD_BYTES, total)));
            readIntoCacheNow(cacheDataSource, new DataSpec(Uri.parse(url), offset, span));
            // A non-faststart MP4 keeps its moov atom at the end; the player must read it before it
            // can create decoders, so a head-only budget leaves that tail fetch on the network.
            if (total > offset + span + TAIL_BYTES) {
                long tail = Math.min(TAIL_BYTES, total - offset - span);
                Log.i(TAG, "media duration precache tail=" + tail + " from=" + (total - tail));
                readIntoCacheNow(cacheDataSource, new DataSpec(Uri.parse(url), total - tail, tail));
            }
        }
        Log.i(TAG, "media duration precache done branch=" + (hls ? "hls" : "progressive") + " cacheSpaceAfter=" + cache.getCacheSpace());
    }

    private static void precacheHlsSeconds(String url, Map<String, String> headers, int seconds, long openingMs, DataSource cache) {
        String base = url;
        String playlist = fetch(base, headers);
        if (playlist == null) return;
        if (playlist.contains("#EXT-X-STREAM-INF")) {
            String variant = pickVariant(playlist, base);
            if (variant == null) return;
            base = variant;
            playlist = fetch(base, headers);
            if (playlist == null) return;
        }
        readIntoCacheNow(cache, new DataSpec(Uri.parse(base)));
        List<String> segments = new ArrayList<>();
        List<Double> durations = new ArrayList<>();
        parseMedia(playlist, base, segments, durations);
        double start = openingMs > 0 ? openingMs / 1000.0 : 0;
        double target = start + seconds;
        double accumulated = 0;
        for (int i = 0; i < segments.size(); i++) {
            if (Thread.currentThread().isInterrupted()) return;
            double end = accumulated + durations.get(i);
            if (end > start) readIntoCacheNow(cache, new DataSpec(Uri.parse(segments.get(i))));
            accumulated = end;
            if (accumulated >= target) break;
        }
    }

    /** Downloads a DataSpec fully into the cache until the current thread is interrupted. */
    private static void readIntoCacheNow(DataSource cache, DataSpec spec) {
        if (Thread.currentThread().isInterrupted()) return;
        try {
            cache.open(spec);
            byte[] buffer = new byte[BUFFER_SIZE];
            while (!Thread.currentThread().isInterrupted()) {
                if (cache.read(buffer, 0, buffer.length) == -1) break;
            }
        } catch (Throwable ignored) {
            // Skip unreadable resources; the rest of the playlist may still be usable.
        } finally {
            try {
                cache.close();
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * One stream measurement: throughput in bytes per second ({@code -1} when unusable), the frame
     * size and the bitrate the stream advertises in bits per second ({@code 0} when it declares
     * none, which is the norm for a progressive file and for cloud-drive single-rendition
     * playlists).
     */
    public record Measure(long bps, int width, int height, int bitrate) {

        public static final Measure NONE = new Measure(-1, 0, ResultScore.UNKNOWN_HEIGHT, 0);
    }

    /**
     * Measures real download throughput of a playable stream URL, in bytes per second, by pulling a
     * bounded prefix of it. Returns {@code -1} when nothing could be measured.
     */
    public static long measureBps(String url, Map<String, String> headers, String format, long budgetBytes, long budgetMs) {
        return measureStream(url, headers, format, budgetBytes, budgetMs).bps();
    }

    /**
     * Measures a playable stream URL: throughput, the resolution the stream advertises and the
     * bitrate it declares.
     *
     * <p>Progressive files are read from the start through a ranged request, and their bytes carry
     * no resolution, so only the URL itself can hint at one. HLS playlists resolve to the
     * highest-bandwidth variant and its first segments, so the number reflects the bytes the player
     * would actually receive; a master playlist additionally reports the tallest
     * {@code RESOLUTION=} and the largest {@code BANDWIDTH=}/{@code AVERAGE-BANDWIDTH=} among its
     * variants, while a media playlist reports {@code #EXT-X-BITRATE} when the server includes it.
     * It never throws and never touches the pre-cache.</p>
     */
    public static Measure measureStream(String url, Map<String, String> headers, String format, long budgetBytes, long budgetMs) {
        if (TextUtils.isEmpty(url) || !url.startsWith("http")) return Measure.NONE;
        long budget = Math.max(256L * 1024L, budgetBytes);
        Map<String, String> requestHeaders = withDefaultUa(headers);
        long deadline = SystemClock.elapsedRealtime() + Math.max(500L, budgetMs);
        try {
            boolean hls = isHls(url, format) || isHlsContent(url, requestHeaders);
            if (hls) return measureHls(url, requestHeaders, budget, deadline);
            return new Measure(measureProgressive(url, requestHeaders, budget, deadline), 0, ResultScore.UNKNOWN_HEIGHT, 0);
        } catch (Throwable e) {
            Log.i(TAG, "stream measure failed url=" + url + " " + e.getClass().getSimpleName());
            return Measure.NONE;
        }
    }

    private static long measureProgressive(String url, Map<String, String> headers, long budget, long deadline) {
        Request.Builder builder = new Request.Builder().url(url).header("Range", "bytes=0-" + (budget - 1));
        applyHeaders(builder, headers);
        long start = SystemClock.elapsedRealtime();
        try (Response response = measureClient(deadline).newCall(builder.build()).execute()) {
            if (!response.isSuccessful() || response.body() == null) return -1;
            long total = read(response.body().byteStream(), budget, deadline);
            return rate(total, SystemClock.elapsedRealtime() - start);
        } catch (Throwable e) {
            return -1;
        }
    }

    private static Measure measureHls(String url, Map<String, String> headers, long budget, long deadline) {
        String base = url;
        String playlist = fetch(base, headers);
        if (playlist == null) return Measure.NONE;
        int width = 0;
        int height = ResultScore.UNKNOWN_HEIGHT;
        int bitrate = 0;
        if (playlist.contains("#EXT-X-STREAM-INF")) {
            int[] size = maxResolution(playlist);
            width = size[0];
            height = size[1];
            bitrate = maxBandwidth(playlist);
            String variant = pickVariant(playlist, base);
            if (variant == null) return Measure.NONE;
            base = variant;
            playlist = fetch(base, headers);
            if (playlist == null) return Measure.NONE;
        }
        if (bitrate <= 0) bitrate = extBitrate(playlist);
        List<String> segments = new ArrayList<>();
        List<Double> durations = new ArrayList<>();
        parseMedia(playlist, base, segments, durations);
        if (segments.isEmpty()) return Measure.NONE;
        long start = SystemClock.elapsedRealtime();
        long total = 0;
        for (String segment : segments) {
            if (total >= budget || SystemClock.elapsedRealtime() >= deadline) break;
            Request.Builder builder = new Request.Builder().url(segment);
            applyHeaders(builder, headers);
            try (Response response = measureClient(deadline).newCall(builder.build()).execute()) {
                if (!response.isSuccessful() || response.body() == null) continue;
                total += read(response.body().byteStream(), budget - total, deadline);
            } catch (Throwable ignored) {
            }
        }
        return new Measure(rate(total, SystemClock.elapsedRealtime() - start), width, height, bitrate);
    }

    /**
     * The largest bitrate an HLS master playlist advertises, in bits per second.
     *
     * <p>{@code AVERAGE-BANDWIDTH} is preferred where present because it describes the whole
     * variant rather than its worst moment, and {@code BANDWIDTH} is the fallback. Matching is done
     * on the attribute boundary so {@code BANDWIDTH} does not accidentally match inside
     * {@code AVERAGE-BANDWIDTH}.</p>
     */
    private static int maxBandwidth(String playlist) {
        long best = 0;
        for (String raw : playlist.split("\r?\n")) {
            String line = raw.trim();
            if (!line.startsWith("#EXT-X-STREAM-INF:")) continue;
            long average = attribute(line, "AVERAGE-BANDWIDTH");
            long peak = attribute(line, "BANDWIDTH");
            best = Math.max(best, Math.max(average, peak));
        }
        return (int) Math.min(Integer.MAX_VALUE, best);
    }

    /** The numeric value of {@code NAME=} in an attribute list, or {@code 0}. */
    private static long attribute(String line, String name) {
        String token = name + "=";
        int at = line.indexOf(token);
        while (at >= 0) {
            boolean bounded = at == 0 || line.charAt(at - 1) != '-';
            int start = at + token.length();
            int end = start;
            while (end < line.length() && Character.isDigit(line.charAt(end))) end++;
            if (bounded && end > start) {
                try {
                    return Long.parseLong(line.substring(start, end));
                } catch (NumberFormatException ignored) {
                    return 0;
                }
            }
            at = line.indexOf(token, start);
        }
        return 0;
    }

    /** {@code #EXT-X-BITRATE:5000} is in kbps and applies to the segments that follow it. */
    private static int extBitrate(String playlist) {
        int best = 0;
        int at = playlist.indexOf("#EXT-X-BITRATE:");
        while (at >= 0) {
            int start = at + "#EXT-X-BITRATE:".length();
            int end = start;
            while (end < playlist.length() && Character.isDigit(playlist.charAt(end))) end++;
            if (end > start) {
                try {
                    best = Math.max(best, Integer.parseInt(playlist.substring(start, end)) * 1000);
                } catch (NumberFormatException ignored) {
                }
            }
            at = playlist.indexOf("#EXT-X-BITRATE:", end);
        }
        return best;
    }

    /**
     * The tallest {@code RESOLUTION=WxH} advertised by an HLS master playlist, as {@code {w, h}}.
     * Returns {@code {0, 0}} when the playlist says nothing.
     */
    private static int[] maxResolution(String playlist) {
        int bestWidth = 0;
        int bestHeight = ResultScore.UNKNOWN_HEIGHT;
        int at = playlist.indexOf("RESOLUTION=");
        while (at >= 0) {
            int start = at + "RESOLUTION=".length();
            int end = start;
            while (end < playlist.length() && (Character.isDigit(playlist.charAt(end)) || playlist.charAt(end) == 'x' || playlist.charAt(end) == 'X')) end++;
            String value = playlist.substring(start, end);
            int x = value.indexOf('x') >= 0 ? value.indexOf('x') : value.indexOf('X');
            if (x > 0) {
                try {
                    int width = Integer.parseInt(value.substring(0, x).trim());
                    int height = Integer.parseInt(value.substring(x + 1).trim());
                    if (height > bestHeight) {
                        bestHeight = height;
                        bestWidth = width;
                    }
                } catch (NumberFormatException ignored) {
                }
            }
            at = playlist.indexOf("RESOLUTION=", end);
        }
        return new int[]{bestWidth, bestHeight};
    }

    /** Reads up to {@code limit} bytes, stopping at the deadline; the body is closed by the caller. */
    private static long read(InputStream in, long limit, long deadline) throws IOException {
        byte[] buffer = new byte[BUFFER_SIZE];
        long total = 0;
        while (total < limit && SystemClock.elapsedRealtime() < deadline) {
            int count = in.read(buffer, 0, (int) Math.min(buffer.length, limit - total));
            if (count <= 0) break;
            total += count;
        }
        return total;
    }

    private static long rate(long bytes, long elapsedMs) {
        return elapsedMs <= 0 || bytes <= 0 ? -1 : bytes * 1000L / elapsedMs;
    }

    /** A player-pool client whose timeouts end at {@code deadline}, so one slow read cannot hang. */
    private static OkHttpClient measureClient(long deadline) {
        long remaining = Math.max(300L, deadline - SystemClock.elapsedRealtime());
        return OkHttp.player().newBuilder()
                .connectTimeout(remaining, TimeUnit.MILLISECONDS)
                .readTimeout(remaining, TimeUnit.MILLISECONDS)
                .callTimeout(remaining + 300L, TimeUnit.MILLISECONDS)
                .build();
    }

    private static long contentLength(String url, Map<String, String> headers) {
        try {
            Request.Builder builder = new Request.Builder().url(url).head();
            applyHeaders(builder, headers);
            try (Response response = OkHttp.player().newCall(builder.build()).execute()) {
                long length = sizeOf(response);
                if (length > 0) return length;
            }
            // Some CDNs answer HEAD with 206/no length; ask for one byte and read Content-Range.
            Request.Builder range = new Request.Builder().url(url).header("Range", "bytes=0-0");
            applyHeaders(range, headers);
            try (Response response = OkHttp.player().newCall(range.build()).execute()) {
                return sizeOf(response);
            }
        } catch (Throwable ignored) {
        }
        return C.LENGTH_UNSET;
    }

    /** Total size from {@code Content-Range} when present, otherwise from {@code Content-Length}. */
    private static long sizeOf(Response response) {
        try {
            String contentRange = response.header("Content-Range");
            if (contentRange != null) {
                int slash = contentRange.lastIndexOf('/');
                if (slash >= 0) {
                    String total = contentRange.substring(slash + 1).trim();
                    if (!"*".equals(total)) return Long.parseLong(total);
                }
            }
            String length = response.header("Content-Length");
            return length == null ? C.LENGTH_UNSET : Long.parseLong(length.trim());
        } catch (Throwable ignored) {
            return C.LENGTH_UNSET;
        }
    }

    private static String fetch(String url, Map<String, String> headers) {
        try {
            Request.Builder builder = new Request.Builder().url(url);
            applyHeaders(builder, headers);
            try (Response response = OkHttp.player().newCall(builder.build()).execute()) {
                if (!response.isSuccessful() || response.body() == null) return null;
                return response.body().string();
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void applyHeaders(Request.Builder builder, Map<String, String> headers) {
        if (headers == null) return;
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (!TextUtils.isEmpty(entry.getKey()) && !TextUtils.isEmpty(entry.getValue())) builder.header(entry.getKey(), entry.getValue());
        }
    }

    /** Whether the URL points at a loopback proxy (cloud-drive sources route through these). */
    private static boolean isLocalProxy(String url) {
        try {
            String host = Uri.parse(url).getHost();
            return host != null && (host.equals("127.0.0.1") || host.equalsIgnoreCase("localhost") || host.equals("::1"));
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Parses a size such as {@code [959.5MB]} out of an episode name; 0 when absent. */
    static long parseSizeHint(String name) {
        if (TextUtils.isEmpty(name)) return 0;
        try {
            Matcher matcher = SIZE_PATTERN.matcher(name);
            if (!matcher.find()) return 0;
            double value = Double.parseDouble(matcher.group(1));
            long multiplier = switch (matcher.group(2).toUpperCase(Locale.ROOT)) {
                case "KB" -> 1024L;
                case "MB" -> 1024L * 1024L;
                case "GB" -> 1024L * 1024L * 1024L;
                case "TB" -> 1024L * 1024L * 1024L * 1024L;
                default -> 1L;
            };
            return (long) (value * multiplier);
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static boolean isHls(String url, String format) {
        if (!TextUtils.isEmpty(format)) {
            String value = format.toLowerCase(Locale.ROOT);
            if (value.contains("mpegurl") || value.contains("m3u")) return true;
        }
        if (TextUtils.isEmpty(url)) return false;
        String lower = url.toLowerCase(Locale.ROOT);
        // Proxied playlists carry the real extension in the query (e.g. ...&type=xxx.m3u8),
        // so check the whole URL instead of only the path (which is "/proxy" for those).
        return lower.contains(".m3u8") || lower.contains(".m3u");
    }

    /**
     * Detects an HLS playlist from its content. Cloud-drive/CDN play URLs are opaque (a token or an
     * encoded blob), so the URL/format check above misses them and a progressive range fetch would
     * cache bytes the player never reads; the first HLS segment fetch then still goes to the network.
     */
    private static boolean isHlsContent(String url, Map<String, String> headers) {
        try {
            Request.Builder builder = new Request.Builder().url(url);
            applyHeaders(builder, headers);
            try (Response response = OkHttp.player().newCall(builder.build()).execute()) {
                if (!response.isSuccessful() || response.body() == null) return false;
                byte[] buffer = new byte[8192];
                int read = response.body().byteStream().read(buffer);
                return read > 0 && new String(buffer, 0, read, StandardCharsets.UTF_8).contains("#EXTM3U");
            }
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Copies the headers and adds the same default User-Agent the player sends. */
    private static Map<String, String> withDefaultUa(Map<String, String> headers) {
        Map<String, String> result = headers == null ? new HashMap<>() : new HashMap<>(headers);
        for (String key : result.keySet()) if (key != null && key.equalsIgnoreCase("User-Agent")) return result;
        result.put("User-Agent", Setting.getUa().isEmpty() ? PlayerHelper.getDefaultUa() : Setting.getUa());
        return result;
    }

    private static void parseMedia(String playlist, String base, List<String> segments, List<Double> durations) {
        String[] lines = playlist.split("\r?\n");
        double pending = -1;
        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("#EXTINF:")) {
                try {
                    pending = Double.parseDouble(line.substring("#EXTINF:".length()).split(",")[0].trim());
                } catch (Throwable ignored) {
                    pending = -1;
                }
            } else if (!line.startsWith("#")) {
                if (pending >= 0) {
                    segments.add(resolve(base, line));
                    durations.add(pending);
                    pending = -1;
                }
            }
        }
    }

    private static String pickVariant(String playlist, String base) {
        String[] lines = playlist.split("\r?\n");
        long bandwidth = -1;
        long bestBandwidth = -1;
        String best = null;
        for (String raw : lines) {
            String line = raw.trim();
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                bandwidth = parseBandwidth(line);
            } else if (!line.startsWith("#") && !line.isEmpty()) {
                if (bandwidth > bestBandwidth) {
                    bestBandwidth = bandwidth;
                    best = resolve(base, line);
                }
                bandwidth = -1;
            }
        }
        return best;
    }

    private static long parseBandwidth(String line) {
        int start = line.indexOf("BANDWIDTH=");
        if (start < 0) return -1;
        start += "BANDWIDTH=".length();
        int end = start;
        while (end < line.length() && Character.isDigit(line.charAt(end))) end++;
        try {
            return Long.parseLong(line.substring(start, end));
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private static String resolve(String base, String reference) {
        try {
            HttpUrl baseUrl = HttpUrl.parse(base);
            HttpUrl resolved = baseUrl == null ? HttpUrl.parse(reference) : baseUrl.resolve(reference);
            return resolved == null ? reference : resolved.toString();
        } catch (Throwable ignored) {
            return reference;
        }
    }
}
