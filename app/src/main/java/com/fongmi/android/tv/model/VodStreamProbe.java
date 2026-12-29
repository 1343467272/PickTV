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
 * Measures each search result so the result list can be ordered by picture quality or by speed.
 *
 * <p>Search results carry no resolution and no throughput, so for every result this resolves the
 * site's detail, then each of the title's play lines (线路) to a real play URL and pulls a bounded
 * prefix of it. A title usually offers several lines of different quality and speed, so the
 * measurements of all probed lines are compared and <em>the fastest line is the one that counts</em>:
 * its throughput and its resolution become the result's sort key. A line that is already fast
 * enough ends the probing of that title, because no slower line can be the fastest one.</p>
 *
 * <p>Work is strictly bounded — {@link #MAX_ITEMS_PER_SEARCH} results per search (spread evenly
 * across sites instead of letting the first site eat the whole budget), {@link #MAX_LINES} lines per
 * result, {@link #MAX_IN_FLIGHT} probes at a time, a byte and time budget per line, and a
 * {@link #COOLDOWN_MS} cooldown per result. {@link #cancel()} runs when a new search starts and when
 * the screen goes away, so a stale screen can never reorder a list that is already gone.</p>
 */
public final class VodStreamProbe {

    private static final String TAG = "PickTVQualityProbe";

    /** Callers use this to re-sort once a batch of measurements lands (bounded, best-effort). */
    public interface Callback {

        void onSettled();
    }

    /** Bytes pulled per line probe: enough to separate a slow CDN from a fast one. */
    private static final long BUDGET_BYTES = 512L * 1024L;
    /** Wall-clock cap for one line probe, including detail/play resolution. */
    private static final long BUDGET_MS = 1600L;
    /** A line this fast is taken as the title's speed; probing further lines cannot improve the sort key. */
    private static final long ENOUGH_BPS = 1_500_000L;
    private static final int MAX_IN_FLIGHT = 2;
    /** Per site: only its leading results matter, and each site must get a share of the budget. */
    private static final int ITEMS_PER_SITE = 2;
    /** Per search: the hard ceiling on probes, no matter how many sites answered. */
    private static final int MAX_ITEMS_PER_SEARCH = 18;
    private static final int MAX_LINES = 2;
    private static final long COOLDOWN_MS = 10 * 60 * 1000L;

    private static final ExecutorService EXECUTOR = Executors.newFixedThreadPool(MAX_IN_FLIGHT, task -> {
        Thread thread = new Thread(task, "picktv-quality-probe");
        thread.setDaemon(true);
        return thread;
    });
    private static final Set<String> IN_FLIGHT = ConcurrentHashMap.newKeySet();
    private static final AtomicInteger GENERATION = new AtomicInteger();
    private static final AtomicInteger STARTED = new AtomicInteger();

    private VodStreamProbe() {
    }

    /**
     * Queues a bounded probe of one site's results, reporting back once each measurement settles.
     *
     * <p>Search results stream in one site at a time, so each call only takes that site's leading
     * {@link #ITEMS_PER_SITE} results: the top rows are the ones the user compares, and no single
     * site may starve the others of the shared per-search budget.</p>
     */
    public static void probe(@Nullable List<Vod> items, @Nullable Callback callback) {
        if (items == null || items.isEmpty()) return;
        long now = SystemClock.elapsedRealtime();
        int queued = 0;
        for (Vod vod : items) {
            if (queued >= ITEMS_PER_SITE || STARTED.get() >= MAX_ITEMS_PER_SEARCH) break;
            if (vod != null && submit(vod, now, callback)) queued++;
        }
    }

    private static boolean submit(Vod vod, long now, @Nullable Callback callback) {
        String siteKey = vod.getSiteKey();
        String id = vod.getId();
        if (TextUtils.isEmpty(siteKey) || TextUtils.isEmpty(id)) return false;
        String key = ResultScore.key(siteKey, id);
        if (ResultScore.isFresh(key, now, COOLDOWN_MS)) return false;
        if (!IN_FLIGHT.add(key)) return false;
        STARTED.incrementAndGet();
        final int generation = GENERATION.get();
        EXECUTOR.submit(() -> run(vod, key, generation, callback));
        return true;
    }

    private static void run(Vod vod, String key, int generation, @Nullable Callback callback) {
        try {
            MediaPrecache.Measure measure = generation == GENERATION.get() ? resolve(vod, generation) : null;
            if (generation != GENERATION.get()) return;
            ResultScore.markProbed(key, SystemClock.elapsedRealtime());
            if (measure == null || measure.bps() <= 0) return;
            // The stream's own resolution wins; text hints only fill in when it declares none.
            int height = measure.height() > 0 ? measure.height() : QualityHint.of(vod.getRemarks(), vod.getName(), vod.getId());
            int width = measure.height() > 0 ? measure.width() : 0;
            ResultScore.record(key, measure.bps(), width, height, measure.bitrate());
            // The site's own ranking ("站源" order in the player) reads the same measurement.
            StreamSpeed.record(vod.getSiteKey(), measure.bps());
            Log.i(TAG, "probe site=" + vod.getSiteKey() + " id=" + vod.getId() + " bps=" + measure.bps() + " size=" + width + "x" + height + " bitrate=" + measure.bitrate());
        } catch (Throwable e) {
            Log.i(TAG, "probe failed site=" + vod.getSiteKey() + " " + e.getClass().getSimpleName());
            if (generation == GENERATION.get()) ResultScore.markProbed(key, SystemClock.elapsedRealtime());
        } finally {
            IN_FLIGHT.remove(key);
            if (callback != null && generation == GENERATION.get()) App.post(callback::onSettled);
        }
    }

    /** Resolves the title's lines to play URLs and returns the fastest line's measurement. */
    @Nullable
    private static MediaPrecache.Measure resolve(Vod vod, int generation) throws Exception {
        Result detail = SiteApi.detailContent(vod.getSiteKey(), vod.getId());
        if (generation != GENERATION.get() || detail == null || detail.getList().isEmpty()) return null;
        MediaPrecache.Measure best = null;
        int probed = 0;
        for (Flag flag : detail.getVod().getFlags()) {
            if (flag == null || generation != GENERATION.get() || probed >= MAX_LINES) break;
            Episode episode = firstPlayable(flag.getEpisodes());
            if (episode == null) continue;
            Result result = SiteApi.playerContentRaw(vod.getSiteKey(), flag.getFlag(), episode.getUrl());
            if (generation != GENERATION.get() || !isPlayable(result)) continue;
            probed++;
            MediaPrecache.Measure measure = MediaPrecache.measureStream(result.getRealUrl(), result.getHeader(), result.getFormat(), BUDGET_BYTES, BUDGET_MS);
            if (measure.bps() <= 0) continue;
            if (best == null || measure.bps() > best.bps()) best = measure;
            if (measure.bps() >= ENOUGH_BPS) break;
        }
        return best;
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

    /** Aborts in-flight probes and resets the per-search budget; stale screens cannot publish. */
    public static void cancel() {
        GENERATION.incrementAndGet();
        IN_FLIGHT.clear();
        STARTED.set(0);
    }
}
