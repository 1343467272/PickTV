package com.fongmi.android.tv.api.danmaku;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonObject;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;

/**
 * 「自动加载弹幕」按剧独立设置的持久化：一部剧只影响自己，没有记录时返回 null 表示跟随全局。
 */
public class DanmakuAutoLoadStoreTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private File historyFile() throws Exception {
        return new File(folder.newFolder("danmaku"), "history.json");
    }

    @Test
    public void noRecordMeansFollowGlobal() throws Exception {
        JsonObject root = new DanmakuHistoryStore(historyFile()).root();
        assertNull(DanmakuAutoLoadStore.get(root, "某动画"));
        assertEquals(0, DanmakuAutoLoadStore.enabledCount(root));
    }

    @Test
    public void twoShowsKeepIndependentValues() throws Exception {
        JsonObject root = new DanmakuHistoryStore(historyFile()).root();
        DanmakuAutoLoadStore.set(root, "斗破苍穹", false);
        DanmakuAutoLoadStore.set(root, "凡人修仙传", true);

        assertEquals(Boolean.FALSE, DanmakuAutoLoadStore.get(root, "斗破苍穹"));
        assertEquals(Boolean.TRUE, DanmakuAutoLoadStore.get(root, "凡人修仙传"));
        assertEquals(1, DanmakuAutoLoadStore.enabledCount(root));
    }

    @Test
    public void valueSurvivesASaveAndReload() throws Exception {
        File file = historyFile();
        DanmakuHistoryStore store = new DanmakuHistoryStore(file);
        DanmakuAutoLoadStore.set(store.root(), "某动画", false);
        store.save();

        assertEquals(Boolean.FALSE, DanmakuAutoLoadStore.get(new DanmakuHistoryStore(file).root(), "某动画"));
    }

    @Test
    public void clearFallsBackToGlobalAgain() throws Exception {
        JsonObject root = new DanmakuHistoryStore(historyFile()).root();
        DanmakuAutoLoadStore.set(root, "a", true);
        DanmakuAutoLoadStore.set(root, "b", true);

        assertTrue(DanmakuAutoLoadStore.clear(root, "a"));
        assertNull(DanmakuAutoLoadStore.get(root, "a"));
        assertEquals(Boolean.TRUE, DanmakuAutoLoadStore.get(root, "b"));
        assertEquals(1, DanmakuAutoLoadStore.enabledCount(root));
    }

    @Test
    public void clearEverythingDropsTheRootKey() throws Exception {
        JsonObject root = new DanmakuHistoryStore(historyFile()).root();
        DanmakuAutoLoadStore.set(root, "a", true);

        assertTrue(DanmakuAutoLoadStore.clear(root, "a"));
        assertFalse(root.has(DanmakuAutoLoadStore.ROOT_KEY));
        assertFalse(DanmakuAutoLoadStore.clear(root, "a"));
    }

    @Test
    public void plainBooleanRecordFromOlderBuildsIsStillRead() throws Exception {
        JsonObject root = new DanmakuHistoryStore(historyFile()).root();
        JsonObject byContext = new JsonObject();
        byContext.addProperty("旧记录", true);
        root.add(DanmakuAutoLoadStore.ROOT_KEY, byContext);

        assertEquals(Boolean.TRUE, DanmakuAutoLoadStore.get(root, "旧记录"));
        assertEquals(1, DanmakuAutoLoadStore.enabledCount(root));
    }

    @Test
    public void malformedRecordCountsAsFollowGlobal() throws Exception {
        JsonObject root = new DanmakuHistoryStore(historyFile()).root();
        JsonObject byContext = new JsonObject();
        byContext.addProperty("坏的", "不是布尔值");
        root.add(DanmakuAutoLoadStore.ROOT_KEY, byContext);

        assertNull(DanmakuAutoLoadStore.get(root, "坏的"));
    }
}
