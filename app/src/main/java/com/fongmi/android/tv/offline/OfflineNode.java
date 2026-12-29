package com.fongmi.android.tv.offline;

/**
 * Minimal view of one cached episode that the library grouping needs.
 *
 * <p>{@link OfflineDownload} is the production implementation (it also carries the media3
 * {@code Download}); keeping the grouping logic behind this interface lets {@link OfflineGroup} be
 * unit tested without constructing media3 download objects.</p>
 */
public interface OfflineNode {

    OfflineItem getItem();

    boolean isCompleted();

    boolean isActive();

    boolean isPaused();

    boolean isFailed();

    long getBytes();

    /** Full size: media3 reports 0 downloaded bytes for a completed HLS download. */
    long getSizeBytes();

    long getTotal();

    int getProgress();
}
