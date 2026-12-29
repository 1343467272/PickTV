package com.fongmi.android.tv.offline;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

public class OfflineGroupTest {

    private static final class Fake implements OfflineNode {

        private final OfflineItem item;
        private final boolean completed;
        private final boolean active;
        private final boolean paused;
        private final long bytes;
        private final long total;
        private final int progress;

        Fake(OfflineItem item, boolean completed, boolean active, boolean paused, long bytes, long total, int progress) {
            this.item = item;
            this.completed = completed;
            this.active = active;
            this.paused = paused;
            this.bytes = bytes;
            this.total = total;
            this.progress = progress;
        }

        @Override public OfflineItem getItem() { return item; }
        @Override public boolean isCompleted() { return completed; }
        @Override public boolean isActive() { return active; }
        @Override public boolean isPaused() { return paused; }
        @Override public boolean isFailed() { return false; }
        @Override public long getBytes() { return bytes; }
        @Override public long getSizeBytes() { return total > 0 ? total : bytes; }
        @Override public long getTotal() { return total; }
        @Override public int getProgress() { return progress; }
    }

    private static OfflineItem item(String title, String site, String episode, int number) {
        return OfflineItem.create(title, episode, number, "https://cdn.example/" + number + ".mp4", null, site, "line1", "https://example/ep" + number, "", null);
    }

    @Test
    public void groupsEpisodesOfTheSameShow() {
        List<Fake> nodes = new ArrayList<>();
        nodes.add(new Fake(item("庆余年", "siteA", "第2集", 2), false, true, false, 10, 100, 10));
        nodes.add(new Fake(item("庆余年", "siteA", "第1集", 1), true, false, false, 100, 100, 100));

        List<OfflineGroup<Fake>> groups = OfflineGroup.group(nodes);

        assertEquals(1, groups.size());
        assertEquals(2, groups.get(0).getCount());
        assertEquals(1, groups.get(0).getCompletedCount());
        assertEquals(200, groups.get(0).getTotalBytes());
        assertEquals(55, groups.get(0).getProgress());
        assertEquals("庆余年", groups.get(0).getTitle());
    }

    @Test
    public void ordersEpisodesByNumber() {
        List<Fake> nodes = new ArrayList<>();
        nodes.add(new Fake(item("剧", "s", "第3集", 3), false, false, false, 0, 0, 0));
        nodes.add(new Fake(item("剧", "s", "第1集", 1), false, false, false, 0, 0, 0));
        nodes.add(new Fake(item("剧", "s", "第2集", 2), false, false, false, 0, 0, 0));

        List<OfflineGroup<Fake>> groups = OfflineGroup.group(nodes);

        assertEquals("第1集", groups.get(0).getEntries().get(0).getItem().getEpisode());
        assertEquals("第2集", groups.get(0).getEntries().get(1).getItem().getEpisode());
        assertEquals("第3集", groups.get(0).getEntries().get(2).getItem().getEpisode());
    }

    @Test
    public void groupsSameTitleAcrossSites() {
        List<Fake> nodes = new ArrayList<>();
        nodes.add(new Fake(item("A", "siteA", "第1集", 1), false, false, false, 0, 0, 0));
        nodes.add(new Fake(item("B", "siteA", "第1集", 1), false, false, false, 0, 0, 0));
        nodes.add(new Fake(item("A", "siteB", "第9集", 9), false, false, false, 0, 0, 0));

        assertEquals(2, OfflineGroup.group(nodes).size());
    }

    @Test
    public void activeAndPausedSummaries() {
        List<Fake> active = new ArrayList<>();
        active.add(new Fake(item("剧", "s", "第1集", 1), false, true, false, 0, 0, 0));
        active.add(new Fake(item("剧", "s", "第2集", 2), false, false, true, 0, 0, 0));
        assertTrue(OfflineGroup.group(active).get(0).isActive());
        assertFalse(OfflineGroup.group(active).get(0).isPaused());

        List<Fake> paused = new ArrayList<>();
        paused.add(new Fake(item("剧", "s", "第1集", 1), false, false, true, 0, 0, 0));
        paused.add(new Fake(item("剧", "s", "第2集", 2), true, false, false, 0, 0, 0));
        assertFalse(OfflineGroup.group(paused).get(0).isActive());
        assertTrue(OfflineGroup.group(paused).get(0).isPaused());
    }

    @Test
    public void allCompletedOnlyWhenEveryEpisodeIsDone() {
        List<Fake> partial = new ArrayList<>();
        partial.add(new Fake(item("剧", "s", "第1集", 1), true, false, false, 0, 0, 0));
        partial.add(new Fake(item("剧", "s", "第2集", 2), false, false, false, 0, 0, 0));
        assertFalse(OfflineGroup.group(partial).get(0).isAllCompleted());

        List<Fake> complete = new ArrayList<>();
        complete.add(new Fake(item("剧", "s", "第1集", 1), true, false, false, 0, 0, 0));
        complete.add(new Fake(item("剧", "s", "第2集", 2), true, false, false, 0, 0, 0));
        assertTrue(OfflineGroup.group(complete).get(0).isAllCompleted());
    }

    @Test
    public void fallsBackToDisplayNameWhenTitleMissing() {
        List<Fake> nodes = new ArrayList<>();
        nodes.add(new Fake(item("", "s", "第5集", 5), false, false, false, 0, 0, 0));
        assertEquals("第5集", OfflineGroup.group(nodes).get(0).getTitle());
    }

    @Test
    public void keyUsesNormalizedTitle() {
        // Same title across sources, with cosmetic spacing, must share a key.
        assertTrue(OfflineGroup.key(item("A", "s1", "第1集", 1)).equals(OfflineGroup.key(item(" A ", "s2", "第9集", 9))));
        assertFalse(OfflineGroup.key(item("A", "s1", "第1集", 1)).equals(OfflineGroup.key(item("B", "s1", "第1集", 1))));
    }
}
