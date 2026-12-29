package com.fongmi.android.tv.online;

import android.text.Html;
import android.util.Base64;

import com.fongmi.android.tv.bean.Episode;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.HttpUrl;

/**
 * Douyu / Huya / Douyin live-room resolvers, ported from the streamlink plugins vendored with
 * mpv-Yaozhi 1.0.6 ({@code douyu.py}, {@code huya.py}, {@code douyin.py}). Only the home-page
 * external-link entry reaches this class.
 */
final class LiveResolver {

    private static final String DOUYU_DID = "10000000000000000000000000001501";
    private static final Random RANDOM = new Random();
    private static final Pattern DOUYU_ROOM = Pattern.compile("/(?:topic/)?(\\d+)");
    private static final Pattern HUYA_CONFIG = Pattern.compile("hyPlayerConfig\\s*=\\s*\\{");

    private LiveResolver() {
    }

    static OnlineMediaInfo meta(OnlineMedia.Route route) throws IOException {
        if (OnlineMedia.PLATFORM_DOUYU.equals(route.platform)) return douyuMeta(route);
        if (OnlineMedia.PLATFORM_HUYA.equals(route.platform)) return huyaMeta(route);
        if (OnlineMedia.PLATFORM_DOUYIN.equals(route.platform)) return douyinMeta(route);
        throw new IOException("不支持的直播平台");
    }

    static List<OnlineStream> streams(OnlineMedia.Route route) throws IOException {
        if (OnlineMedia.PLATFORM_DOUYU.equals(route.platform)) return douyuStreams(route);
        if (OnlineMedia.PLATFORM_HUYA.equals(route.platform)) return huyaStreams(route);
        if (OnlineMedia.PLATFORM_DOUYIN.equals(route.platform)) return douyinStreams(route);
        throw new IOException("不支持的直播平台");
    }

    // ---------------------------------------------------------------- Douyu

    private static OnlineMediaInfo douyuMeta(OnlineMedia.Route route) throws IOException {
        String rid = roomId(route.url);
        OnlineMediaInfo info = new OnlineMediaInfo();
        info.playFrom = "斗鱼直播";
        info.title = "斗鱼 " + rid;
        info.episodes.add(Episode.create("直播", route.url));
        try {
            JsonObject room = OnlineHttp.object(OnlineHttp.json("https://www.douyu.com/betard/" + rid, douyuHeaders()), "room");
            if (room != null) {
                if (!OnlineHttp.str(room, "room_name").isEmpty()) info.title = OnlineHttp.str(room, "room_name");
                info.author = OnlineHttp.str(room, "nickname");
                info.cover = OnlineHttp.str(room, "room_pic");
                info.desc = OnlineHttp.str(room, "cate_name");
            }
        } catch (Exception ignored) {
            // Metadata is best effort; the room name falls back to the room id.
        }
        return info;
    }

    private static List<OnlineStream> douyuStreams(OnlineMedia.Route route) throws IOException {
        String rid = roomId(route.url);
        Map<String, String> headers = douyuHeaders();
        JsonObject first = douyuRequest(rid, "0");
        if (first == null) throw new IOException("斗鱼：未获取到直播线路");
        List<OnlineStream> streams = new ArrayList<>();
        JsonArray multirates = OnlineHttp.array(first, "multirates");
        if (multirates == null || multirates.isEmpty()) {
            addDouyuStream(streams, first, "原画", headers);
        } else {
            List<JsonObject> rates = new ArrayList<>();
            for (JsonElement element : multirates) if (element.isJsonObject()) rates.add(element.getAsJsonObject());
            rates.sort((left, right) -> Integer.compare(OnlineHttp.intValue(right, "bit", 0), OnlineHttp.intValue(left, "bit", 0)));
            for (JsonObject rate : rates) {
                if (streams.size() >= 4) break;
                int value = OnlineHttp.intValue(rate, "rate", 0);
                int bit = OnlineHttp.intValue(rate, "bit", 0);
                JsonObject data = value == 0 ? first : douyuRequest(rid, String.valueOf(value));
                if (data != null) addDouyuStream(streams, data, bit > 0 ? bit + "k" : "原画", headers);
            }
        }
        if (streams.isEmpty()) throw new IOException("斗鱼：未获取到可播放线路");
        return streams;
    }

