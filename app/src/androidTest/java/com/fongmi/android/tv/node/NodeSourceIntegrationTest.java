package com.fongmi.android.tv.node;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import android.util.Log;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import com.fongmi.android.tv.bean.Episode;
import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Vod;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

@RunWith(AndroidJUnit4.class)
public class NodeSourceIntegrationTest {
    private static final String TAG = "NodeSourceE2E";
    private static final int MAX_PLAYBACK_CANDIDATES = 1;

    @After
    public void closeRuntime() { AndroidNodeSourceManager.get().close(); }

    @Test
    public void importsAndStartsConfiguredNodeSource() throws Exception {
        String raw = InstrumentationRegistry.getArguments().getString("nodeSourceUrl", "");
        assertFalse("Pass nodeSourceUrl as an instrumentation argument", raw.isEmpty());
        String stored = AndroidNodeSourceManager.get().importSource(raw);
        assertFalse(stored.contains("@"));
        JsonObject source = AndroidNodeSourceManager.get().ensureRunning(stored);
        JsonObject normalized = AndroidNodeSourceManager.get().normalizeConfig(source);
        assertTrue(normalized.has("sites"));
        assertTrue(normalized.getAsJsonArray("sites").size() > 0);
        JsonObject site = normalized.getAsJsonArray("sites").get(0).getAsJsonObject();
        String ext = site.has("ext") ? site.get("ext").toString() : "";
        NodeSpider spider = new NodeSpider(site.get("api").getAsString(), ext);
        assertTrue(JsonParser.parseString(spider.homeContent(false)).isJsonObject());
        boolean verifyPlayback = Boolean.parseBoolean(
                InstrumentationRegistry.getArguments().getString("verifyPlayback", "false"));
        if (verifyPlayback) {
            assertTrue("No source completed search/detail/play", verifyPlayback(normalized));
        }
        assertTrue(AndroidNodeSourceManager.get().getStatus().state == NodeSourceStatus.State.HEALTHY);
    }

    @Test
    public void searchesMultipleNodeSitesWithoutGlobalBlocking() throws Exception {
        String raw = InstrumentationRegistry.getArguments().getString("nodeSourceUrl", "");
        assertFalse("Pass nodeSourceUrl as an instrumentation argument", raw.isEmpty());
        String stored = AndroidNodeSourceManager.get().importSource(raw);
        JsonObject normalized = AndroidNodeSourceManager.get().normalizeConfig(
                AndroidNodeSourceManager.get().ensureRunning(stored));
        List<JsonObject> sites = new ArrayList<>();
        normalized.getAsJsonArray("sites").forEach(item -> {
            JsonObject site = item.getAsJsonObject();
            String key = site.get("key").getAsString();
            if (key.contains("wogg") || key.contains("muou") || key.contains("jutou")
                    || key.contains("guazi") || key.contains("rebo") || key.contains("dashixiong")) {
                sites.add(site);
            }
        });
        assertTrue("Expected concurrent-search fixture sites", sites.size() >= 4);

        int workers = Math.min(6, sites.size());
        ExecutorService executor = Executors.newFixedThreadPool(workers);
        CountDownLatch ready = new CountDownLatch(workers);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger hits = new AtomicInteger();
        for (int i = 0; i < workers; i++) {
            JsonObject site = sites.get(i);
            executor.execute(() -> {
                ready.countDown();
                try {
                    start.await();
                    String ext = site.has("ext") ? site.get("ext").toString() : "";
                    NodeSpider spider = new NodeSpider(site.get("api").getAsString(), ext);
                    if (!Result.fromJson(spider.searchContent("交锋", false, "1")).getList().isEmpty()) hits.incrementAndGet();
                } catch (Throwable error) {
                    Log.w(TAG, "Concurrent search failed type=" + error.getClass().getSimpleName());
                }
            });
        }
        assertTrue(ready.await(5, TimeUnit.SECONDS));
        long startTime = System.nanoTime();
        start.countDown();
        executor.shutdown();
        assertTrue("Concurrent Node searches timed out", executor.awaitTermination(45, TimeUnit.SECONDS));
        long elapsedSeconds = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - startTime);
        Log.i(TAG, "Concurrent search hits=" + hits.get() + " elapsedSeconds=" + elapsedSeconds);
        assertTrue("Expected results from multiple Node sites", hits.get() >= 3);
    }

    private boolean verifyPlayback(JsonObject normalized) {
        List<JsonObject> sites = new ArrayList<>();
        normalized.getAsJsonArray("sites").forEach(item -> {
            JsonObject site = item.getAsJsonObject();
            if (isPreferred(site)) sites.add(site);
        });
        sites.sort((left, right) -> Integer.compare(preferenceRank(left), preferenceRank(right)));
        if (sites.isEmpty()) {
            Log.i(TAG, "No wogg/cloud-drive/guazi site; skipping extended playback probe");
            return true;
        }
        int attempted = 0;
        for (JsonObject site : sites) {
            if (attempted++ >= MAX_PLAYBACK_CANDIDATES) break;
            String key = site.has("key") ? site.get("key").getAsString() : "unknown";
            try {
                Log.i(TAG, "site=" + key + " stage=search");
                String ext = site.has("ext") ? site.get("ext").toString() : "";
                NodeSpider spider = new NodeSpider(site.get("api").getAsString(), ext);
                Result search = Result.fromJson(spider.searchContent("起义", false, "1"));
                for (Vod hit : search.getList()) {
                    if (hit.getId().isEmpty()) continue;
                    Log.i(TAG, "site=" + key + " stage=detail");
                    Result detail = Result.fromJson(spider.detailContent(Collections.singletonList(hit.getId())));
                    for (Vod vod : detail.getList()) {
                        vod.setFlags();
                        for (Flag flag : vod.getFlags()) {
                            for (Episode episode : flag.getEpisodes()) {
                                if (episode.getUrl().isEmpty()) continue;
                                Log.i(TAG, "site=" + key + " stage=play");
                                String play = spider.playerContent(flag.getFlag(), episode.getUrl(), Collections.emptyList());
                                return JsonParser.parseString(play).isJsonObject();
                            }
                        }
                    }
                }
            } catch (Throwable error) {
                Log.w(TAG, "site=" + key + " stage=failed type=" + error.getClass().getSimpleName());
            }
        }
        return false;
    }

    private boolean isPreferred(JsonObject site) {
        return preferenceRank(site) < 3;
    }

    private int preferenceRank(JsonObject site) {
        String value = (site.has("key") ? site.get("key").getAsString() : "") + " "
                + (site.has("name") ? site.get("name").getAsString() : "");
        if (value.toLowerCase().contains("wogg")) return 0;
        if (value.contains("瓜子")) return 1;
        if (value.contains("网盘")) return 2;
        return 3;
    }
}
