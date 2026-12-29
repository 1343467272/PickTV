package com.fongmi.android.tv.online;

import com.fongmi.android.tv.bean.Episode;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.HttpUrl;

/**
 * Bilibili webpage resolver: BV/av videos, bangumi {@code ep}/{@code ss}/{@code md} seasons, and
 * live rooms. Ported from mpv-Yaozhi's {@code resolve_bilibili.py} and the vendored streamlink
 * {@code bilibili.py} plugin, using Bilibili's public JSON APIs so no Python/yt-dlp runtime is
 * needed. Reached only from the home-page external-link entry.
 */
final class BilibiliResolver {

    private static final String LIVE_API = "https://api.live.bilibili.com";
    private static final String WEB_API = "https://api.bilibili.com";
    private static final Pattern VIDEO_TOKEN = Pattern.compile("/video/(BV[A-Za-z0-9]+|av\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern BANGUMI_TOKEN = Pattern.compile("/bangumi/play/(ep|ss|md)(\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Map<Integer, String> LIVE_QN_LABELS = Map.of(
            30000, "杜比", 20000, "4K", 15000, "2K", 10000, "原画", 400, "蓝光", 250, "超清", 150, "高清", 80, "流畅");

    private BilibiliResolver() {
    }

    static OnlineMediaInfo meta(OnlineMedia.Route route) throws IOException {
        if (OnlineMedia.KIND_BILIBILI_LIVE.equals(route.kind)) return liveMeta(route);
        if (OnlineMedia.KIND_BILIBILI_SHORT.equals(route.kind)) {
            String target = OnlineHttp.location(route.url, headers());
            OnlineMedia.Route resolved = OnlineMedia.classify(target);
            if (resolved == null) throw new IOException("b23.tv 短链接无法识别");
            return meta(resolved);
        }
        return BANGUMI_TOKEN.matcher(HttpUrl.parse(route.url).encodedPath()).find() ? bangumiMeta(route) : videoMeta(route);
    }

    static List<OnlineStream> streams(OnlineMedia.Route route) throws IOException {
        if (OnlineMedia.KIND_BILIBILI_LIVE.equals(route.kind)) return liveStreams(route);
        if (OnlineMedia.KIND_BILIBILI_SHORT.equals(route.kind)) {
            String target = OnlineHttp.location(route.url, headers());
            OnlineMedia.Route resolved = OnlineMedia.classify(target);
            if (resolved == null) throw new IOException("b23.tv 短链接无法识别");
            return streams(resolved);
        }
        return BANGUMI_TOKEN.matcher(HttpUrl.parse(route.url).encodedPath()).find() ? bangumiStreams(route) : videoStreams(route);
    }

    // ---------------------------------------------------------------- video

    private static OnlineMediaInfo videoMeta(OnlineMedia.Route route) throws IOException {
        JsonObject view = view(route.url);
        JsonObject data = OnlineHttp.object(view, "data");
        if (data == null) throw new IOException("B站视频信息为空");
        String bvid = OnlineHttp.str(data, "bvid");
        OnlineMediaInfo info = new OnlineMediaInfo();
        info.playFrom = "B站视频";
        info.title = OnlineHttp.str(data, "title");
        info.cover = OnlineHttp.str(data, "pic");
        info.author = ownerName(data);
        info.desc = OnlineHttp.str(data, "desc");
        String episode = pageName(data, route.url);
        info.episodes.add(Episode.create(episode, canonicalVideo(bvid, route.url)));
        if (info.title.isEmpty()) info.title = bvid;
        return info;
    }

    private static List<OnlineStream> videoStreams(OnlineMedia.Route route) throws IOException {
        JsonObject view = view(route.url);
        JsonObject data = OnlineHttp.object(view, "data");
        if (data == null) throw new IOException("B站视频信息为空");
        String bvid = OnlineHttp.str(data, "bvid");
        String aid = OnlineHttp.str(data, "aid");
        String cid = pageCid(data, route.url);
        return playUrls("/x/player/playurl", playParams(bvid, aid, cid, null), "data");
    }

    private static JsonObject view(String url) throws IOException {
        String token = videoToken(url);
        Map<String, String> params = new LinkedHashMap<>();
        if (token.toLowerCase(Locale.ROOT).startsWith("bv")) params.put("bvid", token);
        else params.put("aid", token.substring(2));
        return request(WEB_API + "/x/web-interface/view", params);
    }

    private static String pageCid(JsonObject data, String url) throws IOException {
        JsonArray pages = OnlineHttp.array(data, "pages");
        if (pages == null || pages.isEmpty()) return OnlineHttp.str(data, "cid");
        int index = pageIndex(url);
        JsonObject page = pages.get(Math.min(Math.max(index, 1), pages.size()) - 1).getAsJsonObject();
        return OnlineHttp.str(page, "cid");
    }

    private static String pageName(JsonObject data, String url) {
        JsonArray pages = OnlineHttp.array(data, "pages");
        if (pages == null || pages.size() <= 1) return "正片";
        JsonObject page = pages.get(Math.min(Math.max(pageIndex(url), 1), pages.size()) - 1).getAsJsonObject();
        String part = OnlineHttp.str(page, "part");
        return part.isEmpty() ? "P" + pageIndex(url) : part;
    }

    private static String canonicalVideo(String bvid, String url) {
        int index = pageIndex(url);
        return "https://www.bilibili.com/video/" + bvid + (index > 1 ? "?p=" + index : "");
    }

    private static int pageIndex(String url) {
        try {
            HttpUrl parsed = HttpUrl.parse(url);
            if (parsed == null) return 1;
            String value = parsed.queryParameter("p");
            return value == null ? 1 : Math.max(1, Integer.parseInt(value));
        } catch (Exception e) {
            return 1;
        }
    }

    // ---------------------------------------------------------------- bangumi

    private static OnlineMediaInfo bangumiMeta(OnlineMedia.Route route) throws IOException {
        JsonObject season = season(route.url);
        OnlineMediaInfo info = new OnlineMediaInfo();
        info.playFrom = "B站番剧";
        info.title = OnlineHttp.str(season, "title");
        info.cover = OnlineHttp.str(season, "cover");
        info.desc = OnlineHttp.str(season, "evaluate");
        JsonArray episodes = OnlineHttp.array(season, "episodes");
        if (episodes != null) for (JsonElement element : episodes) {
            if (!element.isJsonObject()) continue;
            JsonObject item = element.getAsJsonObject();
            String id = OnlineHttp.str(item, "id");
            if (id.isEmpty()) continue;
            String name = OnlineHttp.str(item, "long_title");
            if (name.isEmpty()) name = OnlineHttp.str(item, "title");
            info.episodes.add(Episode.create(name.isEmpty() ? "EP" + id : name, "https://www.bilibili.com/bangumi/play/ep" + id));
        }
        if (info.episodes.isEmpty()) throw new IOException("B站番剧没有可用剧集");
        if (info.title.isEmpty()) info.title = "B站番剧";
        return info;
    }

    private static List<OnlineStream> bangumiStreams(OnlineMedia.Route route) throws IOException {
        JsonObject season = season(route.url);
        String epId = bangumiToken(route.url);
        JsonObject episode = null;
        JsonArray episodes = OnlineHttp.array(season, "episodes");
        if (episodes != null) for (JsonElement element : episodes) {
            if (!element.isJsonObject()) continue;
            if (OnlineHttp.str(element.getAsJsonObject(), "id").equals(epId)) {
                episode = element.getAsJsonObject();
                break;
            }
        }
        if (episode == null) throw new IOException("B站番剧未找到对应剧集");
        String aid = OnlineHttp.str(episode, "aid");
        String cid = OnlineHttp.str(episode, "cid");
        return playUrls("/pgc/player/web/playurl", playParams(null, aid, cid, epId), "result");
    }

    private static JsonObject season(String url) throws IOException {
        String token = bangumiToken(url);
        String kind = kindOf(url);
        String id = token;
        if ("md".equals(kind)) {
            JsonObject review = request(WEB_API + "/pgc/review/user", Map.of("media_id", id));
            JsonObject media = OnlineHttp.object(OnlineHttp.object(review, "result"), "media");
            String seasonId = OnlineHttp.str(media, "season_id");
            if (seasonId.isEmpty()) throw new IOException("B站番剧 media 未关联 season");
            id = seasonId;
            kind = "ss";
        }
        Map<String, String> params = new LinkedHashMap<>();
        if ("ss".equals(kind)) params.put("season_id", id);
        else params.put("ep_id", id);
        JsonObject root = request(WEB_API + "/pgc/view/web/season", params);
        JsonObject result = OnlineHttp.object(root, "result");
        if (result == null) result = OnlineHttp.object(root, "data");
        if (result == null) throw new IOException("B站番剧信息为空");
        return result;
    }

    private static String kindOf(String url) {
        Matcher matcher = BANGUMI_TOKEN.matcher(HttpUrl.parse(url).encodedPath());
        return matcher.find() ? matcher.group(1).toLowerCase(Locale.ROOT) : "ep";
    }

    private static String bangumiToken(String url) {
        Matcher matcher = BANGUMI_TOKEN.matcher(HttpUrl.parse(url).encodedPath());
        return matcher.find() ? matcher.group(2) : "";
    }

    // ---------------------------------------------------------------- live

    private static OnlineMediaInfo liveMeta(OnlineMedia.Route route) throws IOException {
        long roomId = liveRoomId(route.url);
        OnlineMediaInfo info = new OnlineMediaInfo();
        info.playFrom = "B站直播";
        info.title = "B站直播 " + roomId;
        info.episodes.add(Episode.create("直播", "https://live.bilibili.com/" + roomId));
        try {
            JsonObject room = request(LIVE_API + "/room/v1/Room/get_info", Map.of("room_id", String.valueOf(roomId)));
            JsonObject data = OnlineHttp.object(room, "data");
            if (data != null) {
                if (!OnlineHttp.str(data, "title").isEmpty()) info.title = OnlineHttp.str(data, "title");
                info.author = OnlineHttp.str(data, "uname");
                info.cover = OnlineHttp.str(data, "user_cover");
                info.desc = OnlineHttp.str(data, "area_name");
            }
        } catch (Exception ignored) {
        }
        return info;
    }

    private static List<OnlineStream> liveStreams(OnlineMedia.Route route) throws IOException {
        long roomId = liveRoomId(route.url);
        String canonical = "https://live.bilibili.com/" + roomId;
        Map<String, String> headers = new HashMap<>();
        headers.put("User-Agent", OnlineHttp.UA);
        headers.put("Referer", canonical);
        Map<String, String> params = livePlayParams(roomId, 10000);
        JsonObject root = request(LIVE_API + "/xlive/web-room/v2/index/getRoomPlayInfo", params);
        JsonObject playurl = livePlayurl(OnlineHttp.object(root, "data"));
        if (playurl == null) throw new IOException("B站直播未开播或没有可用线路");
        Map<Integer, String> descriptions = liveQualityDescriptions(playurl);
        JsonArray stream = OnlineHttp.array(playurl, "stream");
        if (stream == null) throw new IOException("B站直播没有可用线路");
        List<Candidate> candidates = new ArrayList<>();
        for (JsonElement element : stream) {
            if (!element.isJsonObject()) continue;
            JsonObject item = element.getAsJsonObject();
            String protocol = OnlineHttp.str(item, "protocol_name");
            JsonArray formats = OnlineHttp.array(item, "format");
            if (formats == null) continue;
            for (JsonElement formatElement : formats) {
                if (!formatElement.isJsonObject()) continue;
                JsonObject format = formatElement.getAsJsonObject();
                String formatName = OnlineHttp.str(format, "format_name");
                JsonArray codecs = OnlineHttp.array(format, "codec");
                if (codecs == null) continue;
                for (JsonElement codecElement : codecs) {
                    if (!codecElement.isJsonObject()) continue;
                    JsonObject codec = codecElement.getAsJsonObject();
                    String codecName = OnlineHttp.str(codec, "codec_name");
                    String base = OnlineHttp.str(codec, "base_url");
                    if (base.isEmpty()) continue;
                    JsonArray urls = OnlineHttp.array(codec, "url_info");
                    if (urls == null || urls.isEmpty()) continue;
                    // One CDN host per codec is enough; the others are failover duplicates.
                    JsonObject urlInfo = urls.get(0).getAsJsonObject();
                    String host = OnlineHttp.str(urlInfo, "host");
                    if (host.isEmpty()) continue;
                    int qn = OnlineHttp.intValue(codec, "current_qn", 0);
                    String label = descriptions.getOrDefault(qn, LIVE_QN_LABELS.getOrDefault(qn, "直播画质"));
                    if (!codecName.isEmpty() && !label.toLowerCase(Locale.ROOT).contains(codecName.toLowerCase(Locale.ROOT))) {
                        label += " · " + codecName.toUpperCase(Locale.ROOT);
                    }
                    String url = host + base + OnlineHttp.str(urlInfo, "extra");
                    String type = "http_hls".equals(protocol) ? "hls" : "flv";
                    candidates.add(new Candidate(liveRank(protocol, formatName, codecName),
                            new OnlineStream("qn:" + qn, label, url, type, headers)));
                }
            }
        }
        if (candidates.isEmpty()) throw new IOException("B站直播没有可用线路");
        candidates.sort((left, right) -> Integer.compare(right.rank, left.rank));
        List<OnlineStream> streams = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Candidate candidate : candidates) {
            if (streams.size() >= 6) break;
            if (!seen.add(candidate.stream.url)) continue;
            streams.add(candidate.stream);
        }
        return streams;
    }

    /** H.264 first, then HLS, then fmp4/ts over flv: the most reliably decodable line wins. */
    private static int liveRank(String protocol, String format, String codec) {
        int rank = 0;
        if ("avc".equalsIgnoreCase(codec)) rank += 100;
        if ("http_hls".equals(protocol)) rank += 20;
        else if ("http_stream".equals(protocol)) rank += 12;
        if ("fmp4".equals(format)) rank += 10;
        else if ("ts".equals(format)) rank += 8;
        return rank;
    }

    private static final class Candidate {
        final int rank;
        final OnlineStream stream;

        Candidate(int rank, OnlineStream stream) {
            this.rank = rank;
            this.stream = stream;
        }
    }

    private static long liveRoomId(String url) throws IOException {
        HttpUrl parsed = HttpUrl.parse(url);
        if (parsed == null) throw new IOException("无法识别 B站直播间");
        Matcher matcher = Pattern.compile("^/([A-Za-z0-9_-]+)").matcher(parsed.encodedPath());
        if (!matcher.find()) throw new IOException("无法识别 B站直播间");
        String token = matcher.group(1);
        if (token.matches("\\d+")) return Long.parseLong(token);
        JsonObject root = request(LIVE_API + "/room/v1/Room/room_init", Map.of("id", token));
        JsonObject data = OnlineHttp.object(root, "data");
        long roomId = data == null ? 0 : OnlineHttp.intValue(data, "room_id", 0);
        if (roomId <= 0) throw new IOException("B站直播间不存在");
        return roomId;
    }

    private static Map<String, String> livePlayParams(long roomId, int qn) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("room_id", String.valueOf(roomId));
        params.put("protocol", "0,1");
        params.put("format", "0,1,2");
        params.put("codec", "0,1,2");
        params.put("qn", String.valueOf(qn));
        params.put("platform", "web");
        params.put("ptype", "8");
        return params;
    }