    private static JsonObject douyuRequest(String rid, String rate) throws IOException {
        Map<String, String> headers = douyuHeaders();
        JsonObject encryptionRoot = OnlineHttp.json("https://www.douyu.com/wgapi/livenc/liveweb/websec/getEncryption?did=" + DOUYU_DID, headers);
        if (OnlineHttp.intValue(encryptionRoot, "error", -1) != 0) return null;
        JsonObject encryption = OnlineHttp.object(encryptionRoot, "data");
        if (encryption == null) return null;
        long ts = System.currentTimeMillis() / 1000L;
        String auth = douyuAuth(rid, ts, OnlineHttp.str(encryption, "key"), OnlineHttp.str(encryption, "rand_str"),
                OnlineHttp.intValue(encryption, "enc_time", 0), OnlineHttp.intValue(encryption, "is_special", 0));
        Map<String, String> form = new LinkedHashMap<>();
        form.put("enc_data", OnlineHttp.str(encryption, "enc_data"));
        form.put("tt", String.valueOf(ts));
        form.put("did", DOUYU_DID);
        form.put("auth", auth);
        form.put("cdn", "");
        form.put("rate", rate);
        form.put("hevc", "0");
        form.put("fa", "0");
        form.put("ive", "0");
        JsonObject root = OnlineHttp.parse(OnlineHttp.post("https://www.douyu.com/lapi/live/getH5PlayV1/" + rid, headers, form));
        if (OnlineHttp.intValue(root, "error", -1) != 0) return null;
        return OnlineHttp.object(root, "data");
    }

    private static void addDouyuStream(List<OnlineStream> streams, JsonObject data, String label, Map<String, String> headers) {
        String url = joinUrl(OnlineHttp.str(data, "rtmp_url"), OnlineHttp.str(data, "rtmp_live"));
        if (url.isEmpty()) return;
        streams.add(new OnlineStream(label, label, url, "flv", headers));
    }

    private static String douyuAuth(String rid, long ts, String key, String rand, int encTime, int isSpecial) {
        String suffix = isSpecial == 1 ? "" : rid + ts;
        String value = rand;
        for (int i = 0; i < encTime; i++) value = md5(value + key);
        return md5(value + key + suffix);
    }

    private static Map<String, String> douyuHeaders() {
        Map<String, String> headers = new HashMap<>();
        headers.put("User-Agent", OnlineHttp.UA);
        headers.put("Referer", "https://www.douyu.com/");
        return headers;
    }

    // ---------------------------------------------------------------- Huya

    private static OnlineMediaInfo huyaMeta(OnlineMedia.Route route) throws IOException {
        HuyaConfig config = huyaConfig(route);
        config.info.episodes.add(Episode.create("直播", route.url));
        return config.info;
    }

    private static List<OnlineStream> huyaStreams(OnlineMedia.Route route) throws IOException {
        HuyaConfig config = huyaConfig(route);
        if (config.streams.isEmpty()) throw new IOException("虎牙：未获取到可播放线路");
        return config.streams;
    }

    private static HuyaConfig huyaConfig(OnlineMedia.Route route) throws IOException {
        Map<String, String> headers = new HashMap<>();
        headers.put("User-Agent", OnlineHttp.UA);
        headers.put("Referer", "https://www.huya.com/");
        String streamJson = huyaStreamJson(OnlineHttp.get(route.url, headers));
        if (streamJson == null) throw new IOException("虎牙：页面缺少播放配置");
        JsonObject stream = OnlineHttp.parse(streamJson);
        HuyaConfig config = new HuyaConfig();
        config.info.playFrom = "虎牙直播";
        config.info.title = "虎牙直播";
        JsonArray data = OnlineHttp.array(stream, "data");
        if (data == null || data.isEmpty()) return config;
        JsonObject entry = data.get(0).getAsJsonObject();
        JsonObject live = OnlineHttp.object(entry, "gameLiveInfo");
        if (live != null) {
            if (!OnlineHttp.str(live, "roomName").isEmpty()) config.info.title = OnlineHttp.str(live, "roomName");
            config.info.author = OnlineHttp.str(live, "nick");
        }
        JsonArray list = OnlineHttp.array(entry, "gameStreamInfoList");
        if (list == null) return config;
        JsonArray multi = OnlineHttp.array(stream, "vMultiStreamInfo");
        List<Integer> bitrates = new ArrayList<>();
        if (multi != null) for (JsonElement element : multi) if (element.isJsonObject()) bitrates.add(OnlineHttp.intValue(element.getAsJsonObject(), "iBitRate", 0));
        if (bitrates.isEmpty()) bitrates.add(0);
        Map<String, String> mediaHeaders = new HashMap<>(headers);
        mediaHeaders.put("Origin", "https://www.huya.com");
        for (JsonElement element : list) {
            if (!element.isJsonObject()) continue;
            JsonObject item = element.getAsJsonObject();
            String cdn = OnlineHttp.str(item, "sCdnType");
            String name = OnlineHttp.str(item, "sStreamName");
            String flvUrl = OnlineHttp.str(item, "sFlvUrl");
            String suffix = OnlineHttp.str(item, "sFlvUrlSuffix");
            String anti = Html.fromHtml(OnlineHttp.str(item, "sFlvAntiCode"), Html.FROM_HTML_MODE_LEGACY).toString();
            Map<String, String> query = parseQuery(anti);
            for (int bit : bitrates) {
                Map<String, String> params = huyaParams(query.getOrDefault("fm", ""), query.getOrDefault("fs", ""),
                        query.getOrDefault("ctype", "huya_live"), query.getOrDefault("wsTime", ""), name, bit);
                String base = joinUrl(flvUrl, name + "." + suffix);
                String label = ((cdn.isEmpty() ? "" : cdn + " ") + (bit == 0 ? "原画" : bit + "k")).trim();
                config.streams.add(new OnlineStream("huya_" + cdn.toLowerCase(Locale.ROOT) + "_" + bit, label,
                        base + "?" + encodeQuery(params), "flv", mediaHeaders));
            }
        }
        return config;
    }

