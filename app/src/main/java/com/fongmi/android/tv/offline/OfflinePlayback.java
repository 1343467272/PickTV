package com.fongmi.android.tv.offline;

import android.net.Uri;

import com.fongmi.android.tv.bean.Danmaku;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.player.subtitle.LocalSubtitleScanner;

import java.io.File;
import java.util.Collections;

/** Builds the same {@link Result} the spider flow would produce, but for a downloaded item. */
public final class OfflinePlayback {

    private OfflinePlayback() {
    }

    public static Result result(OfflineItem item) {
        Result result = Result.empty();
        result.setUrl(item.getUrl());
        result.setHeader(item.getHeaders());
        result.setFormat(item.getMime());
        File danmaku = OfflineDanmakuStore.find(OfflineCache.dir(), item.getId());
        if (danmaku != null) {
            result.setDanmaku(Collections.singletonList(Danmaku.from(danmaku.getName(), Uri.fromFile(danmaku).toString())));
        }
        // Downloaded videos are plain files, so subtitles dropped next to them are discovered like
        // they are for any other local playback.
        LocalSubtitleScanner.attach(result);
        return result;
    }
}
