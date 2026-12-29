package com.fongmi.android.tv.api.danmaku;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java port of {@code uosc_danmaku/sites/iqiyi.lua} (爱奇艺).
 *
 * <p>{@code pcw-api.iq.com/api/decode} turns the page id into a tvid, the baseinfo endpoint gives
 * the duration, and the timeline is sliced into five minute {@code cmts.iqiyi.com/bullet/*.z}
 * segments. Each segment is a (possibly compressed) {@code <bulletInfo>} document; comments are
 * sampled with the script's density step.
 */
public final class IqiyiSource implements DanmakuSource {

    public static final String ID = "iqiyi";
    public static final String DECODE_API = "https://pcw-api.iq.com/api/decode/";
    public static final String BASEINFO_API = "https://pcw-api.iqiyi.com/video/video/baseinfo/";
    public static final String BULLET_API = "https://cmts.iqiyi.com/bullet/";
    public static final int SECONDS_PER_SEGMENT = 300;
    static final String USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36"
            + " (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";

    private static final Pattern PAGE_ID = Pattern.compile("v_(\\w+)");
    private static final Pattern BULLET_INFO = Pattern.compile("<bulletInfo[^>]*>(.*?)</bulletInfo>", Pattern.DOTALL);

    @Override
    public String id() {
        return ID;
    }

    @Override
    public boolean accepts(String query) {
        return DanmakuRequests.matches(query, "iqiyi.com");
    }

    @Override
    public List<Comment> fetch(String query, DanmakuHttp http) throws Exception {
        String pageId = pageId(query);
        if (pageId == null) return new ArrayList<>();
        String tvid = decodeTvid(pageId, http);
        if (tvid == null) return new ArrayList<>();
        JsonObject info = videoInfo(tvid, http);
        if (info == null) return new ArrayList<>();
        double duration = DanmakuJson.number(info, "durationSec");
        if (duration <= 0) return new ArrayList<>();
        String albumId = DanmakuJson.string(info, "albumId");
        String categoryId = DanmakuJson.string(info, "channelId");
        if (categoryId.isEmpty()) categoryId = DanmakuJson.string(info, "categoryId");

        List<String> segments = segmentUrls(tvid, albumId, categoryId, (int) Math.ceil(duration / SECONDS_PER_SEGMENT));
        List<DanmakuHttp.Call> calls = new ArrayList<>();
        for (String segment : segments) {
            calls.add(DanmakuHttp.Call.get(segment)
                    .header("User-Agent", USER_AGENT)
                    .header("Accept", "*/*")
                    .header("Referer", query)
                    .timeouts(4000, 15000));
        }
        List<DanmakuHttp.Response> responses = DanmakuRequests.collect(http, calls, 6);
        List<Comment> comments = new ArrayList<>();
        for (DanmakuHttp.Response response : responses) {
            if (response == null || !response.isSuccessful()) continue;
            String body = decodeBody(response.body);
            if (body == null || body.isEmpty() || !body.contains("<")) continue;
            comments.addAll(parseBulletins(body, segments.size()));
        }
        comments.sort((left, right) -> Double.compare(left.time, right.time));
        return comments;
    }

    /** Decodes a segment body, handling the gzip/zlib/zip containers transparently. */
    static String decodeBody(byte[] body) {
        byte[] decoded = InflateUtil.decompress(body);
        return decoded == null ? null : new String(decoded, StandardCharsets.UTF_8);
    }

    /** {@code get_tvid_from_url}: the {@code v_…} page id. */
    public static String pageId(String url) {
        if (url == null) return null;
        Matcher matcher = PAGE_ID.matcher(url);
        return matcher.find() ? matcher.group(1) : null;
    }

    static String decodeTvid(String pageId, DanmakuHttp http) {
        try {
            DanmakuHttp.Response response = http.execute(DanmakuHttp.Call
                    .get(DECODE_API + pageId + "?platformId=3&modeCode=intl&langCode=sg")
                    .header("User-Agent", USER_AGENT)
                    .timeouts(4000, 12000));
            if (response == null || !response.isSuccessful()) return null;
            return parseTvid(response.text());
        } catch (Exception e) {
            return null;
        }
    }

    /** The decode endpoint answers a bare number or a string. */
    public static String parseTvid(String json) {
        JsonObject root = DanmakuJson.object(json);
        if (root == null || !root.has("data") || root.get("data").isJsonNull()) return null;
        JsonElement data = root.get("data");
        if (data.isJsonPrimitive() && data.getAsJsonPrimitive().isNumber()) {
            return String.format(java.util.Locale.ROOT, "%.0f", data.getAsDouble());
        }
        try {
            String value = data.getAsString().trim();
            return value.isEmpty() ? null : value;
        } catch (Exception e) {
            return null;
        }
    }

    static JsonObject videoInfo(String tvid, DanmakuHttp http) {
        try {
            DanmakuHttp.Response response = http.execute(DanmakuHttp.Call
                    .get(BASEINFO_API + tvid)
                    .header("User-Agent", USER_AGENT)
                    .timeouts(4000, 12000));
            if (response == null || !response.isSuccessful()) return null;
            return DanmakuJson.object(DanmakuJson.object(response.text()), "data");
        } catch (Exception e) {
            return null;
        }
    }

    /** {@code process_iqiyi_with_tvid}: one url per five minute page. */
    public static List<String> segmentUrls(String tvid, String albumId, String categoryId, int pages) {
        List<String> urls = new ArrayList<>();
        if (tvid == null || tvid.isEmpty()) return urls;
        String part1 = tvid.length() >= 4 ? tvid.substring(tvid.length() - 4, tvid.length() - 2) : "";
        String part2 = tvid.length() >= 2 ? tvid.substring(tvid.length() - 2) : tvid;
        for (int page = 1; page <= Math.max(1, pages); page++) {
            StringBuilder query = new StringBuilder("?rn=0.0123456789123456&business=danmu&is_iqiyi=true&is_video_page=true")
                    .append("&tvid=").append(DanmakuRequests.urlEncode(tvid));
            if (albumId != null && !albumId.isEmpty()) query.append("&albumid=").append(DanmakuRequests.urlEncode(albumId));
            if (categoryId != null && !categoryId.isEmpty()) query.append("&categoryid=").append(DanmakuRequests.urlEncode(categoryId));
            query.append("&qypid=01010021010000000000");
            urls.add(BULLET_API + part1 + "/" + part2 + "/" + tvid + "_300_" + page + ".z" + query);
        }
        return urls;
    }

    /**
     * {@code parse_xml_and_append}: prefers per-{@code bulletInfo} records (so a missing colour
     * cannot shift the rest), falls back to flat tag lists, and samples with the script's step.
     */
    public static List<Comment> parseBulletins(String xml, int totalFiles) {
        List<Comment> comments = new ArrayList<>();
        if (xml == null || xml.isEmpty()) return comments;
        List<String> texts = new ArrayList<>();
        List<String> times = new ArrayList<>();
        List<String> colors = new ArrayList<>();
        Matcher blocks = BULLET_INFO.matcher(xml);
        while (blocks.find()) {
            String entry = blocks.group(1);
            String text = firstTag(entry, "content");
            if (text == null) continue;
            texts.add(text);
            times.add(firstTag(entry, "showTime"));
            colors.add(firstTag(entry, "color"));
        }
        if (texts.isEmpty()) {
            texts = extractTags(xml, "content");
            times = extractTags(xml, "showTime");
            colors = extractTags(xml, "color");
            // Legacy fragments cannot associate a partial colour list; keep colours missing.
            if (colors.size() != texts.size()) colors = new ArrayList<>();
        }
        if (texts.isEmpty()) return comments;

        int step = (int) Math.ceil(texts.size() * (double) Math.max(1, totalFiles) / 10000.0);
        if (step < 1) step = 1;
        for (int i = 0; i < texts.size(); i += step) {
            double time = 0;
            try {
                time = Double.parseDouble(times.size() > i && times.get(i) != null ? times.get(i).trim() : "0");
            } catch (Exception ignored) {
                time = 0;
            }
            String raw = colors.size() > i ? colors.get(i) : null;
            Integer color = raw == null ? null : DanmakuColor.normalize(raw, true);
            String text = texts.get(i);
            if (text != null && !text.isEmpty()) comments.add(Comment.of(time, Comment.MODE_SCROLL, color, text));
        }
        return comments;
    }

    static List<String> extractTags(String xml, String tag) {
        List<String> values = new ArrayList<>();
        if (xml == null) return values;
        Matcher matcher = Pattern.compile("<" + tag + ">(.*?)</" + tag + ">", Pattern.DOTALL).matcher(xml);
        while (matcher.find()) values.add(matcher.group(1));
        return values;
    }

    private static String firstTag(String xml, String tag) {
        List<String> values = extractTags(xml, tag);
        return values.isEmpty() ? null : values.get(0);
    }
}
