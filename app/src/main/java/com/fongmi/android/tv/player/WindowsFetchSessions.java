package com.fongmi.android.tv.player;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Bookkeeping for the transcode sessions a client created at the Windows host.
 *
 * <p>The host encodes in real time and only allows a couple of concurrent sessions, so the client
 * must never leave a session behind when playback restarts, when the same video is pushed twice, or
 * when two requests race on the network. This keeps at most one session alive: a newly established
 * session retires everything earlier attempts created, and a reply that arrives after a newer
 * attempt has started closes itself instead of taking over.</p>
 *
 * <p>Kept free of Android and network dependencies so the ordering rules can be unit tested; the
 * actual DELETE is injected as {@code closer}.</p>
 */
final class WindowsFetchSessions {

    private final Map<String, Long> live = new ConcurrentHashMap<>();
    private final AtomicLong attempts = new AtomicLong();
    private final Consumer<String> closer;

    WindowsFetchSessions(Consumer<String> closer) {
        this.closer = closer;
    }

    /** Reserves the order of a new create request; call before the request is sent. */
    long nextAttempt() {
        return attempts.incrementAndGet();
    }

    /**
     * Registers a newly created session and retires the sessions of earlier attempts.
     *
     * @return {@code true} when this session is the one playback should use; {@code false} when a
     * newer attempt has already taken over, in which case this session has been closed again
     */
    boolean establish(String id, long attempt) {
        live.put(id, attempt);
        retireOlderThan(attempt);
        if (attempt >= attempts.get()) return true;
        if (live.remove(id) != null) closer.accept(id);
        return false;
    }

    /** Closes every session still owned by this client; safe to call more than once. */
    void closeAll() {
        for (String id : new ArrayList<>(live.keySet())) {
            if (live.remove(id) != null) closer.accept(id);
        }
    }

    /** Id of the newest session this client established, or null when it owns none. */
    String newest() {
        String id = null;
        long best = Long.MIN_VALUE;
        for (Map.Entry<String, Long> entry : live.entrySet()) {
            if (entry.getValue() > best) {
                best = entry.getValue();
                id = entry.getKey();
            }
        }
        return id;
    }

    /** Session ids currently registered, for diagnostics and tests. */
    List<String> live() {
        return new ArrayList<>(live.keySet());
    }

    private void retireOlderThan(long attempt) {
        for (Map.Entry<String, Long> entry : new ArrayList<>(live.entrySet())) {
            if (entry.getValue() >= attempt) continue;
            if (live.remove(entry.getKey()) != null) closer.accept(entry.getKey());
        }
    }
}
