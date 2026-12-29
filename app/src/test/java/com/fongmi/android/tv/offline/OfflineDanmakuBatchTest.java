package com.fongmi.android.tv.offline;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * The batch driver is pure JVM logic: the downloads, the danmaku search and the main-thread hops all
 * come in through {@link OfflineDanmakuBatch.Hooks}, so the sequencing, the skip rule and the
 * watchdog are asserted without an Android runtime.
 */
public class OfflineDanmakuBatchTest {

    /** Runs inline: a batch driven with it completes before {@code start} returns. */
    private static final Executor DIRECT = Runnable::run;

    private ScheduledExecutorService scheduler;
    private File base;

    @Before
    public void setUp() throws Exception {
        scheduler = Executors.newSingleThreadScheduledExecutor();
        Path path = Files.createTempDirectory("offline-danmaku-batch");
        base = path.toFile();
    }

    @After
    public void tearDown() {
        OfflineDanmakuBatch.cancel();
        scheduler.shutdownNow();
    }

    @Test
    public void missingSkipsEpisodesThatAlreadyHaveDanmaku() throws Exception {
        OfflineDanmakuStore.save(base, "a", "<i/>");
        List<OfflineItem> items = Arrays.asList(item("a", "剧集"), item("b", "剧集"), item("c", ""), null);
        List<OfflineItem> pending = OfflineDanmakuBatch.missing(base, items);
        assertEquals(1, pending.size());
        assertEquals("b", pending.get(0).getId());
    }

    @Test
    public void batchStoresDanmakuForEveryMissingEpisode() throws Exception {
        Recording recording = new Recording();
        assertTrue(OfflineDanmakuBatch.start(base, List.of(item("a", "剧集"), item("b", "剧集")),
                recording.callback(), hooks(recording.savingFetcher())));
        recording.await();
        assertEquals(List.of("a", "b"), recording.fetched);
        assertEquals(2, recording.saved);
        assertEquals(2, recording.total);
        assertNotNull(OfflineDanmakuStore.find(base, "a"));
        assertNotNull(OfflineDanmakuStore.find(base, "b"));
        assertFalse(OfflineDanmakuBatch.isRunning());
    }

    @Test
    public void batchLeavesEpisodesThatAlreadyHaveDanmakuAlone() throws Exception {
        OfflineDanmakuStore.save(base, "a", "<i/>");
        Recording recording = new Recording();
        assertTrue(OfflineDanmakuBatch.start(base, List.of(item("a", "剧集"), item("b", "剧集")),
                recording.callback(), hooks(recording.savingFetcher())));
        recording.await();
        assertEquals(List.of("b"), recording.fetched);
        assertEquals(1, recording.saved);
        assertEquals(1, recording.total);
    }

    @Test
    public void batchReportsNothingToDoWhenEveryEpisodeHasDanmaku() throws Exception {
        OfflineDanmakuStore.save(base, "a", "<i/>");
        Recording recording = new Recording();
        assertTrue(OfflineDanmakuBatch.start(base, List.of(item("a", "剧集")),
                recording.callback(), hooks(recording.savingFetcher())));
        recording.await();
        assertTrue(recording.fetched.isEmpty());
        assertEquals(0, recording.saved);
        assertEquals(0, recording.total);
    }

    /** The manual override must revisit episodes whose sidecar already exists, unlike the filler. */
    @Test
    public void overrideRefetchesEpisodesThatAlreadyHaveDanmaku() throws Exception {
        OfflineDanmakuStore.save(base, "a", "<i/>");
        Recording recording = new Recording();
        assertTrue(OfflineDanmakuBatch.startOverride(base, List.of(item("a", "剧集"), item("b", "剧集")),
                recording.callback(), hooks(recording.savingFetcher())));
        recording.await();
        assertEquals(List.of("a", "b"), recording.fetched);
        assertEquals(2, recording.saved);
        assertEquals(2, recording.total);
        assertFalse(OfflineDanmakuBatch.isRunning());
    }

    @Test
    public void eligibleKeepsEveryTitledEpisodeRegardlessOfSidecar() throws Exception {
        OfflineDanmakuStore.save(base, "a", "<i/>");
        List<OfflineItem> items = Arrays.asList(item("a", "剧集"), item("b", "剧集"), item("c", ""), null);
        List<OfflineItem> eligible = OfflineDanmakuBatch.eligible(items);
        assertEquals(2, eligible.size());
        assertEquals("a", eligible.get(0).getId());
        assertEquals("b", eligible.get(1).getId());
    }

