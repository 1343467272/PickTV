package com.fongmi.android.tv.offline;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;

import androidx.annotation.Nullable;

import com.fongmi.android.tv.App;

/**
 * Launches the (flavor specific) player with a downloaded item.
 *
 * <p>The player activity lives in the {@code mobile}/{@code leanback} source sets while the offline
 * library lives in {@code main}, so it is addressed by name and the item is passed as JSON. Each
 * flavor's {@code VideoActivity} recognises {@link #EXTRA_OFFLINE} and starts playback directly
 * from the cache instead of resolving through a spider.</p>
 */
public final class OfflineIntents {

    public static final String EXTRA_OFFLINE = "picktv_offline";
    public static final String EXTRA_ITEM = "picktv_offline_item";
    /** Synthetic episode URL scheme; {@link #resolve(String)} maps it back to the download. */
    public static final String SCHEME = "offline://";
    /** Synthetic flag name of the offline episode list. */
    public static final String FLAG = "offline";

    private static final String VIDEO_ACTIVITY = "com.fongmi.android.tv.ui.activity.VideoActivity";

    private OfflineIntents() {
    }

    public static void start(Context context, OfflineItem item) {
        if (item == null) return;
        Intent intent = new Intent();
        intent.setClassName(context.getPackageName(), VIDEO_ACTIVITY);
        intent.putExtra(EXTRA_OFFLINE, true);
        intent.putExtra(EXTRA_ITEM, App.gson().toJson(item));
        // The player's normal bookkeeping (history key, title, artwork) reads these extras.
        intent.putExtra("key", item.getSite());
        intent.putExtra("id", "offline:" + item.getId());
        intent.putExtra("name", item.getTitle());
        intent.putExtra("pic", item.getPic());
        if (!(context instanceof Activity)) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        context.startActivity(intent);
    }

    public static boolean isOffline(Intent intent) {
        return intent != null && intent.getBooleanExtra(EXTRA_OFFLINE, false);
    }

    @Nullable
    public static OfflineItem item(Intent intent) {
        if (intent == null) return null;
        return OfflineItem.fromJson(App.gson(), intent.getStringExtra(EXTRA_ITEM));
    }

    /** Marker URL carried by the synthetic episode list, so the player can spot an offline episode. */
    public static String episodeUrl(OfflineItem item) {
        return SCHEME + item.getId();
    }

    public static boolean isOfflineUrl(String url) {
        return url != null && url.startsWith(SCHEME);
    }

    /** Resolves a synthetic episode URL back to its download, or null for a normal URL. */
    @Nullable
    public static OfflineItem resolve(String url) {
        if (!isOfflineUrl(url)) return null;
        return OfflineDownloader.get().find(url.substring(SCHEME.length()));
    }
}
