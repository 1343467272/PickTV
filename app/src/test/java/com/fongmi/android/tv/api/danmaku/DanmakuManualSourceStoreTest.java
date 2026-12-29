package com.fongmi.android.tv.api.danmaku;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.fongmi.android.tv.bean.Danmaku;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.List;

public class DanmakuManualSourceStoreTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private File historyFile() throws Exception {
        return new File(folder.newFolder("danmaku"), "history.json");
    }

    @Test
    public void remembersThePickedSourceAcrossASaveAndReload() throws Exception {
        File file = historyFile();
        DanmakuHistoryStore store = new DanmakuHistoryStore(file);
        assertTrue(DanmakuManualSourceStore.set(store.root(), "某动画",
                "fallback:https://f1.example.com", "fallback", "https://f1.example.com"));
        store.save();

        DanmakuManualSourceStore.Record loaded =
                DanmakuManualSourceStore.get(new DanmakuHistoryStore(file).root(), "某动画");
        assertNotNull(loaded);
        assertEquals("fallback:https://f1.example.com", loaded.source);
        assertEquals("fallback", loaded.mode);
        assertEquals("https://f1.example.com", loaded.server);
        assertTrue(loaded.updatedAt > 0);
    }

    @Test
    public void clearRemovesOnlyThatShow() throws Exception {
        DanmakuHistoryStore store = new DanmakuHistoryStore(historyFile());
        DanmakuManualSourceStore.set(store.root(), "a", "site:bilibili", "site", "bilibili");
        DanmakuManualSourceStore.set(store.root(), "b", "fallback:https://f1.example.com", "fallback", "https://f1.example.com");
        assertTrue(DanmakuManualSourceStore.clear(store.root(), "a"));
        assertNull(DanmakuManualSourceStore.get(store.root(), "a"));
        assertNotNull(DanmakuManualSourceStore.get(store.root(), "b"));
        assertFalse(DanmakuManualSourceStore.clear(store.root(), "a"));
    }

    @Test
    public void pruneDropsPreferencesForRemovedNodesOnly() throws Exception {
        DanmakuHistoryStore store = new DanmakuHistoryStore(historyFile());
        DanmakuManualSourceStore.set(store.root(), "removed", "fallback:https://gone.example.com", "fallback", "https://gone.example.com");
        DanmakuManualSourceStore.set(store.root(), "kept", "fallback:https://kept.example.com", "fallback", "https://kept.example.com");
        DanmakuManualSourceStore.set(store.root(), "api", "api:https://gone.example.com", "api", "https://gone.example.com");
        DanmakuManualSourceStore.set(store.root(), "site", "site:bilibili", "site", "bilibili");
        int removed = DanmakuManualSourceStore.prune(store.root(),
                List.of("https://kept.example.com"), List.of("https://kept.example.com"));
        assertEquals(2, removed);
        assertNull(DanmakuManualSourceStore.get(store.root(), "removed"));
        assertNull(DanmakuManualSourceStore.get(store.root(), "api"));
        assertNotNull(DanmakuManualSourceStore.get(store.root(), "kept"));
        // A site preference is independent of the configured community nodes.
        assertNotNull(DanmakuManualSourceStore.get(store.root(), "site"));
    }

    @Test
    public void labelRoundTripsThroughTheChainParser() {
        assertEquals("fallback:https://f1.example.com",
                DanmakuSourceChain.label("fallback", "https://f1.example.com"));
        String[] parsed = DanmakuSourceChain.parseLabel("fallback:https://f1.example.com");
        assertNotNull(parsed);
        assertEquals("fallback", parsed[0]);
        assertEquals("https://f1.example.com", parsed[1]);
        assertNull(DanmakuSourceChain.parseLabel("dandanplay"));
        assertNull(DanmakuSourceChain.parseLabel("默认来源"));
    }

    /**
     * The manual search lists a catalogue entry per source ("bilibili" / "优酷" / "dandan" …) and
     * remembers that site name, which is not a {@code mode:server} chain label. Re-running the
     * catalogue for a later episode must therefore keep only that source: without this filter the
     * episode matcher is free to return another source and the remembered pick looks forgotten.
     */
    @Test
    public void keepsOnlyTheCatalogueEntriesOfTheRememberedSource() {
        List<Danmaku> catalog = List.of(
                Danmaku.catalog("凡人修仙传", "http://b/1", "bilibili", "凡人修仙传", "第1集", 1, "ep1", 0),
                Danmaku.catalog("凡人修仙传", "http://y/1", "优酷", "凡人修仙传", "第1集", 1, "ep2", 1),
                Danmaku.catalog("凡人修仙传", "http://y/2", "优酷", "凡人修仙传", "第2集", 2, "ep3", 2));
        List<Danmaku> youku = DanmakuManualSourceStore.bySource(catalog, "优酷");
        assertEquals(2, youku.size());
        assertEquals("http://y/1", youku.get(0).getUrl());
        assertEquals(1, DanmakuManualSourceStore.bySource(catalog, "bilibili").size());
        assertEquals(0, DanmakuManualSourceStore.bySource(catalog, "dandan").size());
        assertEquals(0, DanmakuManualSourceStore.bySource(catalog, null).size());
        assertEquals(0, DanmakuManualSourceStore.bySource(null, "优酷").size());
    }

    @Test
    public void remembersThePickedAnimeAcrossASaveAndReload() throws Exception {
        File file = historyFile();
        DanmakuHistoryStore store = new DanmakuHistoryStore(file);
        assertTrue(DanmakuManualSourceStore.set(store.root(), "斗破苍穹", "tencent", "", "",
                "斗破苍穹 第1季(2017)【3D动漫】from tencent", "1466504"));
        store.save();

        DanmakuManualSourceStore.Record loaded =
                DanmakuManualSourceStore.get(new DanmakuHistoryStore(file).root(), "斗破苍穹");
        assertNotNull(loaded);
        assertEquals("tencent", loaded.source);
        assertEquals("斗破苍穹 第1季(2017)【3D动漫】from tencent", loaded.animeTitle);
        assertEquals("1466504", loaded.animeId);
    }

    /**
     * The same site carries several works sharing the title prefix ("斗破苍穹" / "斗破苍穹·止戈" /
     * "斗破苍穹年番"), and the episode matcher scores them almost equally, so a later episode could
     * drift to another work. Keeping only the picked anime pins the next episode to that work.
     */
    @Test
    public void keepsOnlyTheCatalogueEntriesOfTheRememberedAnime() {
        List<Danmaku> catalog = List.of(
                Danmaku.catalog("止戈", "http://t/1", "tencent", "斗破苍穹·止戈(2023)【电影】from tencent", "正片", 1, "m1", 0),
                Danmaku.catalog("年番", "http://t/2", "tencent", "斗破苍穹年番(2022)【3D动漫】from tencent", "第1集", 1, "e1", 1),
                Danmaku.catalog("年番", "http://t/3", "tencent", "斗破苍穹年番(2022)【3D动漫】from tencent", "第2集", 2, "e2", 1));
        List<Danmaku> nianfan = DanmakuManualSourceStore.byAnimeTitle(catalog, "斗破苍穹年番(2022)【3D动漫】from tencent");
        assertEquals(2, nianfan.size());
        assertEquals("http://t/2", nianfan.get(0).getUrl());
        assertEquals(0, DanmakuManualSourceStore.byAnimeTitle(catalog, "不存在的作品").size());
        assertEquals(0, DanmakuManualSourceStore.byAnimeTitle(catalog, null).size());
        assertEquals(0, DanmakuManualSourceStore.byAnimeTitle(null, "斗破苍穹年番(2022)【3D动漫】from tencent").size());
    }

    /**
     * The long-press reference stores the show's 集数修正 (source episode minus video episode) in the
     * same per-show record as the picked work, so it survives a restart without leaking to another
     * show, and it is not part of the "same source/work" check the default toggle uses.
     */
    @Test
    public void remembersTheEpisodeCorrectionAcrossASaveAndReload() throws Exception {
        File file = historyFile();
        DanmakuHistoryStore store = new DanmakuHistoryStore(file);
        assertTrue(DanmakuManualSourceStore.set(store.root(), "斗破苍穹", "tencent", "", "",
                "斗破苍穹年番(2022)【3D动漫】from tencent", "1466504", 4));
        store.save();

        DanmakuManualSourceStore.Record loaded =
                DanmakuManualSourceStore.get(new DanmakuHistoryStore(file).root(), "斗破苍穹");
        assertNotNull(loaded);
        assertEquals(4, loaded.episodeDelta);
        assertEquals("1466504", loaded.animeId);
        assertTrue(DanmakuManualSourceStore.same(loaded, "tencent",
                "斗破苍穹年番(2022)【3D动漫】from tencent", "1466504"));
    }

    /**
     * Long-pressing the same source/work with a different episode must update the correction, not
     * toggle the show's default source off; pressing the exact same reference toggles it off.
     */
    @Test
    public void sameReferenceAlsoRequiresTheSameEpisodeCorrection() {
        DanmakuManualSourceStore.Record record = new DanmakuManualSourceStore.Record(
                "tencent", "site", "tencent", "斗破苍穹年番", "1466504", 0L, 4);
        assertTrue(DanmakuManualSourceStore.sameReference(record, "tencent", "斗破苍穹年番", "1466504", 4));
        assertFalse(DanmakuManualSourceStore.sameReference(record, "tencent", "斗破苍穹年番", "1466504", 6));
        assertTrue(DanmakuManualSourceStore.sameReference(record, "tencent", "斗破苍穹年番", "1466504", null));
        assertFalse(DanmakuManualSourceStore.sameReference(record, "tencent", "斗破苍穹年番", "1466504", 0));
        assertFalse(DanmakuManualSourceStore.sameReference(null, "tencent", "斗破苍穹年番", "1466504", 4));
    }

    /** Records written before the correction existed (or plain source picks) carry no shift. */
    @Test
    public void aPlainSourceRecordHasNoEpisodeCorrection() {
        DanmakuManualSourceStore.Record record = new DanmakuManualSourceStore.Record(
                "tencent", "site", "tencent", "斗破苍穹年番", "1466504", 0L);
        assertEquals(0, record.episodeDelta);
    }

    /**
     * The long-press toggles by asking whether the pressed entry is already this show's default. A
     * blank work title/id means "unknown" (a site / fallback pick), so it must not defeat the match,
     * while a known-but-different work must.
     */
    @Test
    public void sameMatchesTheSourceAndTheKnownWork() {
        DanmakuManualSourceStore.Record record = new DanmakuManualSourceStore.Record(
                "tencent", "site", "tencent", "斗破苍穹年番", "1466504", 0L);
        assertTrue(DanmakuManualSourceStore.same(record, "tencent", "斗破苍穹年番", "1466504"));
        assertTrue(DanmakuManualSourceStore.same(record, "tencent", "", ""));
        assertTrue(DanmakuManualSourceStore.same(record, "tencent", "斗破苍穹年番", ""));
        // A known work that differs is not this default, whatever the id says.
        assertFalse(DanmakuManualSourceStore.same(record, "tencent", "斗破苍穹·止戈", ""));
        // A known id that differs is not this default either.
        assertFalse(DanmakuManualSourceStore.same(record, "tencent", "", "999"));
        assertFalse(DanmakuManualSourceStore.same(record, "bilibili", "斗破苍穹年番", "1466504"));
        assertFalse(DanmakuManualSourceStore.same(null, "tencent", "斗破苍穹年番", "1466504"));
        assertFalse(DanmakuManualSourceStore.same(record, "", "", ""));
        assertFalse(DanmakuManualSourceStore.same(record, null, "", ""));
    }
}
