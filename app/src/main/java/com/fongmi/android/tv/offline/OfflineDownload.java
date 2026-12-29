package com.fongmi.android.tv.offline;

import androidx.media3.exoplayer.offline.Download;

import com.google.gson.Gson;

/** A media3 {@link Download} paired with its decoded {@link OfflineItem} metadata. */
public final class OfflineDownload implements OfflineNode {

    private final Download download;
    private final OfflineItem item;

    private OfflineDownload(Download download, OfflineItem item) {
        this.download = download;
        this.item = item;
    }

    public static OfflineDownload from(Gson gson, Download download) {
        if (download == null) return null;
        OfflineItem item = OfflineItem.fromBytes(gson, download.request.data);
        if (item == null) return null;
        return new OfflineDownload(download, item);
    }

    public OfflineItem getItem() { return item; }
    public Download getDownload() { return download; }
    public int getState() { return download.state; }

    public boolean isCompleted() { return download.state == Download.STATE_COMPLETED; }

    public boolean isActive() {
        return download.state == Download.STATE_DOWNLOADING
                || download.state == Download.STATE_QUEUED
                || download.state == Download.STATE_RESTARTING;
    }

    public boolean isPaused() { return download.state == Download.STATE_STOPPED; }
    public boolean isFailed() { return download.state == Download.STATE_FAILED; }

    public long getBytes() { return Math.max(0, download.getBytesDownloaded()); }

    /**
     * Full size of the download. media3 often reports neither a content length nor downloaded
     * bytes for HLS, so fall back to the size recorded in the offline cache for the request URI.
     */
    public long getSizeBytes() {
        long total = download.contentLength;
        if (total > 0) return total;
        long bytes = getBytes();
        if (bytes > 0) return bytes;
        return OfflineCache.cachedSize(download.request.uri == null ? null : download.request.uri.toString());
    }

    public long getTotal() { return download.contentLength; }

    public int getProgress() {
        float percent = download.getPercentDownloaded();
        if (percent < 0) return 0;
        return Math.min(100, Math.round(percent));
    }
}