    private static String huyaStreamJson(String html) {
        Matcher marker = HUYA_CONFIG.matcher(html);
        if (!marker.find()) return null;
        int start = html.indexOf('{', marker.start());
        if (start < 0) return null;
        String config = balanced(html, start);
        if (config == null) return null;
        JsonObject root = OnlineHttp.parse(config);
        if (!root.has("stream")) return null;
        JsonElement stream = root.get("stream");
        if (stream.isJsonObject()) return stream.toString();
        if (stream.isJsonPrimitive() && stream.getAsJsonPrimitive().isString()) {
            try {
                return new String(Base64.decode(stream.getAsString(), Base64.DEFAULT), StandardCharsets.UTF_8);
            } catch (Exception e) {
                return null;
            }
        }
        return null;
    }

    private static String balanced(String text, int start) {
        int depth = 0;
        boolean inString = false;
        boolean escape = false;
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inString) {
                if (escape) escape = false;
                else if (c == '\\') escape = true;
                else if (c == '"') inString = false;
                continue;
            }
            if (c == '"') inString = true;
            else if (c == '{') depth++;
            else if (c == '}') {
                depth--;
                if (depth == 0) return text.substring(start, i + 1);
            }
        }
        return null;
    }

    private static Map<String, String> huyaParams(String fm, String fs, String ctype, String wsTime, String streamName, int bitrate) {
        int uid = 12340000 + RANDOM.nextInt(10000);
        long convertUid = (((long) uid << 8) | (uid >>> 24)) & 0xFFFFFFFFL;
        long timestamp = System.currentTimeMillis();
        long seqid = uid + timestamp;
        String prefix = "";
        try {
            String decoded = new String(Base64.decode(URLDecoder.decode(fm, "UTF-8"), Base64.DEFAULT), StandardCharsets.UTF_8);
            int index = decoded.indexOf('_');
            prefix = index >= 0 ? decoded.substring(0, index) : decoded;
        } catch (Exception ignored) {
            // A malformed fm only weakens the signature; the request is still attempted.
        }
        String hash = md5(seqid + "|" + ctype + "|100");
        String secret = md5(prefix + "_" + convertUid + "_" + streamName + "_" + hash + "_" + wsTime);
        Map<String, String> params = new LinkedHashMap<>();
        params.put("wsSecret", secret);
        params.put("wsTime", wsTime);
        params.put("ctype", ctype);
        params.put("fs", fs);
        params.put("seqid", String.valueOf(seqid));
        params.put("u", String.valueOf(convertUid));
        params.put("sdk_sid", String.valueOf(timestamp));
        params.put("ratio", String.valueOf(bitrate));
        params.put("t", "100");
        params.put("ver", "1");
        params.put("sv", "2401090219");
        params.put("codec", "264");
        return params;
    }

    private static final class HuyaConfig {
        final OnlineMediaInfo info = new OnlineMediaInfo();
        final List<OnlineStream> streams = new ArrayList<>();
    }

    // ---------------------------------------------------------------- Douyin

    private static OnlineMediaInfo douyinMeta(OnlineMedia.Route route) throws IOException {
        DouyinConfig config = douyinConfig(route);
        config.info.episodes.add(Episode.create("直播", config.liveUrl));
        return config.info;
    }

    private static List<OnlineStream> douyinStreams(OnlineMedia.Route route) throws IOException {
        DouyinConfig config = douyinConfig(route);
        if (config.streams.isEmpty()) throw new IOException("抖音：直播间未开播或没有可用线路");
        return config.streams;
    }

    private static DouyinConfig douyinConfig(OnlineMedia.Route route) throws IOException {
        String liveUrl = route.url;
        if (OnlineMedia.KIND_DOUYIN_SHARE.equals(route.kind)) {
            String location = OnlineHttp.location(route.url, douyinHeaders("https://www.douyin.com/"));
            if (location == null || !location.contains("live.douyin.com")) throw new IOException("该抖音分享链接不是直播间");
            liveUrl = location;
        }
        Map<String, String> headers = douyinHeaders(liveUrl);
        headers.put("Cookie", "__ac_nonce=" + randomHex(21));
        String html = OnlineHttp.get(liveUrl, headers);
        DouyinConfig config = new DouyinConfig();
        config.liveUrl = liveUrl;
        config.info.playFrom = "抖音直播";
        Map<String, String> mediaHeaders = new HashMap<>();
        mediaHeaders.put("User-Agent", OnlineHttp.UA);
        mediaHeaders.put("Referer", liveUrl);
        Matcher flv = Pattern.compile("flv_pull_url\"\\s*:\\s*\\{([^}]*)}").matcher(html);
        if (flv.find()) {
            Matcher item = Pattern.compile("\"([^\"]+)\"\\s*:\\s*\"(https?:[^\"]+)\"").matcher(flv.group(1));
            while (item.find()) {
                String quality = item.group(1);
                config.streams.add(new OnlineStream(quality, douyinLabel(quality), unescapeUrl(item.group(2)), "flv", mediaHeaders));
            }
        }
        config.info.title = firstMatch(html, "\"title\"\\s*:\\s*\"([^\"]{1,120})\"");
        config.info.author = firstMatch(html, "\"nickname\"\\s*:\\s*\"([^\"]{1,80})\"");
        if (config.info.title.isEmpty()) config.info.title = "抖音直播";
        return config;
    }

    private static Map<String, String> douyinHeaders(String referer) {
        Map<String, String> headers = new HashMap<>();
        headers.put("User-Agent", OnlineHttp.UA);
        if (referer != null && !referer.isEmpty()) headers.put("Referer", referer);
        return headers;
    }

    private static String douyinLabel(String quality) {
        switch (quality.toLowerCase(Locale.ROOT)) {
            case "full_hd1": return "超清";
            case "hd1": return "高清";
            case "sd1": case "sd2": return "标清";
            default: return quality;
        }
    }

    private static final class DouyinConfig {
        String liveUrl = "";
        final OnlineMediaInfo info = new OnlineMediaInfo();
        final List<OnlineStream> streams = new ArrayList<>();
    }

    // ---------------------------------------------------------------- helpers

    private static String roomId(String url) throws IOException {
        HttpUrl parsed = HttpUrl.parse(url);
        if (parsed == null) throw new IOException("无法识别直播地址");
        Matcher matcher = DOUYU_ROOM.matcher(parsed.encodedPath());
        if (!matcher.find()) throw new IOException("无法识别直播间号");
        return matcher.group(1);
    }

    private static String joinUrl(String base, String path) {
        if (base == null) base = "";
        if (path == null) path = "";
        if (base.isEmpty()) return path;
        if (path.isEmpty()) return base;
        if (base.endsWith("/") && path.startsWith("/")) return base + path.substring(1);
        if (!base.endsWith("/") && !path.startsWith("/")) return base + "/" + path;
        return base + path;
    }

    private static Map<String, String> parseQuery(String value) {
        Map<String, String> result = new LinkedHashMap<>();
        if (value == null || value.isEmpty()) return result;
        for (String field : value.split("&")) {
            int index = field.indexOf('=');
            if (index <= 0) continue;
            try {
                result.put(URLDecoder.decode(field.substring(0, index), "UTF-8"), URLDecoder.decode(field.substring(index + 1), "UTF-8"));
            } catch (Exception ignored) {
            }
        }
        return result;
    }

    private static String encodeQuery(Map<String, String> params) {
        StringBuilder builder = new StringBuilder();
        for (Map.Entry<String, String> entry : params.entrySet()) {
            if (builder.length() > 0) builder.append('&');
            try {
                builder.append(URLEncoder.encode(entry.getKey(), "UTF-8")).append('=').append(URLEncoder.encode(entry.getValue(), "UTF-8"));
            } catch (Exception ignored) {
            }
        }
        return builder.toString();
    }

    private static String unescapeUrl(String value) {
        return value.replace("\\u0026", "&").replace("\\/", "/");
    }

    private static String firstMatch(String text, String regex) {
        Matcher matcher = Pattern.compile(regex).matcher(text);
        return matcher.find() ? matcher.group(1) : "";
    }

    private static String randomHex(int length) {
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < length; i++) builder.append(Character.forDigit(RANDOM.nextInt(16), 16));
        return builder.toString();
    }

    static String md5(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("MD5");
            byte[] bytes = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder builder = new StringBuilder();
            for (byte b : bytes) builder.append(String.format(Locale.ROOT, "%02x", b));
            return builder.toString();
        } catch (Exception e) {
            return Integer.toHexString(value.hashCode());
        }
    }
}
