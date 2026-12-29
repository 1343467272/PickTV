package com.fongmi.android.tv.setting;

import com.github.catvod.utils.Prefers;

/**
 * Settings and policy for multi-connection streaming (多连接加速).
 *
 * <p>Progressive media (a single MP4/TS file served over HTTP) is normally pulled over one
 * TCP connection. When a CDN caps the throughput of a single connection, {@code N} parallel
 * byte-range requests split the same file and the player reads the ranges back in order, which
 * fills the playback buffer faster without changing what the player sees. Servers that ignore
 * {@code Range}, playlist/manifest sources (HLS/DASH) and small reads always stay on the
 * ordinary single-connection path.</p>
 *
 * <p>Defaults are deliberately conservative: three connections, and the feature is on so a slow
 * line benefits without the user hunting for a switch. It is opt-out, not opt-in, because it
 * never changes playback semantics — only how the same bytes are fetched.</p>
 */
public final class MultiConnSetting {

    private static final String KEY_ENABLED = "multi_conn_enabled";
    private static final String KEY_CONNECTIONS = "multi_conn_count";

    public static final int DEFAULT_CONNECTIONS = 3;
    public static final int MIN_CONNECTIONS = 2;
    public static final int MAX_CONNECTIONS = 6;

    private MultiConnSetting() {
    }

    public static boolean isEnabled() {
        return Prefers.getBoolean(KEY_ENABLED, true);
    }

    public static void putEnabled(boolean enabled) {
        Prefers.put(KEY_ENABLED, enabled);
    }

    /** How many byte-range connections one stream may use; clamped to the supported range. */
    public static int getConnections() {
        return clamp(Prefers.getInt(KEY_CONNECTIONS, DEFAULT_CONNECTIONS), MIN_CONNECTIONS, MAX_CONNECTIONS);
    }

    public static void putConnections(int connections) {
        Prefers.put(KEY_CONNECTIONS, clamp(connections, MIN_CONNECTIONS, MAX_CONNECTIONS));
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
