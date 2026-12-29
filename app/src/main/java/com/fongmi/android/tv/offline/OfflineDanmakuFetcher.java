package com.fongmi.android.tv.offline;

import android.net.Uri;

import androidx.annotation.Nullable;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.api.DanmakuApi;
import com.fongmi.android.tv.bean.Danmaku;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

/**
 * Persists an episode's danmaku XML beside its download so it can be rendered offline.
 *
 * <p>The normal danmaku chain already materialises comments into a local XML
 * ({@code DanmakuPipeline.dir()}); this class copies that file (or, for an episode that has never
 * been played, runs the same chain once) into {@link OfflineDanmakuStore} keyed by download id.</p>
 */
public final class OfflineDanmakuFetcher {

    private static final int MAX_BYTES = 16 * 1024 * 1024;

    private OfflineDanmakuFetcher() {
    }

    /** Saves an already-materialised local XML (the one the player is currently rendering). */
    public static boolean saveLocal(String id, String url) {
        if (id == null || id.isEmpty() || url == null || url.isEmpty()) return false;
        if (!url.startsWith("file:") && !url.startsWith("content:")) return false;
        try {
            byte[] bytes = read(url);
            if (bytes == null) return false;
            OfflineDanmakuStore.save(OfflineCache.dir(), id, bytes);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Best-effort: runs the danmaku chain for the episode and stores the first local XML it
     * produces. {@code done} always runs so a sequential caller can continue.
     */
    public static void fetch(String id, String title, String episode, String mediaUrl, Runnable done) {
        if (id == null || id.isEmpty() || title == null || title.isEmpty()) {
            if (done != null) done.run();
            return;
        }
        DanmakuApi.search(title, episode, mediaUrl, items -> {
            try {
                for (Danmaku item : items) {
                    if (item != null && saveLocal(id, item.getUrl())) break;
                }
            } finally {
                if (done != null) done.run();
            }
        }, error -> {
            if (done != null) done.run();
        });
    }

    @Nullable
    private static byte[] read(String url) throws Exception {
        InputStream input = App.get().getContentResolver().openInputStream(Uri.parse(url));
        if (input == null) return null;
        try (InputStream stream = input; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[16384];
            int total = 0;
            int read;
            while ((read = stream.read(buffer)) != -1) {
                total += read;
                if (total > MAX_BYTES) return null;
                output.write(buffer, 0, read);
            }
            return output.toByteArray();
        }
    }
}