    private static JsonObject livePlayurl(JsonObject data) {
        if (data == null) return null;
        JsonObject info = OnlineHttp.object(data, "playurl_info");
        return info == null ? null : OnlineHttp.object(info, "playurl");
    }

    private static Map<Integer, String> liveQualityDescriptions(JsonObject playurl) {
        Map<Integer, String> result = new HashMap<>();
        JsonArray descriptions = OnlineHttp.array(playurl, "g_qn_desc");
        if (descriptions == null) return result;
        for (JsonElement element : descriptions) {
            if (!element.isJsonObject()) continue;
            JsonObject item = element.getAsJsonObject();
            int qn = OnlineHttp.intValue(item, "qn", 0);
            String label = OnlineHttp.str(item, "desc");
            JsonObject media = OnlineHttp.object(item, "media_base_desc");
            if (media != null) {
                JsonObject detail = OnlineHttp.object(media, "detail_desc");
                if (detail != null && !OnlineHttp.str(detail, "desc").isEmpty()) label = OnlineHttp.str(detail, "desc");
            }
            if (qn > 0 && !label.isEmpty()) result.put(qn, label);
        }
        return result;
    }

    // ---------------------------------------------------------------- shared

    private static List<OnlineStream> playUrls(String path, Map<String, String> params, String container) throws IOException {
        JsonObject root = request(WEB_API + path, params);
        JsonObject payload = OnlineHttp.object(root, container);
        if (payload == null) payload = OnlineHttp.object(root, "data");
        if (payload == null) throw new IOException("B站没有返回播放地址");
        List<OnlineStream> streams = new ArrayList<>();
        JsonArray durl = OnlineHttp.array(payload, "durl");
        if (durl != null) for (JsonElement element : durl) {
            if (!element.isJsonObject()) continue;
            String url = OnlineHttp.str(element.getAsJsonObject(), "url");
            if (!url.isEmpty()) streams.add(new OnlineStream(String.valueOf(streams.size()), "线路 " + (streams.size() + 1), url, "mp4", headers()));
        }
        if (streams.isEmpty()) throw new IOException("B站没有可播放的直链（可能需要登录 Cookie）");
        return streams;
    }

