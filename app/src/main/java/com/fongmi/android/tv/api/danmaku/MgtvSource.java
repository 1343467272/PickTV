package com.fongmi.android.tv.api.danmaku;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure-Java port of {@code uosc_danmaku/sites/mgtv.lua} (芒果TV).
 *
 * <p>The video page gives {@code cid}/{@code vid}; {@code pcweb.api.mgtv.com/video/info} gives the
 * duration, which is sliced into 60 s segments fetched from {@code galaxy.bz.mgtv.com/rdbarrage}.
 * Segment items carry millisecond offsets.
 */
public final class MgtvSource implements DanmakuSource {

    public static final String ID = "mgtv";
    public static final String INFO_API = "https://pcweb.api.mgtv.com/video/info";
    public static final String BARRAGE_API = "https://galaxy.bz.mgtv.com/rdbarrage";
    public static final long SEGMENT_MS = 60L * 1000L;
    static final String USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36"
            + " (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";

    @Override
    public String id() {
        return ID;
    }

    @Override
    public boolean accepts(String query) {
        return DanmakuRequests.matches(query, "mgtv.com");
    }

    @Override
    public List<Comment> fetch(String query, DanmakuHttp http) throws Exception {
        String[] ids = extractIds(query);
        if (ids == null) return new ArrayList<>();
        String cid = ids[0];
        String vid = ids[1];
        DanmakuHttp.Response info = http.execute(infoCall(cid, vid));
        if (info == null || !info.isSuccessful()) return new ArrayList<>();
        double totalSeconds = totalSeconds(info.text());
        if (totalSeconds <= 0) return new ArrayList<>();
        return merge(DanmakuRequests.collect(http, segmentCalls(vid, cid, totalSeconds), 6));
    }

    static DanmakuHttp.Call infoCall(String cid, String vid) {
        return DanmakuHttp.Call
                .get(INFO_API + "?cid=" + DanmakuRequests.urlEncode(cid) + "&vid=" + DanmakuRequests.urlEncode(vid))
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT)
                .timeouts(4000, 12000);
    }

    public static List<DanmakuHttp.Call> segmentCalls(String vid, String cid, double totalSeconds) {
        List<DanmakuHttp.Call> calls = new ArrayList<>();
        long endMs = (long) Math.floor(totalSeconds * 1000);
        for (long offset = 0; offset <= Math.max(0, endMs - 1); offset += SEGMENT_MS) {
            calls.add(DanmakuHttp.Call
                    .get(BARRAGE_API + "?vid=" + DanmakuRequests.urlEncode(vid)
                            + "&cid=" + DanmakuRequests.urlEncode(cid) + "&time=" + offset)
                    .header("Accept", "application/json")
                    .header("User-Agent", USER_AGENT)
                    .timeouts(4000, 10000));
        }
        return calls;
    }

    public static List<Comment> merge(List<DanmakuHttp.Response> responses) {
        List<Comment> comments = new ArrayList<>();
        if (responses == null) return comments;
        for (DanmakuHttp.Response response : responses) {
            if (response == null || !response.isSuccessful()) continue;
            comments.addAll(parseSegment(response.text()));
        }
        comments.sort((left, right) -> Double.compare(left.time, right.time));
        return comments;
    }

    /** Duration from {@code data.info.time}. */
    public static double totalSeconds(String json) {
        try {
            JsonObject root = DanmakuJson.object(json);
            if (root == null || DanmakuJson.intValue(root, "code", 0) != 200) return 0;
            JsonObject info = DanmakuJson.object(DanmakuJson.object(root, "data"), "info");
            return info == null ? 0 : parseTime(DanmakuJson.string(info, "time"));
        } catch (Exception e) {
            return 0;
        }
    }

    /** {@code parse_mgtv_time}: plain seconds, {@code HH:MM:SS} or {@code MM:SS}. */
    public static double parseTime(String value) {
        if (value == null) return 0;
        String text = value.trim();
        if (text.isEmpty()) return 0;
        try {
            return Double.parseDouble(text);
        } catch (NumberFormatException ignored) {
            // fall through to the clock formats
        }
        String[] parts = text.split(":");
        try {
            if (parts.length == 3) {
                return Double.parseDouble(parts[0]) * 3600 + Double.parseDouble(parts[1]) * 60 + Double.parseDouble(parts[2]);
            }
            if (parts.length == 2) {
                return Double.parseDouble(parts[0]) * 60 + Double.parseDouble(parts[1]);
            }
        } catch (NumberFormatException ignored) {
            // unparsable clock value
        }
        return 0;
    }

    public static List<Comment> parseSegment(String json) {
        List<Comment> comments = new ArrayList<>();
        try {
            JsonObject root = DanmakuJson.object(json);
            if (root == null) return comments;
            JsonArray items = DanmakuJson.array(DanmakuJson.object(root, "data"), "items");
            if (items == null) return comments;
            for (JsonElement element : items) {
                if (element == null || !element.isJsonObject()) continue;
                JsonObject item = element.getAsJsonObject();
                String text = DanmakuJson.string(item, "content");
                if (text.isEmpty()) continue;
                double timeMs = DanmakuJson.number(item, "time");
                Integer color = DanmakuJson.color(item, "color");
                comments.add(Comment.of(timeMs / 1000.0, Comment.MODE_SCROLL, color, text));
            }
        } catch (Exception ignored) {
            // 分段解析失败按「该段无弹幕」处理。
        }
        return comments;
    }

    /** {@code extract_mgtv_ids}: {@code /b/<cid>/<vid>.html}, else the last two path segments. */
    public static String[] extractIds(String path) {
        if (path == null) return null;
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("/b/(\\d+)/([\\w.%_-]+)\\.html").matcher(path);
        if (matcher.find()) {
            return new String[]{matcher.group(1), trimVid(matcher.group(2))};
        }
        List<String> segments = new ArrayList<>();
        for (String segment : path.split("/")) if (!segment.isEmpty()) segments.add(segment);
        if (segments.size() < 2) return null;
        return new String[]{segments.get(segments.size() - 2), trimVid(segments.get(segments.size() - 1))};
    }

    private static String trimVid(String vid) {
        if (vid == null) return "";
        int dot = vid.indexOf('.');
        return dot > 0 ? vid.substring(0, dot) : vid;
    }
}
