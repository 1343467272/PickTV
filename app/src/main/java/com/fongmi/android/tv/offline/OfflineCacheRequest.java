package com.fongmi.android.tv.offline;

import java.util.ArrayList;
import java.util.List;

/** Everything the cache dialog needs: the show, the episode list and the current episode. */
public class OfflineCacheRequest {

    public String title = "";
    public String pic = "";
    public String siteKey = "";
    public String flag = "";
    /** Show id on the site; lets the cache picker reach episodes that are not cached yet. */
    public String vodId = "";
    public final List<OfflineEpisode> episodes = new ArrayList<>();
    /** The already-resolved current episode, when playback has started. */
    public OfflineItem current;
    /** Local {@code file://} danmaku XML currently loaded for the current episode, if any. */
    public String currentDanmakuPath;

    public int count() {
        return episodes.size();
    }
}
