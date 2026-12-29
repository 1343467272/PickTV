package com.fongmi.android.tv.model;

import android.os.SystemClock;
import android.util.Log;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import com.fongmi.android.tv.Constant;
import com.fongmi.android.tv.api.SiteApi;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.exception.ExtractException;
import com.fongmi.android.tv.node.AndroidNodeSourceManager;
import com.fongmi.android.tv.player.DetailCache;
import com.fongmi.android.tv.utils.Task;
import com.google.common.util.concurrent.FluentFuture;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.MoreExecutors;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public class SiteViewModel extends ViewModel {

    private static final String TAG = "SiteSearch";
    private static final int NODE_SEARCH_MAX_CONCURRENCY = 12;

    private final MutableLiveData<Result> result;
    private final MutableLiveData<Result> player;
    private final MutableLiveData<Result> search;
    private final MutableLiveData<SearchState> searchState;
    private final MutableLiveData<Result> action;

    private final Map<TaskType, ListenableFuture<?>> futures;
    private final Map<TaskType, AtomicInteger> taskIds;
    private final List<Future<?>> searchFuture;
    private final AtomicInteger searchEpoch;

    public SiteViewModel() {
        result = new MutableLiveData<>();
        player = new MutableLiveData<>();
        search = new MutableLiveData<>();
        searchState = new MutableLiveData<>(SearchState.IDLE);
        action = new MutableLiveData<>();
        searchEpoch = new AtomicInteger(0);
        searchFuture = new CopyOnWriteArrayList<>();
        futures = new EnumMap<>(TaskType.class);
        taskIds = new EnumMap<>(TaskType.class);
        for (TaskType type : TaskType.values()) taskIds.put(type, new AtomicInteger(0));
    }

    public LiveData<Result> getResult() {
        return result;
    }

    public LiveData<Result> getPlayer() {
        return player;
    }

    public LiveData<Result> getSearch() {
        return search;
    }

    public LiveData<SearchState> getSearchState() {
        return searchState;
    }

    public LiveData<Result> getAction() {
        return action;
    }

    public SiteViewModel init() {
        search.setValue(null);
        searchState.setValue(SearchState.IDLE);
        result.setValue(null);
        player.setValue(null);
        action.setValue(null);
        return this;
    }

    public void homeContent() {
        execute(TaskType.RESULT, result, () -> SiteApi.homeContent(VodConfig.get().getHome()));
    }

    public void categoryContent(String key, String tid, String page, boolean filter, HashMap<String, String> extend) {
        execute(TaskType.RESULT, result, () -> SiteApi.categoryContent(key, tid, page, filter, extend));
    }

    public void action(String key, String act) {
        execute(TaskType.ACTION, action, () -> SiteApi.action(key, act));
    }

    public void detailContent(String key, String id) {
        // A list preload may already have fetched this detail; consume it so opening the video
        // needs no network round trip. Cancelling the in-flight task mirrors playerContentCached
        // so a stale response can never overwrite the preloaded one.
        Result cached = DetailCache.take(key, id);
        if (cached != null) {
            AtomicInteger taskId = Objects.requireNonNull(taskIds.get(TaskType.RESULT));
            taskId.incrementAndGet();
            ListenableFuture<?> old = futures.get(TaskType.RESULT);
            if (old != null) old.cancel(true);
            result.postValue(cached);
            return;
        }
        execute(TaskType.RESULT, result, () -> SiteApi.detailContent(key, id));
    }

    public void playerContent(String key, String flag, String id) {
        execute(TaskType.PLAYER, player, () -> SiteApi.playerContent(key, flag, id));
    }

    /**
     * Publishes a result that was preloaded ahead of time, cancelling any in-flight player task so
     * a stale spider response can never overwrite it.
     */
    public void playerContentCached(Result cached) {
        if (cached == null) return;
        AtomicInteger taskId = Objects.requireNonNull(taskIds.get(TaskType.PLAYER));
        taskId.incrementAndGet();
        ListenableFuture<?> old = futures.get(TaskType.PLAYER);
        if (old != null) old.cancel(true);
        player.postValue(cached);
    }

    public void searchContent(Site site, String keyword, boolean quick, String page) {
        execute(TaskType.RESULT, result, SearchTask.create(site, keyword, quick, page));
    }

    public void searchContent(List<Site> sites, String keyword, boolean quick) {
        int epoch = stopSearch();
        if (sites.isEmpty()) {
            searchState.setValue(SearchState.EMPTY);
            return;
        }
        searchState.setValue(SearchState.RUNNING);
        // Node 站点按数量动态限流：站点少时不必串行，站点多时最多 12 路并发。
        // 原先固定 6 路全局信号量会把 20~40 个 Node 站点切成很多轮，是搜索慢的主因之一。
        int nodeSites = 0;
        for (Site site : sites) if (isNode(site)) nodeSites++;
        NodeSearchGate nodeGate = new NodeSearchGate(Math.max(1, Math.min(NODE_SEARCH_MAX_CONCURRENCY, nodeSites)));
        SearchBatch batch = new SearchBatch(epoch, sites.size());
        sites.forEach(site -> {
            Callable<Result> task = searchTask(site, keyword, quick, nodeGate);
            FluentFuture<Result> future = FluentFuture.from(Task.largeExecutor().submit(task));
            // Node 站点允许更长的上游等待（60s），但同样要有上限，避免某个卡住的站点让整批搜索一直 RUNNING。
            long timeout = isNode(site) ? Constant.TIMEOUT_SEARCH_NODE : Constant.TIMEOUT_SEARCH;
            future = future.withTimeout(timeout, TimeUnit.MILLISECONDS, Task.scheduler());
            searchFuture.add(future);
            future.addCallback(Task.callback(
                    result -> {
                        if (searchEpoch.get() != epoch) return;
                        if (!result.getList().isEmpty()) {
                            batch.results.incrementAndGet();
                            search.postValue(result);
                        }
                        finishSearch(batch);
                    },
                    error -> {
                        if (searchEpoch.get() != epoch || error instanceof CancellationException) return;
                        if (isNode(site)) batch.nodeFailures.incrementAndGet();
                        Log.w(TAG, "site=" + site.getKey() + " stage=search type=" + error.getClass().getSimpleName());
                        finishSearch(batch);
                    }
            ), MoreExecutors.directExecutor());
        });
    }

    private Callable<Result> searchTask(Site site, String keyword, boolean quick, NodeSearchGate gate) {
        SearchTask task = SearchTask.create(site, keyword, quick);
        // A quick search skips sites that opted out; those return empty instantly and must not be
        // timed, or they would look like the fastest sites and pollute the ranking.
        boolean measured = !quick || site.isQuickSearch();
        if (!isNode(site)) return () -> runTimed(site, task, measured);
        return () -> gate.call(() -> runTimed(site, task, measured));
    }

    /** Runs one site search and records its real round-trip cost for the speed ranking. */
    private Result runTimed(Site site, SearchTask task, boolean measured) throws Exception {
        long start = SystemClock.elapsedRealtime();
        try {
            if (Thread.currentThread().isInterrupted()) throw new CancellationException();
            return task.call();
        } finally {
            long elapsed = SystemClock.elapsedRealtime() - start;
            if (measured) SiteSpeed.record(site.getKey(), elapsed);
            Log.d(TAG, "site=" + site.getKey() + " stage=search elapsedMs=" + elapsed);
        }
    }

    private void finishSearch(SearchBatch batch) {
        if (batch.remaining.decrementAndGet() != 0 || searchEpoch.get() != batch.epoch) return;
        if (batch.results.get() > 0) searchState.postValue(SearchState.HAS_RESULTS);
        else if (batch.nodeFailures.get() > 0) searchState.postValue(SearchState.FAILED);
        else searchState.postValue(SearchState.EMPTY);
    }

    private static boolean isNode(Site site) {
        return site.getApi().startsWith("node://");
    }

    private void execute(TaskType type, MutableLiveData<Result> liveData, Callable<Result> callable) {
        AtomicInteger taskId = Objects.requireNonNull(taskIds.get(type));
        int currentId = taskId.incrementAndGet();
        ListenableFuture<?> old = futures.get(type);
        if (old != null) old.cancel(true);
        FluentFuture<Result> future = FluentFuture.from(Task.executor().submit(callable)).withTimeout(Constant.TIMEOUT_VOD, TimeUnit.MILLISECONDS, Task.scheduler());
        futures.put(type, future);
        future.addCallback(Task.callback(
                result -> {
                    if (taskId.get() == currentId) liveData.postValue(result);
                },
                error -> {
                    if (taskId.get() != currentId) return;
                    if (error instanceof CancellationException) return;
                    if (error instanceof ExtractException) liveData.postValue(Result.error(error.getMessage()));
                    else liveData.postValue(Result.empty());
                    error.printStackTrace();
                }
        ), MoreExecutors.directExecutor());
    }

    public int stopSearch() {
        int epoch = searchEpoch.incrementAndGet();
        AndroidNodeSourceManager.get().cancelSearches();
        searchFuture.forEach(future -> future.cancel(true));
        searchFuture.clear();
        return epoch;
    }

    @Override
    protected void onCleared() {
        super.onCleared();
        stopSearch();
        futures.values().forEach(future -> future.cancel(true));
    }

    private enum TaskType {RESULT, PLAYER, ACTION}

    public enum SearchState {IDLE, RUNNING, HAS_RESULTS, EMPTY, FAILED}

    private static final class SearchBatch {
        private final int epoch;
        private final AtomicInteger remaining;
        private final AtomicInteger results = new AtomicInteger();
        private final AtomicInteger nodeFailures = new AtomicInteger();

        private SearchBatch(int epoch, int total) {
            this.epoch = epoch;
            this.remaining = new AtomicInteger(total);
        }
    }
}
