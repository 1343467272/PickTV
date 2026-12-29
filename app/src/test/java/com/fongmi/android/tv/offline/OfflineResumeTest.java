package com.fongmi.android.tv.offline;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

public class OfflineResumeTest {

    private static final class Fake implements OfflineNode {

        private final OfflineItem item;
        private final boolean completed;

        Fake(OfflineItem item, boolean completed) {
            this.item = item;
            this.completed = completed;
        }

        @Override public OfflineItem getItem() { return item; }
        @Override public boolean isCompleted() { return completed; }
        @Override public boolean isActive() { return false; }
        @Override public boolean isPaused() { return false; }
        @Override public boolean isFailed() { return false; }
        @Override public long getBytes() { return 0; }
        @Override public long getSizeBytes() { return 0; }
        @Override public long getTotal() { return 0; }
        @Override public int getProgress() { return completed ? 100 : 0; }
    }

    private static OfflineItem item(String episode, int number, String episodeUrl) {
        return OfflineItem.create("斗破苍穹年番", episode, number, "https://cdn.example/" + number + ".mp4",
                "video/mp4", "site_a", "line1", episodeUrl, "", null);
    }

    private static List<Fake> episodes() {
        List<Fake> items = new ArrayList<>();
        items.add(new Fake(item("第1集", 1, "https://example/ep1"), true));
        items.add(new Fake(item("第2集", 2, "https://example/ep2"), true));
        items.add(new Fake(item("第3集", 3, "https://example/ep3"), true));
        return items;
    }

    @Test
    public void picksTheEpisodeHistoryLastPlayed() {
        assertEquals("https://example/ep2",
                OfflineResume.pick(episodes(), "https://example/ep2", "第2集").getEpisodeUrl());
    }

    @Test
    public void ignoresIncompleteEpisodes() {
        List<Fake> items = new ArrayList<>();
        items.add(new Fake(item("第1集", 1, "https://example/ep1"), true));
        items.add(new Fake(item("第2集", 2, "https://example/ep2"), false));
        assertEquals("https://example/ep1",
                OfflineResume.pick(items, "https://example/ep2", "第2集").getEpisodeUrl());
    }

    @Test
    public void fallsBackToTheEpisodeLabel() {
        assertEquals("https://example/ep3",
                OfflineResume.pick(episodes(), "", "第3集").getEpisodeUrl());
    }

    @Test
    public void matchesByEpisodeNumberWhenLabelsDiffer() {
        List<Fake> items = new ArrayList<>();
        items.add(new Fake(item("1", 1, "https://example/ep1"), true));
        items.add(new Fake(item("3", 3, "https://example/ep3"), true));
        assertEquals("https://example/ep3", OfflineResume.pick(items, "", "第3集").getEpisodeUrl());
    }

    @Test
    public void startsAtTheFirstFinishedEpisodeWithoutHistory() {
        List<Fake> items = new ArrayList<>();
        items.add(new Fake(item("第1集", 1, "https://example/ep1"), false));
        items.add(new Fake(item("第2集", 2, "https://example/ep2"), true));
        assertEquals("https://example/ep2", OfflineResume.pick(items, "", "").getEpisodeUrl());
    }

    @Test
    public void nothingFinishedHasNoTarget() {
        List<Fake> items = new ArrayList<>();
        items.add(new Fake(item("第1集", 1, "https://example/ep1"), false));
        assertNull(OfflineResume.pick(items, "https://example/ep1", "第1集"));
    }

    @Test
    public void emptyListHasNoTarget() {
        assertNull(OfflineResume.pick(new ArrayList<Fake>(), "", ""));
        assertNull(OfflineResume.pick(null, "", ""));
    }
}