    @Test
    public void searchesRunOneAtATimeAndInOrder() throws Exception {
        Recording recording = new Recording();
        List<String> events = Collections.synchronizedList(new ArrayList<>());
        OfflineDanmakuBatch.Fetcher deferred = (item, done) -> {
            events.add("start:" + item.getId());
            scheduler.schedule(() -> {
                try {
                    OfflineDanmakuStore.save(base, item.getId(), "<i/>");
                } catch (Exception ignored) {
                }
                events.add("end:" + item.getId());
                done.run();
            }, 5, TimeUnit.MILLISECONDS);
        };
        List<OfflineItem> items = List.of(item("a", "剧集"), item("b", "剧集"), item("c", "剧集"));
        assertTrue(OfflineDanmakuBatch.start(base, items, recording.callback(),
                new OfflineDanmakuBatch.Hooks(deferred, DIRECT, DIRECT, scheduler, 10_000L)));
        recording.await();
        assertEquals(List.of("start:a", "end:a", "start:b", "end:b", "start:c", "end:c"), events);
        assertEquals(3, recording.saved);
    }

    /** DanmakuApi drops the callback of a superseded search, so a step must time out on its own. */
    @Test
    public void watchdogMovesOnWhenASearchNeverReportsBack() throws Exception {
        Recording recording = new Recording();
        OfflineDanmakuBatch.Fetcher stuck = (item, done) -> {
        };
        assertTrue(OfflineDanmakuBatch.start(base, List.of(item("a", "剧集")), recording.callback(),
                new OfflineDanmakuBatch.Hooks(stuck, DIRECT, DIRECT, scheduler, 30L)));
        recording.await();
        assertEquals(0, recording.saved);
        assertEquals(1, recording.total);
        assertFalse(OfflineDanmakuBatch.isRunning());
    }

    @Test
    public void secondBatchIsRejectedWhileOneIsRunning() throws Exception {
        Recording first = new Recording();
        Recording second = new Recording();
        OfflineDanmakuBatch.Fetcher stuck = (item, done) -> {
        };
        assertTrue(OfflineDanmakuBatch.start(base, List.of(item("a", "剧集")), first.callback(),
                new OfflineDanmakuBatch.Hooks(stuck, DIRECT, DIRECT, scheduler, 40L)));
        assertFalse(OfflineDanmakuBatch.start(base, List.of(item("b", "剧集")), second.callback(),
                new OfflineDanmakuBatch.Hooks(stuck, DIRECT, DIRECT, scheduler, 40L)));
        first.await();
        assertEquals(-1, second.saved);
        assertFalse(OfflineDanmakuBatch.isRunning());
    }

    private OfflineDanmakuBatch.Hooks hooks(OfflineDanmakuBatch.Fetcher fetcher) {
        return new OfflineDanmakuBatch.Hooks(fetcher, DIRECT, DIRECT, scheduler, 10_000L);
    }

    private static OfflineItem item(String id, String title) {
        OfflineItem item = OfflineItem.create(title, "第1集", 1, "https://example.com/" + id + ".mp4",
                "video/mp4", "site", "flag", "https://example.com/ep/" + id, "", null);
        item.setId(id);
        return item;
    }

    private final class Recording {

        final List<String> fetched = Collections.synchronizedList(new ArrayList<>());
        final CountDownLatch latch = new CountDownLatch(1);
        volatile int saved = -1;
        volatile int total = -1;

        OfflineDanmakuBatch.Callback callback() {
            return new OfflineDanmakuBatch.Callback() {
                @Override
                public void onProgress(int done, int total) {
                }

                @Override
                public void onFinished(int savedCount, int totalCount) {
                    saved = savedCount;
                    total = totalCount;
                    latch.countDown();
                }
            };
        }

        OfflineDanmakuBatch.Fetcher savingFetcher() {
            return (item, done) -> {
                fetched.add(item.getId());
                try {
                    OfflineDanmakuStore.save(base, item.getId(), "<i><d p=\"1,1,1\">hi</d></i>");
                } catch (Exception ignored) {
                }
                done.run();
            };
        }

        void await() throws InterruptedException {
            assertTrue("batch did not finish", latch.await(10, TimeUnit.SECONDS));
        }
    }
}
