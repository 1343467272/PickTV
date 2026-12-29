package com.fongmi.android.tv.offline;

import androidx.media3.common.C;

import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Episode;
import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.db.AppDatabase;
import com.fongmi.android.tv.utils.Task;

/**
 * Keeps watch history clean for offline playback.
 *
 * <p>Offline playback must not write the synthetic {@code offline:<downloadId>} as the show id or
 * {@code offline://...} as the episode url: replaying such an entry through the normal flow asks
 * the site for a non-existent show, which never resolves a play url. These helpers read and write
 * the real site key / show id / episode url instead, so offline playback shares the same resume
 * position the normal flow uses.</p>
 */
public final class OfflineHistory {

    private OfflineHistory() {
    }

    /**
     * Adopts the real history key and stable metadata (title, artwork, line, episode url) for the
     * current offline item, without touching the recorded episode label. The label must survive so
     * {@link #applyEpisode} can tell whether the user resumed the same episode or picked another.
     */
    public static void adopt(History history, OfflineItem item, String vodId) {
        if (history == null || item == null) return;
        String realKey = key(item, vodId);
        if (!realKey.isEmpty()) {
            String oldKey = history.getKey();
            if (!realKey.equals(oldKey)) {
                history.setKey(realKey);
                // Remove any persisted synthetic row; DB work stays off the main thread.
                if (oldKey != null && oldKey.contains("offline:")) {
                    int cid = VodConfig.getCid();
                    Task.execute(() -> AppDatabase.get().getHistoryDao().delete(cid, oldKey));
                }
            }
        }
        if (!item.getTitle().isEmpty()) history.setVodName(item.getTitle());
        if (!item.getPic().isEmpty()) history.setVodPic(item.getPic());
        // Keep a real key free of the synthetic flag: the startup cleanup deletes rows whose flag
        // is "offline", which would wipe the very row resume depends on.
        if (!item.getFlag().isEmpty()) history.setVodFlag(item.getFlag());
        else if (history.getVodFlag() == null || history.getVodFlag().isEmpty()) history.setVodFlag(OfflineIntents.FLAG);
        if (!item.getEpisodeUrl().isEmpty()) history.setEpisodeUrl(item.getEpisodeUrl());
    }

    /**
     * Real history key for an offline item using the active config id.
     *
     * <p>Returns "" while the id is missing or still the synthetic {@code offline:} marker, so
     * callers know to fall back to the synthetic key the player was launched with.</p>
     */
    public static String key(OfflineItem item, String vodId) {
        return key(item, vodId, VodConfig.getCid());
    }

    /** Pure key builder; split from {@link #key(OfflineItem, String)} so it is unit-testable. */
    public static String key(OfflineItem item, String vodId, int cid) {
        if (item == null || vodId == null || vodId.isEmpty() || vodId.startsWith("offline:")) return "";
        return item.getSite() + AppDatabase.SYMBOL + vodId + AppDatabase.SYMBOL + cid;
    }

    /**
     * Loads the history row resume must use for an offline item.
     *
     * <p>The player is launched with a synthetic {@code offline:<downloadId>} id, so the key it
     * derives itself never matches the row normal playback wrote under the real site/show id.
     * Preferring that real row is what restores the last position and episode; the synthetic key and
     * finally a fresh row are fallbacks for downloads whose show id cannot be resolved.</p>
     */
    public static History load(OfflineItem item, String vodId, String fallbackKey) {
        int cid = VodConfig.getCid();
        String realKey = key(item, vodId, cid);
        History history = realKey.isEmpty() ? null : History.find(realKey);
        if (history == null && fallbackKey != null && !fallbackKey.isEmpty()) history = History.find(fallbackKey);
        if (history != null) return history;
        History created = new History();
        created.setKey(realKey.isEmpty() ? fallbackKey : realKey);
        created.setCid(cid);
        return created;
    }

    /**
     * Resets the resume position when the episode changes, matching the normal flow, and only then
     * overwrites the recorded episode label with the one now playing.
     *
     * <p>It compares against the label loaded by {@link #load}; {@link #adopt} deliberately leaves
     * that label alone, so picking a different download of the same show starts at the beginning
     * instead of reusing the previous episode's position.</p>
     */
    public static void applyEpisode(History history, OfflineItem item, Episode episode) {
        if (history == null || item == null) return;
        if (episode != null) {
            history.setPosition(episode.matchesName(history.getEpisode()) ? history.getPosition() : C.TIME_UNSET);
        }
        adopt(history, item, null);
        String label = episode == null ? item.getEpisode() : episode.getName();
        if (label != null && !label.isEmpty()) history.setVodRemarks(label);
    }
}
