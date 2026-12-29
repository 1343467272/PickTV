package com.fongmi.android.tv.player.exo;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Concurrency coverage for the chunk ring the multi-connection data source reads through.
 *
 * <p>Workers fill consecutive chunks out of order while the reader drains them in order, so the
 * things that must hold are: every byte arrives exactly once and in file order, a worker never
 * runs more than a window ahead (that is what bounds memory for a multi-gigabyte file), a worker
 * failure reaches the reader, and aborting a stream unblocks everyone.</p>
 */
public class MultiConnChunkQueueTest {

    private static final int CHUNK = 1024;

    @Test
    public void deliversEveryByteInOrderUnderContention() throws Exception {
        int total = CHUNK * 7 + 13;
        MultiConnDataSource.ChunkQueue queue = new MultiConnDataSource.ChunkQueue(0, total, CHUNK, 2);
        ExecutorService workers = Executors.newFixedThreadPool(3);
        for (int worker = 0; worker < 3; worker++) workers.execute(() -> produce(queue));
        byte[] buffer = new byte[257];
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        while (true) {
            int read = queue.read(buffer, 0, buffer.length);
            if (read < 0) break;
            out.write(buffer, 0, read);
        }
        workers.shutdownNow();
        assertTrue(workers.awaitTermination(2, TimeUnit.SECONDS));
        byte[] data = out.toByteArray();
        assertEquals(total, data.length);
        for (int i = 0; i < total; i++) assertEquals("byte " + i, (byte) (i * 31), data[i]);
    }

    @Test
    public void windowBoundsHowFarAheadWorkersMayRun() throws Exception {
        MultiConnDataSource.ChunkQueue queue = new MultiConnDataSource.ChunkQueue(0, CHUNK * 10, CHUNK, 3);
        for (int i = 0; i < 3; i++) assertEquals(i, queue.claim());
        for (int index = 0; index < 2; index++) {
            MultiConnDataSource.Slot slot = queue.slot(index);
            slot.reset(index);
            slot.append(pattern(index * CHUNK, CHUNK), CHUNK);
            slot.complete();
        }
        AtomicLong fourth = new AtomicLong(-2);
        Thread worker = new Thread(() -> {
            try {
                fourth.set(queue.claim());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        worker.start();
        // Nothing may be claimed until the reader frees a window slot, which happens when it
        // moves past a fully drained chunk — so read one byte into the next chunk.
        byte[] buffer = new byte[CHUNK];
        int read = 0;
        while (read < CHUNK + 1) {
            int count = queue.read(buffer, read % CHUNK, CHUNK + 1 - read);
            if (count < 0) break;
            read += count;
        }
        assertEquals(CHUNK + 1, read);
        worker.join(2000);
        assertFalse("a blocked claim must wake once a chunk is consumed", worker.isAlive());
        assertEquals(3, fourth.get());
    }

    @Test
    public void workerFailureReachesTheReader() throws Exception {
        MultiConnDataSource.ChunkQueue queue = new MultiConnDataSource.ChunkQueue(0, CHUNK * 4, CHUNK, 2);
        CountDownLatch failed = new CountDownLatch(1);
        Thread worker = new Thread(() -> {
            MultiConnDataSource.Slot slot = queue.slot(0);
            slot.reset(0);
            slot.fail(new IOException("boom"));
            failed.countDown();
        });
        worker.start();
        assertTrue(failed.await(2, TimeUnit.SECONDS));
        try {
            queue.read(new byte[16], 0, 16);
            fail("expected the worker failure to surface");
        } catch (IOException expected) {
            assertEquals("boom", expected.getMessage());
        }
    }

    @Test
    public void abortUnblocksAWaitingReader() throws Exception {
        MultiConnDataSource.ChunkQueue queue = new MultiConnDataSource.ChunkQueue(0, CHUNK, CHUNK, 2);
        AtomicInteger result = new AtomicInteger(Integer.MIN_VALUE);
        Thread reader = new Thread(() -> {
            try {
                result.set(queue.read(new byte[16], 0, 16));
            } catch (Exception e) {
                result.set(-2);
            }
        });
        reader.start();
        Thread.sleep(50);
        queue.abort();
        reader.join(2000);
        assertFalse(reader.isAlive());
        assertEquals(-1, result.get());
    }

    private static void produce(MultiConnDataSource.ChunkQueue queue) {
        try {
            while (true) {
                long index = queue.claim();
                if (index < 0) return;
                MultiConnDataSource.Slot slot = queue.slot(index);
                slot.reset(index);
                long start = queue.chunkStart(index);
                long end = Math.min(start + CHUNK, queue.end());
                for (long position = start; position < end; position += 64) {
                    int length = (int) Math.min(64, end - position);
                    slot.append(pattern((int) position, length), length);
                }
                slot.complete();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException e) {
            queue.fail(e);
        }
    }

    /** Deterministic payload so the reader can verify both content and order. */
    private static byte[] pattern(int start, int length) {
        byte[] data = new byte[length];
        for (int i = 0; i < length; i++) data[i] = (byte) ((start + i) * 31);
        return data;
    }
}
