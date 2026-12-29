package com.fongmi.android.tv.player;

import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.Nullable;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.api.SiteApi;
import com.fongmi.android.tv.bean.Episode;
import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.setting.StartupSetting;
import com.fongmi.android.tv.utils.Task;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Parallel-line startup (并线起播).
 *
 * <p>Instead of resolving one line and waiting for it, the selected episode is resolved on
 * up to {@link StartupSetting#getMaxLines()} lines that contain a matching episode. Every
 * resolved URL is probed for a first byte through {@link StartupProbe} (which also warms the
 * CDN connection the player will reuse) and the first healthy line starts playing.</p>
 *
 * <p>Policy: the user's selected line wins as soon as it is healthy, and stays preferred for
 * {@link StartupSetting#getSwitchAfterMs()}. Only after that grace period does a healthy
 * alternative win, so a working choice is never overridden merely because another line is
 * slightly faster. When every line fails the caller is asked to fall back to the ordinary
 * single-line path, which keeps parsing / extractor handling intact.</p>
 *
 * <p>Resolution goes through {@link SiteApi#playerContentRaw} which never touches the shared
 * {@code Source} extractors, and any result that needs parsing or points at an extractor URL
 * is rejected before playback. Races are generation-guarded so a stale race can never
 * publish a result after the user switched episodes.</p>
 */
public final class StartupRace {

    private static final String TAG = "PickTVStartup";

    public interface Callback {

        void onResult(Flag winner, Result result, long elapsedMs);

        void onFailure();
    }

    record Candidate(Flag flag, Episode episode) {
    }

    private static final AtomicInteger GENERATION = new AtomicInteger();
    private static final List<Future<?>> FUTURES = new CopyOnWriteArrayList<>();

    private StartupRace() {
    }

    /** Whether the selected episode is a candidate for parallel-line startup at all. */
    public static boolean canRace(@Nullable Site site, boolean useParse, @Nullable Episode episode) {
        if (!StartupSetting.isEnabled()) return false;
        if (useParse) return false;
        if (site == null || site.isEmpty()) return false;
        if (episode == null) return false;
        String url = episode.getUrl();
        if (url.isEmpty() || !url.startsWith("http")) return false;
        return !Source.get().isExtractorUrl(url);
    }

    /**
     * Starts a race. Returns {@code false} when the request is not racy (disabled, parse/extractor
     * content, or fewer than two lines that contain the episode), in which case the caller must
     * use the ordinary single-line path.
     */
    public static boolean start(String siteKey, Site site, boolean useParse, Flag selectedFlag, Episode selectedEpisode, @Nullable List<Flag> flags, Callback callback) {
        cancel();
        if (!canRace(site, useParse, selectedEpisode) || selectedFlag == null) return false;
        List<Candidate> candidates = buildCandidates(selectedFlag, selectedEpisode, flags, StartupSetting.getMaxLines());
        if (candidates.size() < 2) {
            Log.i(TAG, "race skip: single candidate for " + safeName(selectedEpisode));
            return false;
        }
        // A race means a brand-new episode: stop whatever the previous extractor was doing.
        // Resolution itself goes through playerContentRaw, which never touches Source.
        Source.get().stop();
        final int generation = GENERATION.incrementAndGet();
        final long probeTimeout = StartupSetting.getProbeTimeoutMs();
        final long switchAfter = StartupSetting.getSwitchAfterMs();
        final Decision decision = new Decision(generation, selectedFlag, candidates.size(), callback);
        Log.i(TAG, "race start gen=" + generation + " site=" + siteKey + " selected=" + selectedFlag.getFlag()
                + " candidates=" + candidates.size() + " switchAfter=" + switchAfter + " probeTimeout=" + probeTimeout);
        for (Candidate candidate : candidates) {
            Future<?> future = Task.largeExecutor().submit(() -> run(generation, siteKey, candidate, probeTimeout, decision));
            FUTURES.add(future);
        }
        if (switchAfter <= 0) decision.onDeadline();
        else Task.scheduler().schedule(decision::onDeadline, switchAfter, TimeUnit.MILLISECONDS);
        return true;
    }

    /** Aborts the in-flight race; its callbacks will no longer fire. */
    public static void cancel() {
        GENERATION.incrementAndGet();
        for (Future<?> future : FUTURES) future.cancel(true);
        FUTURES.clear();
    }

    private static void run(int generation, String siteKey, Candidate candidate, long probeTimeout, Decision decision) {
        boolean healthy = false;
        Result result = null;
        long elapsed = 0;
        try {
            if (generation != GENERATION.get()) return;
            long resolveStart = SystemClock.elapsedRealtime();
            result = SiteApi.playerContentRaw(siteKey, candidate.flag().getFlag(), candidate.episode().getUrl());
            if (generation != GENERATION.get()) return;
            if (isPlayable(result)) {
                long probeStart = SystemClock.elapsedRealtime();
                StartupProbe.Result probe = StartupProbe.probe(result.getRealUrl(), result.getHeader(), result.getFormat(), probeTimeout);
                healthy = probe.ok();
                elapsed = SystemClock.elapsedRealtime() - probeStart;
                Log.i(TAG, "race line=" + candidate.flag().getFlag() + " healthy=" + healthy
                        + " probe=" + probe.detail() + " code=" + probe.code()
                        + " resolveMs=" + (probeStart - resolveStart) + " probeMs=" + elapsed);
            } else {
                Log.i(TAG, "race line=" + candidate.flag().getFlag() + " rejected " + describe(result));
            }
        } catch (Throwable e) {
            Log.i(TAG, "race line=" + candidate.flag().getFlag() + " failed " + e.getClass().getSimpleName() + " " + e.getMessage());
        } finally {
            decision.onDone(candidate, result, healthy, elapsed);
        }
    }

    private static boolean isPlayable(@Nullable Result result) {
        if (result == null || result.hasMsg() || result.getDrm() != null) return false;
        if (result.needParse() || result.shouldUseParse()) return false;
        String url = result.getRealUrl();
        if (url.isEmpty() || !url.startsWith("http")) return false;
        return !Source.get().isExtractorUrl(url);
    }

    private static String describe(@Nullable Result result) {
        if (result == null) return "null";
        return "msg=" + result.hasMsg() + " parse=" + result.getParse() + " drm=" + (result.getDrm() != null) + " url=" + (result.getRealUrl().isEmpty() ? "empty" : "ok");
    }

    /** The selected line first, then other lines that contain a matching episode. */
    static List<Candidate> buildCandidates(Flag selectedFlag, Episode selectedEpisode, @Nullable List<Flag> flags, int maxLines) {
        List<Candidate> candidates = new ArrayList<>();
        candidates.add(new Candidate(selectedFlag, selectedEpisode));
        if (flags == null) return candidates;
        int limit = Math.max(1, maxLines);
        for (Flag flag : flags) {
            if (candidates.size() >= limit) break;
            if (flag == null || flag.equals(selectedFlag)) continue;
            Episode match = match(flag, selectedEpisode);
            if (match != null) candidates.add(new Candidate(flag, match));
        }
        return candidates;
    }

    /** Finds the same episode on another line by name, then by episode number. */
    @Nullable
    static Episode match(Flag flag, Episode target) {
        if (flag == null || target == null) return null;
        List<Episode> episodes = flag.getEpisodes();
        if (episodes == null || episodes.isEmpty()) return null;
        for (Episode episode : episodes) if (episode.getName().equalsIgnoreCase(target.getName())) return episode;
        int number = target.getNumber();
        if (number > 0) for (Episode episode : episodes) if (episode.getNumber() == number) return episode;
        return null;
    }

    private static String safeName(@Nullable Episode episode) {
        return episode == null ? "" : episode.getName();
    }

    private static final class Decision {

        private final int generation;
        private final Flag selectedFlag;
        private final AtomicInteger remaining;
        private final Callback callback;
        private boolean decided;
        private boolean deadline;
        private Candidate bestAlternative;
        private Result bestAlternativeResult;
        private long bestAlternativeElapsed = Long.MAX_VALUE;

        Decision(int generation, Flag selectedFlag, int total, Callback callback) {
            this.generation = generation;
            this.selectedFlag = selectedFlag;
            this.remaining = new AtomicInteger(total);
            this.callback = callback;
        }

        synchronized void onDone(Candidate candidate, Result result, boolean healthy, long elapsed) {
            if (generation != GENERATION.get() || decided) return;
            if (candidate.flag().equals(selectedFlag)) {
                if (healthy) {
                    decide(candidate, result, elapsed);
                    return;
                }
            } else if (healthy && elapsed < bestAlternativeElapsed) {
                bestAlternative = candidate;
                bestAlternativeResult = result;
                bestAlternativeElapsed = elapsed;
            }
            if (remaining.decrementAndGet() == 0) {
                if (bestAlternative != null) decide(bestAlternative, bestAlternativeResult, bestAlternativeElapsed);
                else decideFailure();
                return;
            }
            if (deadline && bestAlternative != null) decide(bestAlternative, bestAlternativeResult, bestAlternativeElapsed);
        }

        synchronized void onDeadline() {
            if (generation != GENERATION.get() || decided) return;
            deadline = true;
            if (bestAlternative != null) decide(bestAlternative, bestAlternativeResult, bestAlternativeElapsed);
        }

        private void decide(Candidate candidate, Result result, long elapsed) {
            if (decided) return;
            decided = true;
            final Flag winner = candidate.flag();
            Log.i(TAG, "race decided winner=" + winner.getFlag() + " selected=" + selectedFlag.getFlag() + " elapsedMs=" + elapsed);
            App.post(() -> {
                if (generation != GENERATION.get()) return;
                callback.onResult(winner, result, elapsed);
            });
        }

        private void decideFailure() {
            if (decided) return;
            decided = true;
            Log.i(TAG, "race decided failure");
            App.post(() -> {
                if (generation != GENERATION.get()) return;
                callback.onFailure();
            });
        }
    }
}
