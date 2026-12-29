package com.fongmi.android.tv.player;

import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Log;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * End-to-end "click -> first frame" timing for one episode start. Log only: it never changes
 * playback behaviour.
 *
 * <p>A trace opens when the user picks an episode (see {@code VideoActivity.getPlayer}) and records
 * when the play result is in hand (preload cache hit, parallel-line race, or ordinary resolve),
 * when the media item is submitted to the player, when the player turns READY, and when the first
 * frame is rendered. One line is then printed with every delta so a slow start can be attributed
 * to resolve, prepare or decode/render instead of guessed at.</p>
 *
 * <p>Only one trace is active at a time. A newer click supersedes (and logs) an unfinished one, and
 * every mark is idempotent so a player rebuild or a re-resolved quality switch cannot double count.
 * The log tag matches {@code StartupRace} so all startup timing is filterable with
 * {@code adb logcat -s PickTVStartup}.</p>
 */
public final class StartupTrace {

    private static final String TAG = "PickTVStartup";
    private static final AtomicInteger GENERATION = new AtomicInteger();
    private static volatile Session current;

    private StartupTrace() {
    }

    /** Opens a trace at the moment playback of {@code episode} was requested. */
    public static void begin(String site, String flag, String episode) {
        int generation = GENERATION.incrementAndGet();
        Session previous = current;
        if (previous != null) previous.supersede();
        current = new Session(generation, site, flag, episode, SystemClock.elapsedRealtime());
    }

    /**
     * The play result is in hand. {@code source} is one of {@code cache / detail / race / parse /
     * single / offline}; the first call wins so a race or preload result is not overwritten when
     * {@code setPlayer} runs.
     */
    public static void resolved(String source, boolean useParse) {
        Session session = current;
        if (session != null) session.resolved(source, useParse);
    }

    /** The media item has been handed to the player (prepare has been requested). */
    public static void submitted() {
        Session session = current;
        if (session != null) session.submitted();
    }

    /** The player reached {@code Player.STATE_READY}. */
    public static void ready() {
        Session session = current;
        if (session != null) session.ready();
    }

    /** The first frame was rendered: closes and logs the trace. */
    public static void firstFrame() {
        Session session = current;
        if (session != null) session.firstFrame();
    }

    /** The start failed: closes and logs the trace with {@code reason}. */
    public static void fail(String reason) {
        Session session = current;
        if (session != null) session.fail(reason);
    }

    /** Abandons the active trace without a first frame (left the player, switched away). */
    public static void cancel() {
        Session session = current;
        if (session != null) session.cancel();
    }

    /** Mutable state of one start attempt; all marks are idempotent and guarded by the generation. */
    private static final class Session {

        private final int generation;
        private final String site;
        private final String flag;
        private final String episode;
        private final long clickedAt;
        private boolean logged;
        private String source = "";
        private boolean useParse;
        private long resolvedAt;
        private long submittedAt;
        private long readyAt;
        private long firstFrameAt;

        Session(int generation, String site, String flag, String episode, long clickedAt) {
            this.generation = generation;
            this.site = site;
            this.flag = flag;
            this.episode = episode;
            this.clickedAt = clickedAt;
        }

        synchronized void resolved(String source, boolean useParse) {
            if (generation != GENERATION.get() || resolvedAt != 0) return;
            this.source = source == null ? "" : source;
            this.useParse = useParse;
            this.resolvedAt = SystemClock.elapsedRealtime();
        }

        synchronized void submitted() {
            if (logged || submittedAt != 0 || resolvedAt == 0) return;
            submittedAt = SystemClock.elapsedRealtime();
        }

        synchronized void ready() {
            if (logged || readyAt != 0 || submittedAt == 0) return;
            readyAt = SystemClock.elapsedRealtime();
        }

        synchronized void firstFrame() {
            if (logged) return;
            firstFrameAt = SystemClock.elapsedRealtime();
            logged = true;
            log("ok");
        }

        synchronized void fail(String reason) {
            if (logged) return;
            logged = true;
            log(reason == null ? "fail" : reason);
        }

        synchronized void cancel() {
            if (logged) return;
            logged = true;
            log("cancelled");
        }

        synchronized void supersede() {
            if (logged) return;
            logged = true;
            log("superseded");
        }

        /** {@code -1} means the phase never happened, so a stalled start is visible in the log. */
        private static long delta(long from, long to) {
            return from == 0 || to == 0 ? -1 : to - from;
        }

        private void log(String outcome) {
            long end = firstFrameAt != 0 ? firstFrameAt : SystemClock.elapsedRealtime();
            Log.i(TAG, "startup site=" + site + " flag=" + flag + " episode=" + episode
                    + " source=" + (TextUtils.isEmpty(source) ? "none" : source) + " parse=" + useParse
                    + " outcome=" + outcome
                    + " resolveMs=" + delta(clickedAt, resolvedAt)
                    + " submitMs=" + delta(resolvedAt, submittedAt)
                    + " readyMs=" + delta(clickedAt, readyAt)
                    + " decodeMs=" + delta(readyAt, firstFrameAt)
                    + " firstFrameMs=" + delta(clickedAt, firstFrameAt == 0 ? end : firstFrameAt));
        }
    }
}
