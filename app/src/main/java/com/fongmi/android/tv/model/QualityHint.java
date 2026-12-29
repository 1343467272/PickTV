package com.fongmi.android.tv.model;

import androidx.annotation.Nullable;

import java.util.Locale;

/**
 * Reads a nominal resolution out of text the site already gives us: a result's remarks ("更新至20集
 * 1080P"), its title, or the play URL path ({@code /2024/xxx/1080P/index.m3u8}).
 *
 * <p>This is a fallback, not the primary source: {@link VodStreamProbe} measures the real stream
 * and prefers the {@code RESOLUTION} attribute of the HLS master playlist. Only when the measured
 * stream carries no resolution at all (a plain progressive MP4, an HLS media playlist without
 * variants) does this text hint fill the gap, and an unmatched text simply yields
 * {@link ResultScore#UNKNOWN_HEIGHT}.</p>
 */
public final class QualityHint {

    private QualityHint() {
    }

    /** The highest resolution hinted by any of {@code texts}, or {@link ResultScore#UNKNOWN_HEIGHT}. */
    public static int of(@Nullable String... texts) {
        if (texts == null) return ResultScore.UNKNOWN_HEIGHT;
        int best = ResultScore.UNKNOWN_HEIGHT;
        for (String text : texts) best = Math.max(best, of(text));
        return best;
    }

    /** The resolution hinted by one piece of text, or {@link ResultScore#UNKNOWN_HEIGHT}. */
    public static int of(@Nullable String text) {
        if (text == null || text.isEmpty()) return ResultScore.UNKNOWN_HEIGHT;
        String value = text.toUpperCase(Locale.ROOT);
        // Ordered from best to worst: the first family that matches wins, so "4K HDR 蓝光" is 4K.
        if (has(value, "8K") || has(value, "4320")) return 4320;
        if (has(value, "4K") || has(value, "2160") || has(value, "UHD")) return 2160;
        if (has(value, "2K") || has(value, "1440")) return 1440;
        if (has(value, "1080") || has(value, "FHD") || has(value, "蓝光") || has(value, "原画") || has(value, "超清")) return 1080;
        if (has(value, "720") || has(value, "高清")) return 720;
        if (has(value, "480") || has(value, "标清") || has(value, "流畅")) return 480;
        return ResultScore.UNKNOWN_HEIGHT;
    }

    private static boolean has(String text, String token) {
        return text.contains(token);
    }
}
