package com.fongmi.android.tv.player;

import android.text.TextUtils;
import android.util.Log;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.api.SiteApi;
import com.fongmi.android.tv.bean.Episode;
import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.setting.ListPreloadSetting;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Preloads list screens so a tap opens instantly.
 *
 * <p>Two targets are supported, both link-only by default:
 * <ul>
 *   <li>{@link #preloadSearch} — the aggregated search screen: for the first N sites, the site's
 *       first result is resolved (detail + first episode link) and its detail is kept in
 *       {@link DetailCache} so the detail screen also renders without a network round trip;</li>
 *   <li>{@link #preloadHistory} — the history screen: the newest M entries' current episode is
 *       resolved.</li>
 * </ul>
 *
 * <p>Resolved links go into {@link PreloadCache} under the exact key
 * {@code VideoActivity.getPlayer} looks up, so playback starts without a spider round trip.
 * When {@link ListPreloadSetting#isContentEnabled()} is on, the opening
 * {@link ListPreloadSetting#getContentSeconds()} seconds of each link are additionally written
 * into the shared ExoPlayer cache. Work runs on a single background thread and is
 * generation-guarded, so a new screen cancels the previous run.</p>
 */
public final class ListPreloader {

    private static final String TAG = "PickTVPreload";

    private static final AtomicInteger GENERATION = new AtomicInteger();
    private static final AtomicReference<Future<?>> PENDING = new AtomicReference<>();
    /** Signature of the batch currently running, so the same request is not started twice. */
    private static volatile String runningSignature = "";
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "picktv-list-preload");
        thread.setDaemon(true);
        return thread;
    });

    public interface Callback {

        void onDone(int cached);
    }

    private interface Batch {

        int run(int generation);
    }

    private ListPreloader() {
    }

    /** Preloads the current episode of the newest {@code count} playable history entries. */
    public static void preloadHistory(List<History> items, int count) {
        if (!ListPreloadSetting.isEnabled() || items == null || items.isEmpty()) return;
        List<History> targets = new ArrayList<>();
        for (History item : items) {
            if (targets.size() >= count) break;
            if (item == null || !item.hasPlayableIdentity()) continue;
            targets.add(item);
        }
        StringBuilder signature = new StringBuilder("history");
        for (History item : targets) signature.append('|').append(item.getSiteKey()).append('|').append(item.getVodFlag()).append('|').append(item.getEpisodeUrl());
        start("history", signature.toString(), targets.size(), generation -> {
            int cached = 0;
            for (History item : targets) {
                if (generation != GENERATION.get()) break;
                if (resolve(item.getSiteKey(), item.getVodFlag(), item.getEpisodeUrl(), item.getVodName(), item.getOpening())) cached++;
            }
            return cached;
        });
    }

    /** Preloads the first result of the first {@code count} sites on the search screen. */
    public static void preloadSearch(List<Vod> results, int count) {
        if (!ListPreloadSetting.isEnabled() || results == null || results.isEmpty()) return;
        List<Vod> targets = firstPerSite(results, count);
        StringBuilder signature = new StringBuilder("search");
        for (Vod vod : targets) signature.append('|').append(vod.getSiteKey()).append('|').append(vod.getId());
        start("search", signature.toString(), targets.size(), generation -> {
            int cached = 0;
            for (Vod vod : targets) {
                if (generation != GENERATION.get()) break;
                if (preloadSite(vod, generation)) cached++;
            }
            return cached;
        });
    }

    /** Aborts the in-flight preload; its thread is interrupted and callbacks will not fire. */
    public static synchronized void cancel() {
        GENERATION.incrementAndGet();
        runningSignature = "";
        Future<?> future = PENDING.getAndSet(null);
        if (future != null) future.cancel(true);
    }

    private static synchronized void start(String kind, String signature, int total, Batch batch) {
        if (total <= 0) return;
        // The same screen can ask twice within the same frame; running the identical batch again
        // would only cancel and restart it (observed as a start/cancel pair in the logs).
        if (signature.equals(runningSignature)) {
            Log.i(TAG, "list preload skip duplicate kind=" + kind + " targets=" + total);
            return;
        }
        cancel();
        runningSignature = signature;
        final int generation = GENERATION.incrementAndGet();
        Log.i(TAG, "list preload start kind=" + kind + " targets=" + total
                + " content=" + ListPreloadSetting.isContentEnabled()
                + " contentSeconds=" + ListPreloadSetting.getContentSeconds());
        PENDING.set(EXECUTOR.submit(() -> {
            int cached = 0;
            try {
                cached = batch.run(generation);
            } catch (Throwable e) {
                Log.i(TAG, "list preload aborted " + e.getClass().getSimpleName());
            }
            // "Auto clear" keeps the link cache bounded without waiting for the periodic sweep.
            if (ListPreloadSetting.isAutoClear()) PreloadCache.get().prune();
            synchronized (ListPreloader.class) {
                if (signature.equals(runningSignature)) runningSignature = "";
            }
            Log.i(TAG, "list preload done kind=" + kind + " cached=" + cached + " total=" + total);
        }));
    }

    private static List<Vod> firstPerSite(List<Vod> results, int count) {
        LinkedHashMap<String, Vod> bySite = new LinkedHashMap<>();
        for (Vod vod : results) {
            if (bySite.size() >= count) break;
            if (vod == null || vod.isFolder()) continue;
            String siteKey = vod.getSiteKey();
            if (TextUtils.isEmpty(siteKey) || TextUtils.isEmpty(vod.getId())) continue;
            bySite.putIfAbsent(siteKey, vod);
        }
        return new ArrayList<>(bySite.values());
    }

    private static boolean preloadSite(Vod vod, int generation) {
        try {
            Result detail = SiteApi.detailContent(vod.getSiteKey(), vod.getId());
            if (generation != GENERATION.get()) return false;
            if (detail == null || detail.getList().isEmpty()) return false;
            Vod item = detail.getVod();
            Flag flag = firstFlag(item);
            if (flag == null || flag.getEpisodes().isEmpty()) return false;
            Episode episode = flag.getEpisodes().get(0);
            DetailCache.put(vod.getSiteKey(), vod.getId(), detail);
            return resolve(vod.getSiteKey(), flag.getFlag(), episode.getUrl(), episode.getName(), 0);
        } catch (Throwable e) {
            Log.i(TAG, "list preload site failed " + vod.getSiteKey() + " " + e.getClass().getSimpleName());
            return false;
        }
    }

    private static Flag firstFlag(Vod item) {
        if (item == null) return null;
        for (Flag flag : item.getFlags()) if (flag != null && !flag.getEpisodes().isEmpty()) return flag;
        return null;
    }

    private static boolean resolve(String siteKey, String flag, String episodeUrl, String name, long openingMs) {
        if (TextUtils.isEmpty(siteKey) || TextUtils.isEmpty(flag) || TextUtils.isEmpty(episodeUrl)) return false;
        // Episode URLs are not always http: aggregators store base64 / custom-scheme blobs.
        // Only extractor-backed episodes are skipped (they hold exclusive state).
        if (Source.get().isExtractorUrl(episodeUrl)) return false;
        String key = PreloadCache.key(siteKey, flag, episodeUrl);
        if (PreloadCache.get().has(key)) return false;
        try {
            Result result = SiteApi.playerContentRaw(siteKey, flag, episodeUrl);
            if (!isPlayable(result)) return false;
            PreloadCache.get().put(key, result);
            prefetchContent(result, name, openingMs);
            Log.i(TAG, "list preload cached site=" + siteKey + " flag=" + flag + " episode=" + name);
            return true;
        } catch (Throwable e) {
            Log.i(TAG, "list preload resolve failed site=" + siteKey + " " + e.getClass().getSimpleName());
            return false;
        }
    }

    private static boolean isPlayable(Result result) {
        if (result == null || result.hasMsg() || result.getDrm() != null) return false;
        if (result.needParse() || result.shouldUseParse()) return false;
        String url = result.getRealUrl();
        if (url.isEmpty()) return false;
        return !Source.get().isExtractorUrl(url);
    }

    private static void prefetchContent(Result result, String name, long openingMs) {
        if (!ListPreloadSetting.isContentEnabled()) return;
        String url = result.getRealUrl();
        if (TextUtils.isEmpty(url) || !url.startsWith("http")) return;
        if (Source.get().isExtractorUrl(url)) return;
        Log.i(TAG, "list preload content episode=" + name + " seconds=" + ListPreloadSetting.getContentSeconds() + " opening=" + openingMs);
        MediaPrecache.precacheDurationNow(url, result.getHeader(), result.getFormat(), ListPreloadSetting.getContentSeconds(), openingMs);
    }
}
