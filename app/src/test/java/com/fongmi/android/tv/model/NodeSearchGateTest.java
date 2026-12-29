package com.fongmi.android.tv.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public class NodeSearchGateTest {

    @Test
    public void limitsConcurrencyWithoutDroppingQueuedTasks() throws Exception {
        NodeSearchGate gate = new NodeSearchGate(3);
        ExecutorService executor = Executors.newFixedThreadPool(12);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maximum = new AtomicInteger();
        AtomicInteger completed = new AtomicInteger();
        List<Future<Integer>> futures = new ArrayList<>();

        for (int i = 0; i < 12; i++) {
            futures.add(executor.submit(() -> {
                start.await();
                return gate.call(() -> {
                    int count = active.incrementAndGet();
                    maximum.accumulateAndGet(count, Math::max);
                    try {
                        Thread.sleep(25);
                        return completed.incrementAndGet();
                    } finally {
                        active.decrementAndGet();
                    }
                });
            }));
        }

        start.countDown();
        for (Future<Integer> future : futures) assertTrue(future.get(5, TimeUnit.SECONDS) > 0);
        executor.shutdownNow();
        assertEquals(12, completed.get());
        assertTrue(maximum.get() <= 3);
    }

    @Test
    public void cancellationInterruptsAQueuedTask() throws Exception {
        NodeSearchGate gate = new NodeSearchGate(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch occupied = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch queued = new CountDownLatch(1);
        AtomicInteger secondRuns = new AtomicInteger();

        Future<?> first = executor.submit(() -> gate.call(() -> {
            occupied.countDown();
            release.await();
            return null;
        }));
        assertTrue(occupied.await(1, TimeUnit.SECONDS));
        Future<?> second = executor.submit(() -> {
            queued.countDown();
            return gate.call(() -> secondRuns.incrementAndGet());
        });
        assertTrue(queued.await(1, TimeUnit.SECONDS));
        assertTrue(second.cancel(true));
        release.countDown();
        first.get(1, TimeUnit.SECONDS);
        executor.shutdownNow();

        assertFalse(secondRuns.get() > 0);
    }
}
