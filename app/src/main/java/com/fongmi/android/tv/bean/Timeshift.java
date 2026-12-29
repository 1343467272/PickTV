package com.fongmi.android.tv.bean;

import androidx.annotation.Nullable;

import com.fongmi.android.tv.App;
import com.google.gson.annotations.SerializedName;

import java.util.regex.Pattern;

/**
 * A source-provided time-shift window for a live stream, e.g.
 * {@code {"url":"https://host/live.m3u8?start={time}","window":7200000}}.
 *
 * <p>{@code url} is a template whose {@code {time}} placeholder is replaced with a wall-clock
 * timestamp; requesting it returns the stream starting at that moment. {@code window} is how far
 * back the source keeps media, in milliseconds, and {@code start} (optional) is the epoch second
 * where the window begins.</p>
 */
public class Timeshift {

    private static final Pattern TIME = Pattern.compile("\\{time\\}|%7Btime%7D", Pattern.CASE_INSENSITIVE);

    @SerializedName("url")
    private String url;
    @SerializedName("start")
    private long start;
    @SerializedName("window")
    private long window;

    public String getUrl() {
        return url == null ? "" : url;
    }

    public long getStart() {
        return start;
    }

    public long getWindow() {
        return window;
    }

    public boolean hasTemplate() {
        return TIME.matcher(getUrl()).find();
    }

    /**
     * @param now current wall-clock time in milliseconds
     * @return the earliest instant still inside the window, in milliseconds
     */
    public long getEarliest(long now) {
        long earliest = window > 0 ? now - window : now;
        return Math.max(earliest, start > 0 ? start * 1000 : 0);
    }

    public boolean isAvailable(long now) {
        if (!hasTemplate() || window <= 0) return false;
        if (start > 0 && now < start * 1000) return false;
        return true;
    }

    /**
     * Builds the URL that starts the stream at {@code wallClockMs}. The placeholder is filled with
     * epoch seconds, which is what HLS catch-up endpoints expect.
     */
    @Nullable
    public String getUrl(long wallClockMs) {
        if (!hasTemplate()) return null;
        return TIME.matcher(getUrl()).replaceAll(String.valueOf(wallClockMs / 1000));
    }

    /** Clamps a requested instant into the available window. */
    public long clamp(long wallClockMs, long now) {
        long earliest = getEarliest(now);
        if (wallClockMs < earliest) return earliest;
        return Math.min(wallClockMs, now);
    }

    @Override
    public String toString() {
        return App.gson().toJson(this);
    }
}
