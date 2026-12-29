package com.fongmi.android.tv.api.danmaku;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java port of {@code uosc_danmaku/sites/youku.lua} (优酷).
 *
 * <p>Youku needs a signed request: the video id comes from {@code openapi.youku.com/v2/videos/show.json},
 * a {@code cna} cookie from {@code log.mmstat.com} and the {@code _m_h5_tk} token from the
 * {@code acs.youku.com} handshake endpoint. Each minute of video is one signed
 * {@code mopen.youku.danmu.list} page.
 */
public final class YoukuSource implements DanmakuSource {

    public static final String ID = "youku";
    public static final String SHOW_API = "https://openapi.youku.com/v2/videos/show.json";
    public static final String CNA_API = "https://log.mmstat.com/eg.js";
    public static final String TK_API = "https://acs.youku.com/h5/mtop.com.youku.aplatform.weakget/1.0/";
    public static final String DANMU_API = "https://acs.youku.com/h5/mopen.youku.danmu.list/1.0/";
    public static final String APP_KEY = "24679788";
    public static final String CLIENT_ID = "53e6cc67237fc59a";
    public static final String PACKAGE = "com.huawei.hwvplayer.youku";
    static final String SECRET = "MkmC9SoIw6xCkSKHhJ7b5D2r51kBiREr";
    static final String USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36"
            + " (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";

    private static final Pattern VID_SHOW = Pattern.compile("/v_show/id_([\\w=]+)");
    private static final Pattern VID_ID = Pattern.compile("id_([\\w=]+)");
    private static final Pattern VID_QUERY = Pattern.compile("[?&]vid=([^&]+)");
    private static final Pattern BRACE_BLOCK = Pattern.compile("\\{.*\\}", Pattern.DOTALL);

    @Override
    public String id() {
        return ID;
    }

    @Override
    public boolean accepts(String query) {
        return DanmakuRequests.matches(query, "v.youku.com");
    }

    @Override
    public List<Comment> fetch(String query, DanmakuHttp http) throws Exception {
        String vid = extractVid(query);
        if (vid == null) return new ArrayList<>();
        double duration = durationOf(vid, http);
        if (duration <= 0) return new ArrayList<>();
        String cna = cna(http);
        if (cna == null || cna.isEmpty()) return new ArrayList<>();
        Map<String, String> tk = tk(http);
        if (tk == null) return new ArrayList<>();

        long mats = (long) Math.floor(duration / 60) + 1;
        if (mats < 1) mats = 1;
        List<DanmakuHttp.Call> calls = new ArrayList<>();
        for (long mat = 0; mat < mats; mat++) calls.add(danmuCall(buildRequest(mat, cna, tk, vid)));
        List<DanmakuHttp.Response> responses = DanmakuRequests.collect(http, calls, 6);
        List<Comment> comments = new ArrayList<>();
        for (DanmakuHttp.Response response : responses) {
            if (response == null || !response.isSuccessful()) continue;
            comments.addAll(parseResponse(response.text()));
        }
        comments.sort((left, right) -> Double.compare(left.time, right.time));
        return comments;
    }

    /** One signed danmu request: {@code {url, data, cookie}}. */
    public static final class Request {
        public final String url;
        public final String data;
        public final String cookie;

        Request(String url, String data, String cookie) {
            this.url = url;
            this.data = data;
            this.cookie = cookie;
        }
    }

