package com.fongmi.android.tv.offline;

import androidx.annotation.Nullable;

import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Episode;
import com.fongmi.android.tv.bean.History;

import java.util.List;

/**
 * Resolves the "继续播放" action of one show in the offline library.
 *
 * <p>A library row groups cached episodes, not history, so the target episode comes from the
 * show's watch history — the same real site/show key offline playback writes through
 * {@link OfflineHistory}. The player restores the recorded position itself once it is launched
 * with that episode, so this class only has to pick the episode. A show that was downloaded but
 * never played has no history and continues at its first finished episode.</p>
 */
public final class OfflineResume {

    private OfflineResume() {
    }

    /**
     * The show's watch history row: looked up by the real key of any cached episode and, for
     * downloads that predate the stored show id, by the show's title (newest row wins).
     */
    @Nullable
    public static History history(List<OfflineItem> episodes, String title) {
        int cid = VodConfig.getCid();
        if (episodes != null) {
            for (OfflineItem item : episodes) {
                if (item == null) continue;
                String key = OfflineHistory.key(item, item.getVodId(), cid);
                if (key.isEmpty()) continue;
                History found = History.find(key);
                if (found != null) return found;
            }
        }
        if (title == null || title.isEmpty()) return null;
        return newest(History.findByName(title));
    }

    /**
     * Picks the episode "继续播放" plays: the one history last watched, otherwise the first
     * finished episode. Only completed downloads are served — an episode history points at that
     * is still downloading is skipped, matching the episode list, which disables play until the
     * download is done.
     */
    @Nullable
    public static <T extends OfflineNode> OfflineItem pick(List<T> entries, String episodeUrl, String episodeLabel) {
        if (entries == null || entries.isEmpty()) return null;
        OfflineItem target = byEpisodeUrl(entries, episodeUrl);
        if (target == null) target = byLabel(entries, episodeLabel);
        return target == null ? firstCompleted(entries) : target;
    }

    @Nullable
    private static <T extends OfflineNode> OfflineItem byEpisodeUrl(List<T> entries, String url) {
        if (url == null || url.isEmpty()) return null;
        for (T entry : entries) {
            if (entry == null || entry.getItem() == null) continue;
            if (entry.isCompleted() && url.equals(entry.getItem().getEpisodeUrl())) return entry.getItem();
        }
        return null;
    }

    @Nullable
    private static <T extends OfflineNode> OfflineItem byLabel(List<T> entries, String label) {
        if (label == null || label.isEmpty()) return null;
        Episode wanted = Episode.create(label, "");
        OfflineItem numbered = null;
        for (T entry : entries) {
            if (entry == null || entry.getItem() == null || !entry.isCompleted()) continue;
            OfflineItem item = entry.getItem();
            if (wanted.matchesName(Episode.create(item.getEpisode(), ""))) return item;
            // A history label ("第3集") and a download label ("3") may only share their number.
            if (numbered == null && wanted.getNumber() >= 0 && wanted.getNumber() == item.getNumber()) numbered = item;
        }
        return numbered;
    }

    @Nullable
    private static <T extends OfflineNode> OfflineItem firstCompleted(List<T> entries) {
        for (T entry : entries) {
            if (entry != null && entry.getItem() != null && entry.isCompleted()) return entry.getItem();
        }
        return null;
    }

    @Nullable
    private static History newest(List<History> items) {
        History newest = null;
        for (History item : items) {
            if (item == null) continue;
            if (newest == null || item.getCreateTime() > newest.getCreateTime()) newest = item;
        }
        return newest;
    }
}
