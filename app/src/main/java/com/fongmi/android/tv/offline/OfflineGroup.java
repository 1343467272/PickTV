package com.fongmi.android.tv.offline;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One show in the offline library: every cached episode of the same site + title is grouped behind
 * a single entry, so the library lists shows instead of a flat pile of episodes.
 */
public final class OfflineGroup<T extends OfflineNode> {

    private static final Comparator<OfflineNode> EPISODE_ORDER = (a, b) -> {
        int first = a.getItem().getNumber();
        int second = b.getItem().getNumber();
        if (first < 0 || second < 0) return 0;
        return Integer.compare(first, second);
    };

    private final String key;
    private final String title;
    private final String pic;
    private final String site;
    private final List<T> entries;

    private OfflineGroup(String key, List<T> entries) {
        this.key = key;
        this.entries = entries;
        OfflineItem first = entries.get(0).getItem();
        this.title = first.getTitle().isEmpty() ? first.getDisplayName() : first.getTitle();
        this.pic = first.getPic();
        this.site = first.getSite();
    }

    /**
     * Stable identity of a show: the title with whitespace removed and case folded, so the same
     * show cached from different sources (or with cosmetic spacing) still ends up in one entry.
     */
    public static String key(OfflineItem item) {
        if (item == null) return "";
        String title = item.getTitle().isEmpty() ? item.getDisplayName() : item.getTitle();
        return title.replaceAll("\\s+", "").toLowerCase(java.util.Locale.ROOT);
    }

    /** Groups the flat download list into shows, newest show first, episodes ordered by number. */
    public static <T extends OfflineNode> List<OfflineGroup<T>> group(List<T> nodes) {
        Map<String, List<T>> buckets = new LinkedHashMap<>();
        if (nodes != null) {
            for (T node : nodes) {
                if (node == null || node.getItem() == null) continue;
                buckets.computeIfAbsent(key(node.getItem()), ignored -> new ArrayList<>()).add(node);
            }
        }
        List<OfflineGroup<T>> groups = new ArrayList<>(buckets.size());
        for (Map.Entry<String, List<T>> bucket : buckets.entrySet()) {
            List<T> list = bucket.getValue();
            list.sort(EPISODE_ORDER);
            groups.add(new OfflineGroup<>(bucket.getKey(), list));
        }
        groups.sort((a, b) -> Long.compare(b.getSortTime(), a.getSortTime()));
        return groups;
    }

    public String getKey() { return key; }
    public String getTitle() { return title; }
    public String getPic() { return pic; }
    public String getSite() { return site; }
    public List<T> getEntries() { return entries; }
    public int getCount() { return entries.size(); }

    public int getCompletedCount() {
        int count = 0;
        for (T entry : entries) if (entry.isCompleted()) count++;
        return count;
    }

    public long getTotalBytes() {
        long bytes = 0;
        for (T entry : entries) bytes += entry.getSizeBytes();
        return bytes;
    }

    /** Newest episode time, used to order the show list. */
    public long getSortTime() {
        long time = 0;
        for (T entry : entries) time = Math.max(time, entry.getItem().getCreatedAt());
        return time;
    }

    public boolean isActive() {
        for (T entry : entries) if (entry.isActive()) return true;
        return false;
    }

    public boolean isPaused() {
        boolean paused = false;
        for (T entry : entries) {
            if (entry.isActive()) return false;
            if (entry.isPaused()) paused = true;
        }
        return paused;
    }

    public boolean isAllCompleted() {
        return !entries.isEmpty() && getCompletedCount() == entries.size();
    }

    /** Aggregate progress, weighted by known content length when the downloader reports it. */
    public int getProgress() {
        long bytes = 0;
        long total = 0;
        int sum = 0;
        for (T entry : entries) {
            // A completed HLS download reports 0 downloaded bytes; count its full size instead.
            bytes += entry.isCompleted() ? entry.getSizeBytes() : entry.getBytes();
            total += entry.getSizeBytes();
            sum += entry.getProgress();
        }
        if (total > 0) return (int) Math.min(100, bytes * 100 / total);
        return entries.isEmpty() ? 0 : sum / entries.size();
    }
}
