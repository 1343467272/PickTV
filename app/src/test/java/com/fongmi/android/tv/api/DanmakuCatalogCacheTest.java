package com.fongmi.android.tv.api;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import com.fongmi.android.tv.bean.Danmaku;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

public class DanmakuCatalogCacheTest {

    @Test
    public void returnsFreshEntryAndExpiresIt() {
        DanmakuCatalogCache cache = new DanmakuCatalogCache(1000, 8);
        List<Danmaku> catalog = catalog("A");
        cache.put("k", catalog, 10_000);
        assertEquals(catalog, cache.get("k", 10_500));
        assertNull(cache.get("k", 11_001));
    }

    @Test
    public void ignoresEmptyCatalog() {
        DanmakuCatalogCache cache = new DanmakuCatalogCache(1000, 8);
        cache.put("k", List.of(), 0);
        assertNull(cache.get("k", 0));
    }

    @Test
    public void evictsLeastRecentlyUsedBeyondCapacity() {
        DanmakuCatalogCache cache = new DanmakuCatalogCache(10_000, 2);
        cache.put("a", catalog("A"), 0);
        cache.put("b", catalog("B"), 0);
        cache.get("a", 1);
        cache.put("c", catalog("C"), 2);
        assertEquals(2, cache.size());
        assertNotNull(cache.get("a", 3));
        assertNotNull(cache.get("c", 3));
        assertNull(cache.get("b", 3));
    }

    @Test
    public void keyIsStableAndIgnoresPunctuation() {
        assertEquals(DanmakuCatalogCache.key("http://a", "斗破苍穹 第二季"),
                DanmakuCatalogCache.key("http://a", "斗破苍穹第二季"));
    }

    private List<Danmaku> catalog(String name) {
        List<Danmaku> items = new ArrayList<>();
        items.add(Danmaku.catalog(name, "http://example.com/" + name, "test", name, name, 1, name, 0));
        return items;
    }
}
