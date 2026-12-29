package com.fongmi.android.tv.offline;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.db.AppDatabase;
import com.fongmi.android.tv.utils.Task;

import java.util.List;

/**
 * Removes watch-history entries polluted by earlier offline playback, whose key contains the
 * synthetic {@code offline:<downloadId>} id. Such an entry hangs the normal flow because the site
 * cannot resolve it. Runs once at startup.
 */
public final class OfflineHistoryCleanup {

    private static volatile boolean done;

    private OfflineHistoryCleanup() {
    }

    public static void schedule() {
        if (done) return;
        done = true;
        Task.execute(OfflineHistoryCleanup::prune);
    }

    /** Deletes polluted history rows; returns how many were removed. */
    public static int prune() {
        try {
            List<History> items = AppDatabase.get().getHistoryDao().findAll();
            int removed = 0;
            for (History item : items) {
                if (item == null || item.getKey() == null) continue;
                boolean polluted = item.getKey().contains("offline:") || OfflineIntents.FLAG.equals(item.getVodFlag());
                if (polluted) {
                    AppDatabase.get().getHistoryDao().delete(VodConfig.getCid(), item.getKey());
                    removed++;
                }
            }
            return removed;
        } catch (Throwable e) {
            return 0;
        }
    }
}
