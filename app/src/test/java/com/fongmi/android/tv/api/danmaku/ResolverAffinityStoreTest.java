package com.fongmi.android.tv.api.danmaku;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonObject;

import org.junit.Test;

import java.util.List;

public class ResolverAffinityStoreTest {

    @Test
    public void extractsTheHostAsTheSourceKey() {
        assertEquals("v.qq.com", ResolverAffinityStore.sourceKey("https://v.qq.com/x/cover/abc.html"));
        assertEquals("example.com", ResolverAffinityStore.sourceKey("https://WWW.Example.com:8080/a?b=1"));
        assertEquals("host.com", ResolverAffinityStore.sourceKey("https://user:pw@host.com/a"));
        assertNull(ResolverAffinityStore.sourceKey("not-a-url"));
        assertNull(ResolverAffinityStore.sourceKey(null));
    }

    @Test
    public void remembersAndReadsBackTheWorkingNode() {
        JsonObject root = new JsonObject();
        assertTrue(ResolverAffinityStore.set(root, "siteA", "https://v.qq.com/x", "https://node.example.com/", "api", 1000L));
        ResolverAffinityStore.Record record = ResolverAffinityStore.get(root, "siteA", "https://v.qq.com/other");
        assertNotNull(record);
        assertEquals("https://node.example.com", record.server);
        assertTrue(record.isApi());
        assertEquals(1000L, record.updatedAt);
        assertNull(ResolverAffinityStore.get(root, "siteB", "https://v.qq.com/x"));
    }

    @Test
    public void rejectsUnknownModesAndBlankServers() {
        JsonObject root = new JsonObject();
        assertFalse(ResolverAffinityStore.set(root, "siteA", "https://v.qq.com/x", "https://node", "bogus", 0));
        assertFalse(ResolverAffinityStore.set(root, "siteA", "https://v.qq.com/x", "", "api", 0));
        assertFalse(ResolverAffinityStore.set(root, null, "https://v.qq.com/x", "https://node", "api", 0));
    }

    @Test
    public void clearOnlyForgetsTheExpectedNode() {
        JsonObject root = new JsonObject();
        ResolverAffinityStore.set(root, "siteA", "https://v.qq.com/x", "https://node.example.com", "fallback", 0);
        assertFalse(ResolverAffinityStore.clear(root, "siteA", "https://v.qq.com/x", "https://other.example.com"));
        assertNotNull(ResolverAffinityStore.get(root, "siteA", "https://v.qq.com/x"));
        assertTrue(ResolverAffinityStore.clear(root, "siteA", "https://v.qq.com/x", "https://node.example.com/"));
        assertNull(ResolverAffinityStore.get(root, "siteA", "https://v.qq.com/x"));
        assertFalse(root.has(ResolverAffinityStore.ROOT_KEY));
    }

    @Test
    public void pruneDropsNodesThatAreNoLongerConfigured() {
        JsonObject root = new JsonObject();
        // Records are keyed by host, so the two entries must come from different hosts.
        ResolverAffinityStore.set(root, "siteA", "https://gone.example.com/x", "https://gone.example.com", "api", 0);
        ResolverAffinityStore.set(root, "siteA", "https://kept.example.com/y", "https://kept.example.com", "api", 0);
        assertEquals(1, ResolverAffinityStore.prune(root, List.of("https://kept.example.com")));
        assertNull(ResolverAffinityStore.get(root, "siteA", "https://gone.example.com/x"));
        assertNotNull(ResolverAffinityStore.get(root, "siteA", "https://kept.example.com/y"));
    }
}
