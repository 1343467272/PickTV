package com.fongmi.android.tv.api.danmaku;

import java.util.List;

/**
 * One danmaku provider ported from {@code uosc_danmaku}.
 *
 * <p>Every implementation is written against {@link DanmakuHttp} rather than Android's HTTP
 * client, so the whole chain can be exercised in JVM tests with a fake transport.
 */
public interface DanmakuSource {

    /** Stable id used for logging, history records and the UI source list. */
    String id();

    /** {@code true} when this source knows how to handle the playback url. */
    boolean accepts(String query);

    /**
     * Fetches the comments for {@code query}. Implementations must return an empty list rather than
     * throwing when a remote endpoint is unusable; the chain then moves on to the next source.
     */
    List<Comment> fetch(String query, DanmakuHttp http) throws Exception;
}
