package com.fongmi.android.tv.player;

import android.text.TextUtils;
import android.util.Log;

import androidx.annotation.Nullable;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.api.SiteApi;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Episode;
import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.db.AppDatabase;
import com.fongmi.android.tv.setting.ListPreloadSetting;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Pre-resolves the episode a detail screen is about to play, so a tap does not wait for a spider
 * round trip.
 *
 * <p>Two entries share one cache and one in-flight table:</p>
 * <ul>
 *   <li>{@link #preloadAtTap} runs the moment the user taps a list item, before the detail page
 *       opens. It fetches the detail (priming {@link DetailCache} so the page renders instantly),
 *       picks the line/episode the page will auto-play (history flag + remarks, else the first
 *       line) and resolves that link. This is the only place with a real head start, because the
 *       detail page starts playing the pending episode the moment it opens;</li>
 *   <li>{@link #preload} runs after a line is selected on the detail page and warms the rest of the
 *       lines (up to {@link #MAX_LINES}), because switching line also auto-plays immediately.</li>
 * </ul>
 *
 * <p>Resolved links land in {@link PreloadCache} under the exact key {@code VideoActivity.getPlayer}
 * reads. When playback starts while a link is still resolving, {@link #consume} hands the waiting
 * result to the caller instead of issuing a second spider call, so a preload never doubles traffic;
 * on failure the caller falls back to its normal resolve. Link-only, same shape as
 * {@link ListPreloader}: extractor and parse-required episodes are skipped. When
 * {@link ListPreloadSetting#isContentEnabled()} is on, the opening seconds of each link are also
 * written into the shared ExoPlayer cache.</p>
 */
public final class DetailPreloader {

    private static final String TAG = "PickTVPreload";
    /** Selected line plus this many extra lines are pre-resolved after a line is chosen. */
    private static final int MAX_LINES = 8;
    /** Total resolves kept in flight; bounds the burst a fast series of taps can create. */
    private static final int MAX_IN_FLIGHT = 10;

    public interface Sink {

        void onPreloaded(Result result);

        void onUnavailable();
    }

    private record Target(String key, String siteKey, String flag, String episodeUrl, String name, long openingMs) {
    }

    private static final class Task {

        volatile boolean cancelled;
    }

    private static final ExecutorService EXECUTOR = Executors.newCachedThreadPool(task -> {
        Thread thread = new Thread(task, "picktv-detail-preload");
        thread.setDaemon(true);
        return thread;
    });
    private static final Map<String, List<Sink>> WAITERS = new ConcurrentHashMap<>();
    private static final Map<String, Task> IN_FLIGHT = new ConcurrentHashMap<>();

    private DetailPreloader() {
    }

    /**
     * Resolves the pending episode as soon as a list item is tapped, before the detail page opens.
     * The activity start is what gives the resolve its head start.
     */
    public static void preloadAtTap(String siteKey, String id) {
        if (!ListPreloadSetting.isEnabled() || TextUtils.isEmpty(siteKey) || TextUtils.isEmpty(id)) return;
        EXECUTOR.submit(() -> {
            try {
                Result detail = SiteApi.detailContent(siteKey, id);
                if (detail == null || detail.getList().isEmpty()) return;
                DetailCache.put(siteKey, id, detail);
                Vod item = detail.getVod();
                History history = history(siteKey, id);
                Flag selected = selectedFlag(item, history);
                if (selected == null) return;
                String remarks = history == null ? "" : history.getVodRemarks();
                long opening = history == null ? 0 : history.getOpening();
                Target target = targetFor(siteKey, selected, remarks, opening, TextUtils.isEmpty(remarks));
                if (target == null) return;
                Log.i(TAG, "tap preload site=" + siteKey + " flag=" + selected.getFlag() + " episode=" + target.name());
                submit(target);
            } catch (Throwable e) {
                Log.i(TAG, "tap preload failed site=" + siteKey + " " + e.getClass().getSimpleName());
            }
        });
    }

    /**
     * Resolves the pending episode of {@code selected} (and of up to {@link #MAX_LINES}-1 other
     * lines) after the line is chosen, and caches the play links.
     */
    public static void preload(String siteKey, List<Flag> flags, Flag selected, String remarks, long openingMs, boolean strict) {
        if (!ListPreloadSetting.isEnabled()) return;
        List<Target> targets = targets(siteKey, flags, selected, remarks, openingMs, strict);
        for (Target target : targets) submit(target);
    }

    /**
     * If {@code key} is still resolving, registers {@code sink} and returns true; the caller must
     * not start its own resolve. Returns false when there is nothing to wait for.
     */
    public static boolean consume(String key, Sink sink) {
        if (TextUtils.isEmpty(key) || sink == null || !IN_FLIGHT.containsKey(key)) return false;
        WAITERS.computeIfAbsent(key, k -> new CopyOnWriteArrayList<>()).add(sink);
        Log.i(TAG, "detail preload consume key=" + key);
        return true;
    }

    /** Aborts every in-flight preload; waiters fall back to a normal resolve. */
    public static synchronized void cancel() {
        for (Task task : IN_FLIGHT.values()) task.cancelled = true;
        IN_FLIGHT.clear();
        for (String key : new ArrayList<>(WAITERS.keySet())) {
            List<Sink> sinks = WAITERS.remove(key);
            if (sinks != null) notifySinks(sinks, null);
        }
    }

    private static void submit(Target target) {
        if (IN_FLIGHT.size() >= MAX_IN_FLIGHT) return;
        Task task = new Task();
        if (IN_FLIGHT.putIfAbsent(target.key(), task) != null) return;
        Log.i(TAG, "detail preload start site=" + target.siteKey() + " flag=" + target.flag() + " episode=" + target.name());
        EXECUTOR.submit(() -> run(target, task));
    }

    private static void run(Target target, Task task) {
        Result result = null;
        try {
            result = SiteApi.playerContentRaw(target.siteKey(), target.flag(), target.episodeUrl());
            if (task.cancelled || IN_FLIGHT.get(target.key()) != task) {
                result = null;
            } else if (!isPlayable(result)) {
                result = null;
            } else {
                PreloadCache.get().put(target.key(), result);
                prefetchContent(result, target.name(), target.openingMs());
                Log.i(TAG, "detail preload cached site=" + target.siteKey() + " flag=" + target.flag() + " episode=" + target.name());
            }
        } catch (Throwable e) {
            result = null;
            Log.i(TAG, "detail preload failed site=" + target.siteKey() + " " + e.getClass().getSimpleName());
        } finally {
            IN_FLIGHT.remove(target.key(), task);
            List<Sink> sinks = WAITERS.remove(target.key());
            final Result value = result;
            if (sinks != null) notifySinks(sinks, value);
        }
    }

    private static void notifySinks(List<Sink> sinks, Result result) {
        App.post(() -> {
            for (Sink sink : sinks) {
                if (result != null) sink.onPreloaded(result);
                else sink.onUnavailable();
            }
        });
    }

    private static List<Target> targets(String siteKey, List<Flag> flags, Flag selected, String remarks, long openingMs, boolean strict) {
        List<Target> targets = new ArrayList<>();
        addTarget(targets, targetFor(siteKey, selected, remarks, openingMs, strict));
        if (flags != null) {
            for (Flag flag : flags) {
                if (targets.size() >= MAX_LINES) break;
                if (flag == null || flag.equals(selected)) continue;
                addTarget(targets, targetFor(siteKey, flag, remarks, openingMs, strict));
            }
        }
        return targets;
    }

    private static void addTarget(List<Target> targets, @Nullable Target target) {
        if (target == null) return;
        for (Target existing : targets) if (existing.key().equals(target.key())) return;
        if (PreloadCache.get().has(target.key())) return;
        targets.add(target);
    }

    @Nullable
    private static Target targetFor(String siteKey, Flag flag, String remarks, long openingMs, boolean strict) {
        if (TextUtils.isEmpty(siteKey) || flag == null) return null;
        Episode episode = flag.find(remarks, strict);
        // find() returns null in strict mode when nothing matches, and cloud-drive flags only fill
        // their episode URLs once the line is selected; scan for the first playable link either way.
        if (episode == null || TextUtils.isEmpty(episode.getUrl())) episode = firstPlayable(flag.getEpisodes());
        if (episode == null) return null;
        String url = episode.getUrl();
        if (TextUtils.isEmpty(url) || Source.get().isExtractorUrl(url)) return null;
        return new Target(PreloadCache.key(siteKey, flag.getFlag(), url), siteKey, flag.getFlag(), url, episode.getName(), openingMs);
    }

    @Nullable
    private static Episode firstPlayable(List<Episode> episodes) {
        if (episodes == null) return null;
        for (Episode episode : episodes) {
            if (episode == null) continue;
            String url = episode.getUrl();
            if (TextUtils.isEmpty(url) || Source.get().isExtractorUrl(url)) continue;
            return episode;
        }
        return null;
    }

    @Nullable
    private static Flag selectedFlag(Vod item, History history) {
        if (item == null) return null;
        Flag match = history == null ? null : findFlag(item, history.getVodFlag());
        return match != null ? match : firstFlag(item);
    }

    @Nullable
    private static Flag findFlag(Vod item, String flag) {
        if (item == null || TextUtils.isEmpty(flag)) return null;
        for (Flag candidate : item.getFlags()) if (candidate != null && flag.equals(candidate.getFlag())) return candidate;
        return null;
    }

    @Nullable
    private static Flag firstFlag(Vod item) {
        if (item == null) return null;
        for (Flag flag : item.getFlags()) if (flag != null && firstPlayable(flag.getEpisodes()) != null) return flag;
        return null;
    }

    @Nullable
    private static History history(String siteKey, String id) {
        try {
            return History.find(siteKey + AppDatabase.SYMBOL + id + AppDatabase.SYMBOL + VodConfig.getCid());
        } catch (Throwable e) {
            return null;
        }
    }

    private static boolean isPlayable(@Nullable Result result) {
        if (result == null || result.hasMsg() || result.getDrm() != null) return false;
        if (result.needParse() || result.shouldUseParse()) return false;
        String url = result.getRealUrl();
        if (url.isEmpty() || !url.startsWith("http")) return false;
        return !Source.get().isExtractorUrl(url);
    }

    private static void prefetchContent(Result result, String name, long openingMs) {
        if (!ListPreloadSetting.isContentEnabled()) return;
        String url = result.getRealUrl();
        if (TextUtils.isEmpty(url) || !url.startsWith("http") || Source.get().isExtractorUrl(url)) return;
        Log.i(TAG, "detail preload content episode=" + name + " seconds=" + ListPreloadSetting.getContentSeconds() + " opening=" + openingMs);
        MediaPrecache.precacheDurationNow(url, result.getHeader(), result.getFormat(), ListPreloadSetting.getContentSeconds(), openingMs);
    }
}
