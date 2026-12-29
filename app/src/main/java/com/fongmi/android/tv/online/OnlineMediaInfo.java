package com.fongmi.android.tv.online;

import com.fongmi.android.tv.bean.Episode;

import java.util.ArrayList;
import java.util.List;

/** Detail metadata for one external link; {@code episodes} is what the player lists. */
public final class OnlineMediaInfo {

    public String title = "";
    public String author = "";
    public String cover = "";
    public String desc = "";
    public String playFrom = "";
    public final List<Episode> episodes = new ArrayList<>();
}