    private static Map<String, String> playParams(String bvid, String aid, String cid, String epId) {
        Map<String, String> params = new LinkedHashMap<>();
        if (bvid != null && !bvid.isEmpty()) {
            params.put("bvid", bvid);
            // The html5 playurl endpoint still serves an anonymous merged MP4 without WBI signing.
            params.put("platform", "html5");
            params.put("high_quality", "1");
        }
        if (aid != null && !aid.isEmpty()) params.put("avid", aid);
        params.put("cid", cid);
        if (epId != null && !epId.isEmpty()) params.put("ep_id", epId);
        params.put("qn", "64");
        params.put("fnval", "1");
        params.put("fourk", "1");
        return params;
    }

    private static JsonObject request(String url, Map<String, String> params) throws IOException {
        HttpUrl.Builder builder = HttpUrl.parse(url).newBuilder();
        if (params != null) for (Map.Entry<String, String> entry : params.entrySet()) builder.addQueryParameter(entry.getKey(), entry.getValue());
        JsonObject root = OnlineHttp.parse(OnlineHttp.get(builder.build().toString(), headers()));
        int code = OnlineHttp.intValue(root, "code", 0);
        if (code != 0) throw new IOException("B站接口错误 " + code + "：" + OnlineHttp.str(root, "message"));
        return root;
    }

    private static String ownerName(JsonObject data) {
        JsonObject owner = OnlineHttp.object(data, "owner");
        return owner == null ? "" : OnlineHttp.str(owner, "name");
    }

    private static String videoToken(String url) throws IOException {
        Matcher matcher = VIDEO_TOKEN.matcher(HttpUrl.parse(url).encodedPath());
        if (!matcher.find()) throw new IOException("无法识别 B站视频号");
        return matcher.group(1);
    }

    private static Map<String, String> headers() {
        Map<String, String> headers = new HashMap<>();
        headers.put("User-Agent", OnlineHttp.UA);
        headers.put("Referer", "https://www.bilibili.com/");
        return headers;
    }
}
