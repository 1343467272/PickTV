package com.fongmi.android.tv.api.danmaku;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java port of {@code uosc_danmaku/sites/tencentvideo.lua} (腾讯视频).
 *
 * <p>{@code dm.video.qq.com/barrage/base/<vid>} lists the segments; each
 * {@code .../segment/<vid>/<segment>} answers a {@code barrage_list}. Segment offsets are absolute
 * in most answers but segment-relative in some, so a relative value is lifted into the segment
 * window (never double-applied). Failed segments are retried twice, like the script.
 */
public final class TencentSource implements DanmakuSource {

    public static final String ID = "tencent";
    public static final String BASE_API = "https://dm.video.qq.com/barrage/base/";
    public static final String SEGMENT_API = "https://dm.video.qq.com/barrage/segment/";
    static final String USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36"
            + " (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";

    private static final Pattern VID_QUERY = Pattern.compile("[?&]vid=([^&?#]+)");
    private static final Pattern LAST_SEGMENT = Pattern.compile("/([^/?#]+)");
    private static final Pattern SEGMENT_START = Pattern.compile("/(\\d+)/\\d+/?$");

    @Override
    public String id() {
        return ID;
    }

    @Override
    public boolean accepts(String query) {
        return DanmakuRequests.matches(query, "v.qq.com");
    }

    @Override
    public List<Comment> fetch(String query, DanmakuHttp http) throws Exception {
        String url = DanmakuRequests.percentDecode(query);
        String vid = extractVid(url);
        if (vid == null) return new ArrayList<>();
        DanmakuHttp.Response base = http.execute(baseCall(vid));
        if (base == null || !base.isSuccessful()) return new ArrayList<>();
        List<String> segments = parseBaseSegments(base.text(), vid);
        if (segments.isEmpty()) return new ArrayList<>();

        List<DanmakuHttp.Call> calls = new ArrayList<>();
        for (String segment : segments) calls.add(segmentCall(segment));
        List<DanmakuHttp.Response> responses = DanmakuRequests.collect(http, calls, 3);

        List<Comment> comments = new ArrayList<>();
        Set<String> failed = new LinkedHashSet<>();
        for (int i = 0; i < segments.size(); i++) {
            DanmakuHttp.Response response = responses.get(i);
            if (response == null || !response.isSuccessful()) {
                failed.add(segments.get(i));
                continue;
            }
            comments.addAll(parseSegment(response.text(), segments.get(i)));
        }
        retryFailed(http, failed, comments);
        comments.sort((left, right) -> Double.compare(left.time, right.time));
        return comments;
    }

