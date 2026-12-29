package com.fongmi.android.tv.api.danmaku;

import java.util.Locale;

/**
 * Engine-neutral danmaku entry produced by the yaozhi-mpv {@code uosc_danmaku} source port.
 *
 * <p>The WinUI script keeps one Lua table per comment
 * ({@code time/type/size/color/color_source/text}) and only later converts it into the
 * bilibili XML / dandanplay JSON payload the renderer consumes. Android mirrors that flow:
 * every source (site extractor, extcomment node, fallback node, 360kan association) yields
 * {@link Comment} instances, {@link DanmakuPostProcessor} rewrites them, and
 * {@link DanmakuXmlWriter} serialises the survivors exactly once.
 *
 * <p>Kept free of Android APIs so it can be exercised by plain JVM unit tests.
 */
public final class Comment {

    public static final int MODE_SCROLL = 1;
    public static final int MODE_BOTTOM = 4;
    public static final int MODE_TOP = 5;
    public static final int DEFAULT_SIZE = 25;
    public static final int WHITE = 0xFFFFFF;

    /** Appearance time in seconds on the source timeline. */
    public double time;
    /** 1 = scroll, 4 = bottom, 5 = top (bilibili mode ids). */
    public int mode = MODE_SCROLL;
    public int size = DEFAULT_SIZE;
    /** Normalised 0xRRGGBB colour, or {@code null} when the source omitted one. */
    public Integer color;
    /** Raw colour token as sent by the source, kept for smart_color decisions. */
    public String colorSource;
    public String text = "";
    /** Source tag (site id / resolver host) used by the UI and the association history. */
    public String source = "";
    /** Set by {@link DanmakuPostProcessor#limitPerScreen} when the entry lost the density race. */
    public transient boolean dropped;

    public Comment() {
    }

    public Comment(double time, int mode, Integer color, String text) {
        this.time = time;
        this.mode = mode <= 0 ? MODE_SCROLL : mode;
        this.color = color;
        this.text = text == null ? "" : text;
    }

    public static Comment of(double time, int mode, Integer color, String text) {
        return new Comment(time, mode, color, text);
    }

    /**
     * Parses the bilibili/dandanplay XML {@code p} payload
     * ({@code time,mode,size,color,timestamp,pool,user,row}).
     */
    public static Comment fromXml(String p, String text) {
        String[] fields = split(p);
        Comment comment = new Comment();
        comment.time = number(fields, 0);
        comment.mode = intValue(fields, 1, MODE_SCROLL);
        comment.size = intValue(fields, 2, DEFAULT_SIZE);
        comment.colorSource = field(fields, 3);
        comment.color = DanmakuColor.normalize(comment.colorSource);
        comment.text = text == null ? "" : text;
        return comment;
    }

    /**
     * Parses the {@code comments[].p} payload returned by dandanplay style nodes.
     *
     * <p>dandanplay's JSON dialect is the three field {@code time,mode,color} (which is why the
     * WinUI script reads the colour from the third field). Some nodes instead relay the full
     * bilibili eight field {@code time,mode,size,color,...}; that form is detected by its arity so
     * the size is honoured and the colour still comes from the right slot.
     */
    public static Comment fromServerP(String p, String text, double shiftSeconds) {
        String[] fields = split(p);
        Comment comment = new Comment();
        comment.time = number(fields, 0) + shiftSeconds;
        comment.mode = intValue(fields, 1, MODE_SCROLL);
        boolean bilibiliForm = fields.length >= 8;
        comment.size = bilibiliForm ? intValue(fields, 2, DEFAULT_SIZE) : DEFAULT_SIZE;
        comment.colorSource = field(fields, bilibiliForm ? 3 : 2);
        comment.color = DanmakuColor.normalize(comment.colorSource);
        comment.text = text == null ? "" : text;
        return comment;
    }

    public static Comment fromServerP(String p, String text) {
        return fromServerP(p, text, 0);
    }

    /** Parses the dandanplay JSON {@code c} payload ({@code time,color,mode,size,...}). */
    public static Comment fromJson(String c, String text) {
        String[] fields = split(c);
        Comment comment = new Comment();
        comment.time = number(fields, 0);
        comment.colorSource = field(fields, 1);
        comment.color = DanmakuColor.normalize(comment.colorSource);
        comment.mode = intValue(fields, 2, MODE_SCROLL);
        comment.size = intValue(fields, 3, DEFAULT_SIZE);
        comment.text = text == null ? "" : text;
        return comment;
    }

    public Comment copy() {
        Comment copy = new Comment();
        copy.time = time;
        copy.mode = mode;
        copy.size = size;
        copy.color = color;
        copy.colorSource = colorSource;
        copy.text = text;
        copy.source = source;
        return copy;
    }

    /** bilibili XML {@code p} attribute; an omitted colour is written as white, like the script. */
    public String toXmlP() {
        return String.format(Locale.ROOT, "%.2f,%d,%d,%d,0,0,0,0",
                time, mode, size, color == null ? WHITE : color);
    }

    public boolean isEmpty() {
        return text == null || text.trim().isEmpty();
    }

    public Integer effectiveColor() {
        return color == null ? WHITE : color;
    }

    private static String[] split(String value) {
        return value == null ? new String[0] : value.split(",", -1);
    }

    private static String field(String[] fields, int index) {
        return index >= 0 && index < fields.length ? fields[index].trim() : "";
    }

    private static double number(String[] fields, int index) {
        try {
            return Double.parseDouble(field(fields, index));
        } catch (Exception e) {
            return 0;
        }
    }

    private static int intValue(String[] fields, int index, int fallback) {
        try {
            return (int) Double.parseDouble(field(fields, index));
        } catch (Exception e) {
            return fallback;
        }
    }

    @Override
    public String toString() {
        return toXmlP() + " " + text;
    }
}