    /**
     * {@code youku_make_server_entry}: builds the doubly encoded payload, signs it and assembles the
     * query string. Iteration order of the query parameters is irrelevant to the server.
     */
    public static Request buildRequest(long mat, String cna, Map<String, String> tk, String vid) {
        long now = System.currentTimeMillis();
        JsonObject message = new JsonObject();
        message.addProperty("ctime", now);
        message.addProperty("ctype", 10004);
        message.addProperty("cver", "v1.0");
        message.addProperty("guid", cna);
        message.addProperty("mat", mat);
        message.addProperty("mcount", 1);
        message.addProperty("pid", 0);
        message.addProperty("sver", "3.1.0");
        message.addProperty("type", 1);
        message.addProperty("vid", vid);
        String dataJson = message.toString();
        String msgBase64 = DanmakuBase64.encode(dataJson);
        message.addProperty("msg", msgBase64);
        message.addProperty("sign", md5Hex(msgBase64 + SECRET));
        String dataWrapper = message.toString();

        String tokenRaw = tk.getOrDefault("_m_h5_tk", "");
        String token = tokenRaw.length() > 32 ? tokenRaw.substring(0, 32) : tokenRaw;
        String t = Long.toString(now);

        Map<String, String> params = new LinkedHashMap<>();
        params.put("jsv", "2.5.6");
        params.put("appKey", APP_KEY);
        params.put("t", t);
        params.put("sign", md5Hex(token + "&" + t + "&" + APP_KEY + "&" + dataWrapper));
        params.put("api", "mopen.youku.danmu.list");
        params.put("v", "1.0");
        params.put("type", "originaljson");
        params.put("dataType", "jsonp");
        params.put("timeout", "20000");
        params.put("jsonpIncPrefix", "utility");
        StringBuilder query = new StringBuilder();
        for (Map.Entry<String, String> entry : params.entrySet()) {
            if (query.length() > 0) query.append('&');
            query.append(entry.getKey()).append('=').append(DanmakuRequests.urlEncode(entry.getValue()));
        }
        String cookie = "_m_h5_tk=" + tk.getOrDefault("_m_h5_tk", "")
                + ";_m_h5_tk_enc=" + tk.getOrDefault("_m_h5_tk_enc", "") + ";";
        return new Request(DANMU_API + "?" + query, dataWrapper, cookie);
    }

    static DanmakuHttp.Call danmuCall(Request request) {
        return DanmakuHttp.Call
                .post(request.url, "application/x-www-form-urlencoded", "data=" + DanmakuRequests.urlEncode(request.data))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Referer", "https://v.youku.com")
                .header("User-Agent", USER_AGENT)
                .header("Cookie", request.cookie)
                .timeouts(4000, 20000);
    }

    /** {@code get_vinfos_by_video_id}: duration in seconds. */
    static double durationOf(String vid, DanmakuHttp http) {
        try {
            DanmakuHttp.Response response = http.execute(DanmakuHttp.Call
                    .get(SHOW_API + "?client_id=" + CLIENT_ID + "&video_id=" + DanmakuRequests.urlEncode(vid)
                            + "&package=" + PACKAGE + "&ext=show")
                    .header("User-Agent", USER_AGENT)
                    .timeouts(4000, 12000));
            if (response == null || !response.isSuccessful()) return 0;
            // openapi answers a JSONP wrapper on some edges.
            return DanmakuJson.number(DanmakuJson.object(unwrapJsonp(response.text())), "duration");
        } catch (Exception e) {
            return 0;
        }
    }

    static String cna(DanmakuHttp http) {
        try {
            DanmakuHttp.Response response = http.execute(DanmakuHttp.Call
                    .get(CNA_API)
                    .header("User-Agent", USER_AGENT)
                    .timeouts(4000, 12000));
            if (response == null) return null;
            return parseSetCookieHeaders(response.headers("set-cookie")).get("cna");
        } catch (Exception e) {
            return null;
        }
    }

    static Map<String, String> tk(DanmakuHttp http) {
        try {
            DanmakuHttp.Response response = http.execute(DanmakuHttp.Call
                    .get(TK_API + "?jsv=2.5.1&appKey=" + APP_KEY)
                    .header("User-Agent", USER_AGENT)
                    .timeouts(4000, 12000));
            if (response == null) return null;
            Map<String, String> cookies = parseSetCookieHeaders(response.headers("set-cookie"));
            return cookies.isEmpty() ? null : cookies;
        } catch (Exception e) {
            return null;
        }
    }

    /** {@code parse_set_cookie_headers}: {@code Set-Cookie: k=v; k2=v2} lines into a map. */
    public static Map<String, String> parseSetCookieHeaders(List<String> headers) {
        Map<String, String> cookies = new LinkedHashMap<>();
        if (headers == null) return cookies;
        for (String header : headers) {
            if (header == null) continue;
            for (String part : header.split(";")) {
                int eq = part.indexOf('=');
                if (eq <= 0) continue;
                String key = part.substring(0, eq).trim();
                String value = part.substring(eq + 1).trim();
                if (!key.isEmpty()) cookies.put(key, value);
            }
        }
        return cookies;
    }