    /** Two extra attempts per failed segment, mirroring {@code retry_failed}. */
    private static void retryFailed(DanmakuHttp http, Set<String> failed, List<Comment> comments) {
        for (String segment : failed) {
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    DanmakuHttp.Response response = http.execute(segmentCall(segment));
                    if (response == null || !response.isSuccessful()) continue;
                    List<Comment> parsed = parseSegment(response.text(), segment);
                    if (!parsed.isEmpty()) {
                        comments.addAll(parsed);
                        break;
                    }
                } catch (Exception ignored) {
                    // 下一次尝试
                }
            }
        }
    }

    static DanmakuHttp.Call baseCall(String vid) {
        return DanmakuHttp.Call.get(BASE_API + vid)
                .header("User-Agent", USER_AGENT)
                .timeouts(4000, 20000);
    }

    static DanmakuHttp.Call segmentCall(String segmentUrl) {
        return DanmakuHttp.Call.get(segmentUrl)
                .header("User-Agent", USER_AGENT)
                .timeouts(4000, 20000);
    }

    /** {@code extract_vid}: the {@code vid} query parameter, else the last path segment. */
    public static String extractVid(String url) {
        if (url == null) return null;
        Matcher query = VID_QUERY.matcher(url);
        if (query.find()) return query.group(1);
        Matcher matcher = LAST_SEGMENT.matcher(url);
        String last = null;
        while (matcher.find()) last = matcher.group(1);
        if (last == null) return null;
        int dot = last.indexOf('.');
        return dot > 0 ? last.substring(0, dot) : last;
    }

    /** {@code get_segment_start_ms}: the {@code /<start>/<duration>} suffix of a segment url. */
    public static long segmentStartMs(String segmentUrl) {
        if (segmentUrl == null) return 0;
        Matcher matcher = SEGMENT_START.matcher(segmentUrl);
        if (!matcher.find()) return 0;
        try {
            return Long.parseLong(matcher.group(1));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /**
     * {@code segment_index} is either an object keyed by segment name or an array of objects
     * carrying {@code segment_name}; numeric keys are skipped exactly like the script's
     * {@code type(k) == 'string'} guard.
     */
    public static List<String> parseBaseSegments(String json, String vid) {
        List<String> segments = new ArrayList<>();
        JsonElement root = DanmakuJson.parse(json);
        if (root == null || !root.isJsonObject()) return segments;
        JsonElement index = root.getAsJsonObject().get("segment_index");
        if (index == null) return segments;
        if (index.isJsonObject()) {
            for (Map.Entry<String, JsonElement> entry : index.getAsJsonObject().entrySet()) {
                String name = null;
                if (entry.getValue() != null && entry.getValue().isJsonObject()) {
                    name = DanmakuJson.string(entry.getValue().getAsJsonObject(), "segment_name");
                }
                if ((name == null || name.isEmpty()) && !entry.getKey().matches("\\d+")) name = entry.getKey();
                if (name != null && !name.isEmpty()) segments.add(SEGMENT_API + vid + "/" + name);
            }
        } else if (index.isJsonArray()) {
            for (JsonElement element : index.getAsJsonArray()) {
                if (element == null || !element.isJsonObject()) continue;
                String name = DanmakuJson.string(element.getAsJsonObject(), "segment_name");
                if (!name.isEmpty()) segments.add(SEGMENT_API + vid + "/" + name);
            }
        }
        return segments;
    }

    public static List<Comment> parseSegment(String json, String segmentUrl) {
        List<Comment> comments = new ArrayList<>();
        JsonObject root = DanmakuJson.object(json);
        if (root == null) return comments;
        JsonArray list = DanmakuJson.array(root, "barrage_list");
        if (list == null) return comments;
        long segmentStart = segmentStartMs(segmentUrl);
        for (JsonElement element : list) {
            if (element == null || !element.isJsonObject()) continue;
            JsonObject item = element.getAsJsonObject();
            long rawOffset = (long) DanmakuJson.number(item, "time_offset");
            long timeMs = rawOffset < segmentStart ? segmentStart + rawOffset : rawOffset;
            int mode = Comment.MODE_SCROLL;
            Integer color = null;
            JsonObject style = styleOf(item);
            if (style != null) {
                JsonArray gradient = DanmakuJson.array(style, "gradient_colors");
                if (gradient != null && gradient.size() > 0) {
                    color = DanmakuColor.normalize(DanmakuJson.stringAt(gradient, 0), true);
                } else if (style.has("color")) {
                    color = DanmakuColor.normalize(DanmakuJson.string(style, "color"), true);
                }
                int position = DanmakuJson.intValue(style, "position", 0);
                if (position == 2) mode = Comment.MODE_TOP;
                else if (position == 3) mode = Comment.MODE_BOTTOM;
            }
            String text = DanmakuJson.string(item, "content");
            if (!text.isEmpty()) comments.add(Comment.of(timeMs / 1000.0, mode, color, text));
        }
        return comments;
    }

    private static JsonObject styleOf(JsonObject item) {
        JsonElement style = item.get("content_style");
        if (style == null || style.isJsonNull()) return null;
        if (style.isJsonObject()) return style.getAsJsonObject();
        if (style.isJsonPrimitive()) return DanmakuJson.object(style.getAsString());
        return null;
    }
}
