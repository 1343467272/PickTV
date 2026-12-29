package com.fongmi.android.tv.api.danmaku;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.List;

public class DanmakuHistoryStoreTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private File historyFile() throws Exception {
        return new File(folder.newFolder("danmaku"), "history.json");
    }

    @Test
    public void survivesASaveAndReload() throws Exception {
        File file = historyFile();
        DanmakuHistoryStore store = new DanmakuHistoryStore(file);
        DanmakuHistoryStore.Record record = new DanmakuHistoryStore.Record();
        record.animeTitle = "某动画";
        record.episodeTitle = "第3话";
        record.episodeNumber = 3;
        record.episodeId = "123456";
        record.fileName = "某动画 S01E03";
        record.apiServer = "https://danmu.cynn.top/cynnsq";
        record.source = "dandanplay";
        DanmakuHistoryStore.Extra extra = new DanmakuHistoryStore.Extra();
        extra.classType = "动漫";
        extra.id = "8216636";
        extra.site = "qq";
        extra.title = "某动画";
        extra.year = "2024";
        extra.episodeNumber = 3;
        extra.playlink = "https://v.qq.com/x/cover/abc/ep3";
        extra.siteName = "腾讯";
        record.extra = extra;
        store.put("某动画", record);
        store.save();

        DanmakuHistoryStore reloaded = new DanmakuHistoryStore(file);
        DanmakuHistoryStore.Record loaded = reloaded.get("某动画");
        assertNotNull(loaded);
        assertEquals("某动画", loaded.animeTitle);
        assertEquals(Integer.valueOf(3), loaded.episodeNumber);
        assertEquals("123456", loaded.episodeId);
        assertEquals("https://danmu.cynn.top/cynnsq", loaded.apiServer);
        assertNotNull(loaded.extra);
        assertEquals("动漫", loaded.extra.classType);
        assertEquals("qq", loaded.extra.site);
        assertEquals(Integer.valueOf(3), loaded.extra.episodeNumber);
        assertEquals("https://v.qq.com/x/cover/abc/ep3", loaded.extra.playlink);
        assertEquals("腾讯", loaded.extra.siteName);
        assertEquals(List.of("某动画"), reloaded.directories());
    }

    @Test
    public void affinitySharesTheSameDocument() throws Exception {
        File file = historyFile();
        DanmakuHistoryStore store = new DanmakuHistoryStore(file);
        assertTrue(ResolverAffinityStore.set(store.root(), "某动画", "https://v.qq.com/x", "https://node.example.com", "fallback", 42L));
        store.save();

        DanmakuHistoryStore reloaded = new DanmakuHistoryStore(file);
        ResolverAffinityStore.Record affinity = ResolverAffinityStore.get(reloaded.root(), "某动画", "https://v.qq.com/y");
        assertNotNull(affinity);
        assertEquals("https://node.example.com", affinity.server);
        assertEquals(ResolverAffinityStore.MODE_FALLBACK, affinity.mode);
        assertEquals(42L, affinity.updatedAt);
        assertEquals(List.of(), reloaded.directories());
    }

    @Test
    public void removeAndPruneKeepTheDocumentTidy() throws Exception {
        File file = historyFile();
        DanmakuHistoryStore store = new DanmakuHistoryStore(file);
        store.put("a", new DanmakuHistoryStore.Record());
        store.put("b", new DanmakuHistoryStore.Record());
        store.remove("a");
        assertEquals(List.of("b"), store.directories());
        assertEquals(1, store.removeMissingDirectories(List.of("c")));
        assertEquals(List.of(), store.directories());
    }

    @Test
    public void corruptHistoryDegradesToAnEmptyDocument() throws Exception {
        File file = historyFile();
        assertTrue(file.getParentFile().isDirectory() || file.getParentFile().mkdirs());
        java.io.FileOutputStream output = new java.io.FileOutputStream(file);
        output.write("{not-json".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        output.close();
        DanmakuHistoryStore store = new DanmakuHistoryStore(file);
        assertNull(store.get("a"));
        assertEquals(List.of(), store.directories());
    }

    @Test
    public void labelMatchesTheScriptFormat() {
        DanmakuHistoryStore.Record record = new DanmakuHistoryStore.Record();
        record.animeTitle = "某动画";
        record.episodeTitle = "第3话";
        assertEquals("某动画 · 第3话", DanmakuHistoryStore.label(record));
        record.episodeTitle = "";
        assertEquals("某动画", DanmakuHistoryStore.label(record));
    }
}
