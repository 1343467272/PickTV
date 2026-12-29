package com.fongmi.android.tv.offline;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.api.SiteApi;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.player.PlayerManager;
import com.fongmi.android.tv.player.Source;
import com.fongmi.android.tv.utils.Task;

import java.util.ArrayList;
import java.util.List;

/**
 * Resolves episodes to their playable URL and queues them for offline download.
 *
 * <p>Resolution reuses {@link SiteApi#playerContent}, exactly like the next-episode preloader, so a
 * cached episode is the same stream playback would have fetched. Extractors that hold exclusive
 * state (thunder/tvbus/p2p/...) are skipped, matching the preloader's rule.</p>
 */
public final class OfflineEnqueuer {

    public interface Callback {
        void onDone(int queued, int skipped);
    }

    private OfflineEnqueuer() {
    }

    /** Snapshots the currently playing episode, or null when it cannot be cached. */
    public static OfflineItem buildCurrent(PlayerManager player, String title, String pic, String siteKey,
                                           String flag, String episodeName, int number, String episodeUrl, String danmakuPath) {
        if (player == null || player.isEmpty()) return null;
        // DRM content would need persisted licences to play offline; skip it rather than
        // creating a download that can never be opened.
        if (player.getDrm() != null) return null;
        String url = player.getUrl();
        if (url == null || !url.startsWith("http")) return null;
        return OfflineItem.create(title, episodeName, number, url, player.getFormat(), siteKey, flag, episodeUrl, pic, player.getHeaders());
    }

    /** Queues the current episode (already resolved) plus its loaded danmaku. */
    public static void enqueueCurrent(OfflineCacheRequest request, String danmakuPath, Callback callback) {
        OfflineItem item = request.current;
        if (item == null) {
            if (callback != null) callback.onDone(0, 1);
            return;
        }
        Task.execute(() -> {
            item.setVodId(request.vodId);
            String mime = OfflineMediaProbe.inferMime(item.getUrl(), item.getMime());
            if (mime != null && !mime.isEmpty()) item.setMime(mime);
            OfflineDownloader.get().enqueue(item);
            if (danmakuPath != null && !danmakuPath.isEmpty()) {
                OfflineDanmakuFetcher.saveLocal(item.getId(), danmakuPath);
            } else {
                OfflineDanmakuFetcher.fetch(item.getId(), item.getTitle(), item.getEpisode(), item.getUrl(), null);
            }
        });
        if (callback != null) callback.onDone(1, 0);
    }

    /** Resolves and queues the given 1-based episode indices. */
    public static void enqueueRange(OfflineCacheRequest request, int[] range, Callback callback) {
        Task.execute(() -> {
            // The picker may run long after the source config was switched; make sure the site is
            // resolvable before handing the episodes to the spider / HTTP player path.
            OfflineSourceResolver.ensure(request.siteKey);
            List<OfflineItem> queued = new ArrayList<>();
            int skipped = 0;
            for (int index : range) {
                if (index < 1 || index > request.episodes.size()) {
                    skipped++;
                    continue;
                }
                OfflineEpisode episode = request.episodes.get(index - 1);
                try {
                    Result result = SiteApi.playerContent(request.siteKey, request.flag, episode.getUrl());
                    String url = result == null ? null : result.getRealUrl();
                    if (result != null && result.getDrm() != null) {
                        skipped++;
                        continue;
                    }
                    if (url == null || !url.startsWith("http") || Source.get().isExtractorUrl(url)) {
                        skipped++;
                        continue;
                    }
                    // Proxy/short URLs carry no extension, so HLS must be probed or the downloader
                    // would fetch only the playlist.
                    String mime = OfflineMediaProbe.inferMime(url, result.getFormat());
                    OfflineItem item = OfflineItem.create(request.title, episode.getName(), index, url, mime,
                            request.siteKey, request.flag, episode.getUrl(), request.pic, result.getHeader());
                    item.setVodId(request.vodId);
                    OfflineDownloader.get().enqueue(item);
                    queued.add(item);
                } catch (Throwable t) {
                    skipped++;
                }
            }
            int total = queued.size();
            int miss = skipped;
            fetchSequentially(queued, 0, () -> App.post(() -> {
                if (callback != null) callback.onDone(total, miss);
            }));
        });
    }

    /** Danmaku searches cancel one another, so they run strictly one after another. */
    private static void fetchSequentially(List<OfflineItem> items, int index, Runnable done) {
        if (index >= items.size()) {
            done.run();
            return;
        }
        OfflineItem item = items.get(index);
        OfflineDanmakuFetcher.fetch(item.getId(), item.getTitle(), item.getEpisode(), item.getUrl(),
                () -> fetchSequentially(items, index + 1, done));
    }
}
