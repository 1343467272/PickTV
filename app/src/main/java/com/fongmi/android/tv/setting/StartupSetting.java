package com.fongmi.android.tv.setting;

import com.github.catvod.utils.Prefers;

/**
 * Settings and policy for "parallel-line startup" (并线起播).
 *
 * <p>When enabled, playback no longer waits for a single selected line: the selected
 * episode is resolved on up to {@link #getMaxLines()} matching lines at once, every
 * resolved URL is probed for a first byte, and the first healthy line starts playing.
 * The user's selected line is preferred as long as it becomes healthy within
 * {@link #getSwitchAfterMs()}, so a working choice is never overridden by a faster one.</p>
 */
public final class StartupSetting {

    private static final String KEY_ENABLED = "startup_race_enabled";
    private static final String KEY_MAX_LINES = "startup_race_max_lines";
    private static final String KEY_PROBE_TIMEOUT = "startup_race_probe_timeout";
    private static final String KEY_SWITCH_AFTER = "startup_race_switch_after";
    private static final String KEY_PRECONNECT = "startup_race_preconnect";

    public static final int DEFAULT_MAX_LINES = 3;
    public static final int MIN_MAX_LINES = 2;
    public static final int MAX_MAX_LINES = 5;

    public static final int DEFAULT_PROBE_TIMEOUT_MS = 2500;
    public static final int MIN_PROBE_TIMEOUT_MS = 800;
    public static final int MAX_PROBE_TIMEOUT_MS = 8000;

    /** How long the selected line is preferred before the fastest healthy alternative wins. */
    public static final int DEFAULT_SWITCH_AFTER_MS = 2000;
    public static final int MIN_SWITCH_AFTER_MS = 0;
    public static final int MAX_SWITCH_AFTER_MS = 8000;

    private StartupSetting() {
    }

    public static boolean isEnabled() {
        return Prefers.getBoolean(KEY_ENABLED, true);
    }

    public static void putEnabled(boolean enabled) {
        Prefers.put(KEY_ENABLED, enabled);
    }

    public static int getMaxLines() {
        return clamp(Prefers.getInt(KEY_MAX_LINES, DEFAULT_MAX_LINES), MIN_MAX_LINES, MAX_MAX_LINES);
    }

    public static void putMaxLines(int lines) {
        Prefers.put(KEY_MAX_LINES, clamp(lines, MIN_MAX_LINES, MAX_MAX_LINES));
    }

    public static int getProbeTimeoutMs() {
        return clamp(Prefers.getInt(KEY_PROBE_TIMEOUT, DEFAULT_PROBE_TIMEOUT_MS), MIN_PROBE_TIMEOUT_MS, MAX_PROBE_TIMEOUT_MS);
    }

    public static void putProbeTimeoutMs(int timeoutMs) {
        Prefers.put(KEY_PROBE_TIMEOUT, clamp(timeoutMs, MIN_PROBE_TIMEOUT_MS, MAX_PROBE_TIMEOUT_MS));
    }

    public static int getSwitchAfterMs() {
        return clamp(Prefers.getInt(KEY_SWITCH_AFTER, DEFAULT_SWITCH_AFTER_MS), MIN_SWITCH_AFTER_MS, MAX_SWITCH_AFTER_MS);
    }

    public static void putSwitchAfterMs(int switchAfterMs) {
        Prefers.put(KEY_SWITCH_AFTER, clamp(switchAfterMs, MIN_SWITCH_AFTER_MS, MAX_SWITCH_AFTER_MS));
    }

    /** Whether the winning URL's CDN is pre-connected / first bytes are pulled before playback. */
    public static boolean isPreconnect() {
        return Prefers.getBoolean(KEY_PRECONNECT, true);
    }

    public static void putPreconnect(boolean preconnect) {
        Prefers.put(KEY_PRECONNECT, preconnect);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
