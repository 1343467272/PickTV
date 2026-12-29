package com.fongmi.android.tv.model;

import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Log;

import androidx.annotation.Nullable;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.api.SiteApi;
import com.fongmi.android.tv.bean.Episode;
import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.player.MediaPrecache;
import com.fongmi.android.tv.player.Source;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Actively measures a site's playback stream speed for the site-ranking feature.
 *
 * <p>This is deliberately scoped to the ranking feature's own trigger points (the 站源 alternatives
 * list and the 收藏 site tabs), not to ordinary playback: when one of those lists is about to be
 * ranked, each site's current title is resolved (detail + first playable episode → raw play URL)
 * and a bounded prefix of that stream is downloaded through {@link MediaPrecache#measureBps}. The
 * observed throughput is recorded in {@link StreamSpeed}, which then ranks faster sites first.</p>
 *
 * <p>Work is best-effort and strictly bounded: at most {@link #MAX_IN_FLIGHT} probes run at once,
 * at most {@link #MAX_PER_SEARCH} sites are probed per search, and a site is not probed again within
 * {@link #COOLDOWN_MS}. {@link #cancel()} is called when a new search starts and when the screen is
 * destroyed, so a stale screen can never publish or reorder after it is gone.</p>
 */
public final class SiteStreamProbe {

    private static final String TAG = "PickTVStreamSpeed";

    /** Callers use this to re-sort once probe results are in (best-effort, one extra reorder). */
    public interface Callback {

        void onSettled();
    }

    /** Bytes pulled per probe: enough to tell a slow CDN from a fast one without wasting traffic. */
    private static final long BUDGET_BYTES = 1536L * 1024L;
    /** Wall-clock cap for one probe, including playlist resolution. */
    private static final long BUDGET_MS = 2500L;
    private static final int MAX_IN_FLIGHT = 2;
    private static final int MAX_PER_SEARCH = 8;
    private static final long COOLDOWN_MS = 10 * 60 * 1000L;

    private static final ExecutorService EXECUTOR = Executors.newFixedThreadPool(MAX_IN_FLIGHT, task -> {
        Thread thread = new Thread(task, "picktv-stream-speed");
        thread.setDaemon(true);
        return thread;
    });
    private static final Set<String> IN_FLIGHT = ConcurrentHashMap.newKeySet();
    private static final AtomicInteger GENERATION = new AtomicInteger();
    private static final AtomicInteger STARTED = new AtomicInteger();

    private SiteStreamProbe() {
    }

    /** Starts a bounded probe for {@code vod}'s site, reporting back once it settles. */
    public static void probe(@Nullable Vod vod, @Nullable Callback callback) {
        if (vod == null) return;
        String siteKey = vod.getSiteKey();
        String id = vod.getId();
        if (TextUtils.isEmpty(siteKey) || TextUtils.isEmpty(id)) return;
        long now = SystemClock.elapsedRealtime();
        if (StreamSpeed.isFresh(siteKey, now, COOLDOWN_MS)) return;
        if (STARTED.get() >= MAX_PER_SEARCH) return;
        if (!IN_FLIGHT.add(siteKey)) return;
        STARTED.incrementAndGet();
        final int generation = GENERATION.get();
        EXECUTOR.submit(() -> {
            try {
                long bps = generation == GENERATION.get() ? resolveBps(siteKey, id, generation) : -1L;
                if (generation != GENERATION.get()) return;
                StreamSpeed.markProbed(siteKey, SystemClock.elapsedRealtime());
                if (bps > 0) {
                    StreamSpeed.record(siteKey, bps);
                    Log.i(TAG, "probe site=" + siteKey + " bps=" + bps);
                }
            } catch (Throwable e) {
                Log.i(TAG, "probe failed site=" + siteKey + " " + e.getClass().getSimpleName());
                if (generation == GENERATION.get()) StreamSpeed.markProbed(siteKey, SystemClock.elapsedRealtime());
            } finally {
                IN_FLIGHT.remove(siteKey);
                if (callback != null && generation == GENERATION.get()) App.post(callback::onSettled);
            }
        });
    }

    /** Aborts in-flight probes and resets the per-search budget; results from a stale screen are dropped. */
    public static void cancel() {
        GENERATION.incrementAndGet();
        IN_FLIGHT.clear();
        STARTED.set(0);
    }

    /** Resolves {@code vodId} to a playable URL and measures its throughput, or {@code -1}. */
    private static long resolveBps(String siteKey, String vodId, int generation) throws Exception {
        Result detail = SiteApi.detailContent(siteKey, vodId);
        if (generation != GENERATION.get() || detail == null || detail.getList().isEmpty()) return -1;
        Flag flag = firstFlag(detail.getVod());
        if (flag == null) return -1;
        Episode episode = firstPlayable(flag.getEpisodes());
        if (episode == null) return -1;
        Result result = SiteApi.playerContentRaw(siteKey, flag.getFlag(), episode.getUrl());
        if (generation != GENERATION.get() || !isPlayable(result)) return -1;
        return MediaPrecache.measureBps(result.getRealUrl(), result.getHeader(), result.getFormat(), BUDGET_BYTES, BUDGET_MS);
    }

    @Nullable
    private static Flag firstFlag(@Nullable Vod item) {
        if (item == null) return null;
        for (Flag flag : item.getFlags()) if (flag != null && firstPlayable(flag.getEpisodes()) != null) return flag;
        return null;
    }

    @Nullable
    private static Episode firstPlayable(@Nullable List<Episode> episodes) {
        if (episodes == null) return null;
        for (Episode episode : episodes) {
            if (episode == null) continue;
            String url = episode.getUrl();
            if (TextUtils.isEmpty(url) || Source.get().isExtractorUrl(url)) continue;
            return episode;
        }
        return null;
    }

    private static boolean isPlayable(@Nullable Result result) {
        if (result == null || result.hasMsg() || result.getDrm() != null) return false;
        if (result.needParse() || result.shouldUseParse()) return false;
        String url = result.getRealUrl();
        if (url.isEmpty() || !url.startsWith("http")) return false;
        return !Source.get().isExtractorUrl(url);
    }
}
