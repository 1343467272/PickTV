package com.fongmi.android.tv.offline;

import android.net.Uri;

import androidx.annotation.Nullable;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.service.OfflineDownloadService;
import com.fongmi.android.tv.utils.Task;
import com.google.gson.Gson;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import androidx.media3.exoplayer.offline.Download;
import androidx.media3.exoplayer.offline.DownloadCursor;
import androidx.media3.exoplayer.offline.DownloadManager;
import androidx.media3.exoplayer.offline.DownloadRequest;

/**
 * Facade over media3's {@code DownloadManager} for user-requested offline caching.
 *
 * <p>Enqueuing registers the item's headers in {@link OfflineHeaderStore} and sends the request
 * through {@link OfflineDownloadService} so the transfer survives the UI. Everything the offline
 * library renders comes back through {@link #list()} by decoding each download's metadata.</p>
 *
 * <p>Must be constructed on a thread with a Looper (the {@code DownloadManager} requires it);
 * {@code App.onCreate} warms it up on the main thread.</p>
 */
public final class OfflineDownloader {

    public interface Listener {
        void onOfflineChanged();
    }

    public static final int STOP_REASON_PAUSED = 1;

    private static volatile OfflineDownloader instance;

    private final DownloadManager manager;
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();

    private OfflineDownloader() {
        this.manager = new DownloadManager(App.get(), OfflineCache.database(), OfflineCache.get(), new OfflineUpstreamFactory(), Task.executor());
        this.manager.addListener(new DownloadManager.Listener() {
            @Override
            public void onInitialized(DownloadManager downloadManager) {
                rehydrateHeaders();
                notifyListeners();
            }

            @Override
            public void onDownloadChanged(DownloadManager downloadManager, Download download, @Nullable Exception e) {
                notifyListeners();
            }

            @Override
            public void onDownloadRemoved(DownloadManager downloadManager, Download download) {
                notifyListeners();
            }

            @Override
            public void onIdle(DownloadManager downloadManager) {
                notifyListeners();
            }
        });
    }

    public static OfflineDownloader get() {
        if (instance == null) {
            synchronized (OfflineDownloader.class) {
                if (instance == null) instance = new OfflineDownloader();
            }
        }
        return instance;
    }

    /** Constructs the manager eagerly on the main thread so download callbacks are dispatched. */
    public static void warmUp() {
        get();
    }

    public DownloadManager manager() {
        return manager;
    }

    public void addListener(Listener listener) {
        if (listener != null && !listeners.contains(listener)) listeners.add(listener);
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    /** Registers the item and hands it to the download service. */
    public void enqueue(OfflineItem item) {
        if (item == null || !item.isDownloadable()) return;
        OfflineHeaderStore.put(item.getUrl(), item.getHeaders());
        DownloadRequest request = new DownloadRequest.Builder(item.getId(), Uri.parse(item.getUrl()))
                .setMimeType(item.getMime())
                .setData(item.toBytes(App.gson()))
                .build();
        OfflineDownloadService.sendAdd(App.get(), request);
    }

    public void pause(String id) {
        manager.setStopReason(id, STOP_REASON_PAUSED);
    }

    public void resume(String id) {
        manager.setStopReason(id, Download.STOP_REASON_NONE);
    }

    public void remove(String id) {
        manager.removeDownload(id);
        //noinspection ResultOfMethodCallIgnored
        OfflineDanmakuStore.delete(OfflineCache.dir(), id);
        notifyListeners();
    }

    public void removeAll() {
        for (OfflineDownload download : list()) {
            //noinspection ResultOfMethodCallIgnored
            OfflineDanmakuStore.delete(OfflineCache.dir(), download.getItem().getId());
        }
        manager.removeAllDownloads();
        notifyListeners();
    }

    public void pauseAll() {
        for (OfflineDownload download : list()) if (download.isActive()) pause(download.getItem().getId());
    }

    public void resumeAll() {
        for (OfflineDownload download : list()) if (download.isPaused()) resume(download.getItem().getId());
    }

    @Nullable
    public OfflineDownload get(String id) {
        if (id == null || id.isEmpty()) return null;
        try {
            return OfflineDownload.from(App.gson(), manager.getDownloadIndex().getDownload(id));
        } catch (Exception e) {
            return null;
        }
    }

    @Nullable
    public OfflineItem find(String id) {
        OfflineDownload download = get(id);
        return download == null ? null : download.getItem();
    }

    /** All downloads (any state), newest first. */
    public List<OfflineDownload> list() {
        List<OfflineDownload> result = new ArrayList<>();
        Gson gson = App.gson();
        try (DownloadCursor cursor = manager.getDownloadIndex().getDownloads()) {
            for (cursor.moveToFirst(); !cursor.isAfterLast(); cursor.moveToNext()) {
                OfflineDownload download = OfflineDownload.from(gson, cursor.getDownload());
                if (download != null) result.add(download);
            }
        } catch (Exception ignored) {
            // 索引不可用时视为没有下载，不影响播放。
        }
        result.sort((a, b) -> Long.compare(b.getItem().getCreatedAt(), a.getItem().getCreatedAt()));
        return result;
    }

    /** Whether the given media URL is already fully downloaded. */
    public boolean isDownloaded(String url) {
        if (url == null || url.isEmpty()) return false;
        for (OfflineDownload download : list()) {
            if (download.isCompleted() && url.equals(download.getItem().getUrl())) return true;
        }
        return false;
    }

    public long sizeBytes() {
        return OfflineCache.get().getCacheSpace();
    }

    private void rehydrateHeaders() {
        Gson gson = App.gson();
        try (DownloadCursor cursor = manager.getDownloadIndex().getDownloads()) {
            for (cursor.moveToFirst(); !cursor.isAfterLast(); cursor.moveToNext()) {
                OfflineItem item = OfflineItem.fromBytes(gson, cursor.getDownload().request.data);
                if (item != null) OfflineHeaderStore.put(item.getUrl(), item.getHeaders());
            }
        } catch (Exception ignored) {
            // 头部信息丢失只影响需鉴权的下载，索引仍然可用。
        }
    }

    private void notifyListeners() {
        App.post(() -> {
            for (Listener listener : listeners) listener.onOfflineChanged();
        });
    }
}
