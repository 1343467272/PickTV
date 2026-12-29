package com.fongmi.android.tv.bean;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.fongmi.android.tv.App;
import com.google.gson.annotations.SerializedName;

/**
 * One skip interval provided by the source itself, e.g. {@code {"type":"opening","start":90,"end":180}}.
 *
 * <p>Sites often know exactly where the intro/recap/credits are; when they do, that beats guessing
 * from the user's manual marks or from danmaku patterns. {@code end} may be omitted for an ending
 * segment, meaning "skip to the very end of the episode".</p>
 *
 * <p>Parsing is deliberately forgiving: missing or malformed numbers are kept as "unset" and
 * {@link #isValid()} rejects the entry, so one bad segment cannot break playback of the episode.</p>
 */
public class SkipSegment {

    public static final String TYPE_OPENING = "opening";
    public static final String TYPE_MIDDLE = "middle";
    public static final String TYPE_ENDING = "ending";

    @SerializedName("type")
    private String type;
    @SerializedName("start")
    private Long start;
    @SerializedName("end")
    private Long end;

    public SkipSegment() {
    }

    public SkipSegment(String type, long start, @Nullable Long end) {
        this.type = type;
        this.start = start;
        this.end = end;
    }

    public String getType() {
        return type == null ? "" : type.trim().toLowerCase(java.util.Locale.ROOT);
    }

    public boolean isOpening() {
        return TYPE_OPENING.equals(getType());
    }

    public boolean isMiddle() {
        return TYPE_MIDDLE.equals(getType());
    }

    public boolean isEnding() {
        return TYPE_ENDING.equals(getType());
    }

    /** @return start in milliseconds, or {@code -1} when the source did not provide one. */
    public long getStart() {
        return start == null ? -1 : start;
    }

    /** @return end in milliseconds, or {@code -1} when the segment runs to the end of the episode. */
    public long getEnd() {
        return end == null ? -1 : end;
    }

    /** An ending segment without an end still means "jump to the end". */
    public boolean isToEnd() {
        return end == null;
    }

    public boolean isValid() {
        if (getStart() < 0) return false;
        if (!isOpening() && !isMiddle() && !isEnding()) return false;
        if (isToEnd()) return isEnding() && getStart() > 0;
        return getEnd() > getStart();
    }

    @NonNull
    @Override
    public String toString() {
        return App.gson().toJson(this);
    }
}
