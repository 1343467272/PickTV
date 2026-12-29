package com.fongmi.android.tv.model;

import java.util.concurrent.Callable;
import java.util.concurrent.Semaphore;

final class NodeSearchGate {

    private final Semaphore slots;

    NodeSearchGate(int concurrency) {
        slots = new Semaphore(concurrency, true);
    }

    <T> T call(Callable<T> task) throws Exception {
        slots.acquire();
        try {
            return task.call();
        } finally {
            slots.release();
        }
    }
}