    /** {@code extract_episode_url}/{@code get_vinfos_by_video_id} video id extraction. */
    public static String extractVid(String url) {
        if (url == null) return null;
        for (Pattern pattern : new Pattern[]{VID_SHOW, VID_ID}) {
            Matcher matcher = pattern.matcher(url);
            if (matcher.find()) return matcher.group(1);
        }
        Matcher query = VID_QUERY.matcher(url);
        return query.find() ? query.group(1) : null;
    }

    /**
     * {@code youku_parse_response}: the payload nests a JSON document inside {@code data},
     * {@code data.result} or {@code result}; the first brace block is the last resort.
     */
    public static List<Comment> parseResponse(String out) {
        List<Comment> comments = new ArrayList<>();
        JsonObject parsed = unwrap(out);
        if (parsed == null) return comments;
        if ("-1".equals(DanmakuJson.string(parsed, "code"))) return comments;
        JsonArray danmus = null;
        JsonObject data = DanmakuJson.object(parsed, "data");
        if (data != null) danmus = DanmakuJson.array(data, "result");
        if (danmus == null) danmus = DanmakuJson.array(parsed, "result");
        if (danmus == null) return comments;
        for (JsonElement element : danmus) {
            if (element == null || !element.isJsonObject()) continue;
            JsonObject item = element.getAsJsonObject();
            String text = DanmakuJson.string(item, "content");
            if (text.isEmpty()) continue;
            double time = DanmakuJson.number(item, "playat") / 1000.0;
            Integer color = null;
            String properties = DanmakuJson.string(item, "propertis");
            if (!properties.isEmpty()) {
                JsonObject parsedProperties = DanmakuJson.object(properties);
                if (parsedProperties != null) color = DanmakuColor.normalize(DanmakuJson.string(parsedProperties, "color"));
            }
            comments.add(Comment.of(time, Comment.MODE_SCROLL, color, text));
        }
        return comments;
    }

    static JsonObject unwrap(String out) {
        if (out == null || out.isEmpty()) return null;
        JsonElement outer = DanmakuJson.parse(out);
        if (outer != null && outer.isJsonObject()) {
            JsonObject object = outer.getAsJsonObject();
            JsonElement data = object.get("data");
            if (data != null) {
                if (data.isJsonPrimitive()) {
                    JsonObject inner = DanmakuJson.object(data.getAsString());
                    if (inner != null) return inner;
                } else if (data.isJsonObject()) {
                    JsonElement result = data.getAsJsonObject().get("result");
                    if (result != null && result.isJsonPrimitive()) {
                        JsonObject inner = DanmakuJson.object(result.getAsString());
                        if (inner != null) return inner;
                    } else if (result != null && result.isJsonObject()) {
                        return data.getAsJsonObject();
                    }
                }
            } else {
                JsonElement result = object.get("result");
                if (result != null && result.isJsonPrimitive()) {
                    JsonObject inner = DanmakuJson.object(result.getAsString());
                    if (inner != null) return inner;
                } else if (result != null && result.isJsonObject()) {
                    return object;
                }
            }
        }
        Matcher brace = BRACE_BLOCK.matcher(out);
        if (brace.find()) return DanmakuJson.object(brace.group());
        return null;
    }

    /** JSONP wrappers ({@code utility(...)}) are stripped before parsing. */
    static String unwrapJsonp(String body) {
        if (body == null) return "";
        String value = body.trim();
        int start = value.indexOf('(');
        int end = value.lastIndexOf(')');
        if (start >= 0 && end > start && value.startsWith("utility")) return value.substring(start + 1, end);
        return value;
    }

    public static String md5Hex(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("MD5");
            byte[] hash = digest.digest((text == null ? "" : text).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder builder = new StringBuilder(hash.length * 2);
            for (byte value : hash) builder.append(String.format(Locale.ROOT, "%02x", value));
            return builder.toString();
        } catch (Exception e) {
            return "";
        }
    }
}
