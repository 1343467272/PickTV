package com.fongmi.android.tv.offline;

import androidx.annotation.Nullable;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.utils.Task;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Batch-fills the danmaku sidecar of episodes that are already in the offline library.
 *
 * <p>Danmaku is normally captured when a download is queued (see {@link OfflineEnqueuer}), but an
 * episode cached while no danmaku source answered — or cached before danmaku was configured at all
 * — keeps an empty sidecar forever. This walks the cached episodes that still lack
 * {@code <offline>/danmaku/<id>.xml} and re-runs the ordinary search chain for each of them, so
 * they play offline with danmaku later. The manual-search override ({@link #startOverride})
 * reuses the same driver but revisits every episode, so a download whose danmaku came from the
 * wrong source can be replaced without downloading the video again.</p>
 *
 * <p>Two constraints shape the driver. The searches have to be strictly sequential, because
 * {@code DanmakuApi} cancels whatever search is in flight as soon as a new one begins. And a single
 * step must never be able to wedge the batch: {@code DanmakuApi} silently drops the callback of a
 * superseded request (simply playing a video starts one), so every step also carries a watchdog
 * that moves on once the search has overrun its budget.</p>
 */
public final class OfflineDanmakuBatch {

    /** A search may walk several sources; the watchdog only guards against a dropped callback. */
    static final long STEP_TIMEOUT_MS = 90_000L;

    public interface Callback {

        /** {@code done} of {@code total} episodes have been searched. */
        void onProgress(int done, int total);

        /** {@code saved} of {@code total} episodes now have a sidecar ({@code total == 0}: none needed one). */
        void onFinished(int saved, int total);
    }

    /** Seam for tests: searches one episode and calls {@code done} exactly once. */
    interface Fetcher {
        void fetch(OfflineItem item, Runnable done);
    }

    /** Injectable collaborators, so the driver is coverable by a pure JVM test. */
    record Hooks(Fetcher fetcher, Executor post, Executor work, ScheduledExecutorService scheduler, long timeoutMs) {
    }

    private static final AtomicBoolean RUNNING = new AtomicBoolean();
    private static volatile boolean cancelled;

    private OfflineDanmakuBatch() {
    }

    public static boolean isRunning() {
        return RUNNING.get();
    }

    /** Stops after the episode currently being searched. */
    public static void cancel() {
        cancelled = true;
    }

    /**
     * Searches danmaku for the given offline items, skipping the ones that already have a sidecar.
     *
     * @return false when a batch is already running; callbacks are then never invoked.
     */
    public static boolean start(File base, List<OfflineItem> items, @Nullable Callback callback) {
        return start(base, items, callback,
                new Hooks(OfflineDanmakuBatch::fetch, App::post, Task.executor(), Task.scheduler(), STEP_TIMEOUT_MS));
    }

    /**
     * Manual-search override: re-fetches <em>every</em> episode of a show from the source the user
     * just picked and replaces its sidecar, even when one was already stored. The picked source is
     * remembered first ({@code DanmakuApi.rememberManualSource}), so the ordinary chain inside
     * {@link OfflineDanmakuFetcher} resolves that same source for each episode.
     *
     * @param title the show title that keys the remembered source (the group title, not the item's,
     *              so it matches what the search dialog stored).
     */
    public static boolean startOverride(File base, String title, List<OfflineItem> items, @Nullable Callback callback) {
        String show = title == null ? "" : title;
        Fetcher fetcher = (item, done) -> OfflineDanmakuFetcher.fetch(item.getId(),
                show.isEmpty() ? item.getTitle() : show, item.getEpisode(), item.getUrl(), done);
        return startOverride(base, items, callback,
                new Hooks(fetcher, App::post, Task.executor(), Task.scheduler(), STEP_TIMEOUT_MS));
    }

    /**
     * The episodes that still need a download: an id and a title to search by, and no sidecar yet.
     * Episodes whose danmaku is already stored are left untouched, which makes a repeated batch a
     * no-op instead of re-hitting every source.
     */
    public static List<OfflineItem> missing(File base, List<OfflineItem> items) {
        List<OfflineItem> pending = new ArrayList<>();
        for (OfflineItem item : eligible(items)) {
            if (OfflineDanmakuStore.find(base, item.getId()) != null) continue;
            pending.add(item);
        }
        return pending;
    }

    /** Every item a search can target: it carries both an id to key the sidecar and a title to search by. */
    public static List<OfflineItem> eligible(List<OfflineItem> items) {
        List<OfflineItem> pending = new ArrayList<>();
        if (items == null) return pending;
        for (OfflineItem item : items) {
            if (item == null || item.getId().isEmpty() || item.getTitle().isEmpty()) continue;
            pending.add(item);
        }
        return pending;
    }

    static boolean start(File base, List<OfflineItem> items, @Nullable Callback callback, Hooks hooks) {
        return startPending(base, missing(base, items), callback, false, hooks);
    }

    static boolean startOverride(File base, List<OfflineItem> items, @Nullable Callback callback, Hooks hooks) {
        return startPending(base, eligible(items), callback, true, hooks);
    }

    private static boolean startPending(File base, List<OfflineItem> pending, @Nullable Callback callback,
                                        boolean override, Hooks hooks) {
        if (!RUNNING.compareAndSet(false, true)) return false;
        cancelled = false;
        hooks.work().execute(() -> {
            if (pending.isEmpty()) {
                RUNNING.set(false);
                hooks.post().execute(() -> finish(callback, 0, 0));
                return;
            }
            step(base, pending, 0, 0, override, callback, hooks);
        });
        return true;
    }

    private static void step(File base, List<OfflineItem> pending, int index, int saved, boolean override,
                             @Nullable Callback callback, Hooks hooks) {
        if (cancelled || index >= pending.size()) {
            RUNNING.set(false);
            int total = pending.size();
            hooks.post().execute(() -> finish(callback, saved, total));
            return;
        }
        OfflineItem item = pending.get(index);
        int total = pending.size();
        hooks.post().execute(() -> progress(callback, index, total));
        // Snapshot the sidecar before the fetch: the File object would report the overwritten state.
        File before = OfflineDanmakuStore.find(base, item.getId());
        long beforeStamp = before == null ? 0L : before.lastModified();
        long beforeSize = before == null ? -1L : before.length();
        // The fetcher callback and the watchdog race; whichever lands first advances exactly once.
        AtomicBoolean settled = new AtomicBoolean();
        Runnable advance = () -> {
            if (!settled.compareAndSet(false, true)) return;
            hooks.work().execute(() -> {
                boolean stored = stored(OfflineDanmakuStore.find(base, item.getId()), beforeStamp, beforeSize, override);
                step(base, pending, index + 1, saved + (stored ? 1 : 0), override, callback, hooks);
            });
        };
        ScheduledFuture<?> watchdog = hooks.scheduler().schedule(advance, hooks.timeoutMs(), TimeUnit.MILLISECONDS);
        try {
            hooks.fetcher().fetch(item, () -> {
                watchdog.cancel(false);
                advance.run();
            });
        } catch (Throwable t) {
            // A source blowing up must not strand the queue behind this episode.
            watchdog.cancel(false);
            advance.run();
        }
    }

    /**
     * Whether this step produced usable danmaku. A plain fill only has to end up with a sidecar; an
     * override must also have replaced an existing one, otherwise a failed search would be reported
     * as a success while the old sidecar was still in place.
     */
    static boolean stored(@Nullable File after, long beforeStamp, long beforeSize, boolean override) {
        if (after == null) return false;
        if (!override || beforeStamp == 0L) return true;
        return after.lastModified() != beforeStamp || after.length() != beforeSize;
    }

    /** The production fetch: the same chain {@link OfflineEnqueuer} runs while queueing a download. */
    private static void fetch(OfflineItem item, Runnable done) {
        OfflineDanmakuFetcher.fetch(item.getId(), item.getTitle(), item.getEpisode(), item.getUrl(), done);
    }

    private static void progress(@Nullable Callback callback, int done, int total) {
        if (callback != null) callback.onProgress(done, total);
    }

    private static void finish(@Nullable Callback callback, int saved, int total) {
        if (callback != null) callback.onFinished(saved, total);
    }
}
