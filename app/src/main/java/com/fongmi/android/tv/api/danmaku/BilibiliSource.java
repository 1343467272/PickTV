package com.fongmi.android.tv.api.danmaku;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java port of {@code uosc_danmaku/sites/bilibili.lua}.
 *
 * <p>Resolves a video id (BV/av, {@code bangumi/…ep…}, {@code cheese/…ep…}, or a CDN url carrying
 * the cid) to a cid, then downloads {@code comment.bilibili.com/<cid>.xml}. The script's cid order
 * is preserved: cid embedded in the url, then pagelist, then the PGC/PUGV season APIs.
 */
public final class BilibiliSource implements DanmakuSource {

    public static final String ID = "bilibili";
    public static final String PAGELIST_API = "https://api.bilibili.com/x/player/pagelist";
    public static final String BANGUMI_API = "https://api.bilibili.com/pgc/view/web/season";
    public static final String CHEESE_API = "https://api.bilibili.com/pugv/view/web/season";
    public static final String COMMENT_API = "https://comment.bilibili.com/";
    static final String USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36"
            + " (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";

    private static final Pattern BVID_QUERY = Pattern.compile("[?&]bvid=(BV[\\w]+)");
    private static final Pattern BVID_PATH = Pattern.compile("/video/(BV[\\w]+)");
    private static final Pattern AID_PATH = Pattern.compile("/video/av(\\d+)");
    private static final Pattern PAGE_QUERY = Pattern.compile("[?&]p=(\\d+)");
    private static final Pattern EP_ID = Pattern.compile("ep(\\d+)");
    private static final Pattern CDN_RESOURCE = Pattern.compile("bilivideo\\.[cnom]+.*/resource/(\\d+)\\D+.*");
    private static final Pattern CDN_SEGMENT = Pattern.compile("bilivideo\\.[cnom]+.*/(\\d+)-\\d+-\\d+\\..*\\?");

    @Override
    public String id() {
        return ID;
    }

    @Override
    public boolean accepts(String query) {
        if (DanmakuRequests.matches(query, "bilibili.com")) return true;
        return query != null && (CDN_RESOURCE.matcher(query).find() || CDN_SEGMENT.matcher(query).find());
    }

    @Override
    public List<Comment> fetch(String query, DanmakuHttp http) throws Exception {
        String cid = resolveCid(query, http);
        if (cid == null || cid.isEmpty()) return new ArrayList<>();
        DanmakuHttp.Response response = http.execute(DanmakuHttp.Call
                .get(COMMENT_API + cid + ".xml")
                .header("User-Agent", USER_AGENT)
                .header("Referer", "https://www.bilibili.com/video/" + (cid))
                .timeouts(4000, 20000));
        if (response == null || !response.isSuccessful()) return new ArrayList<>();
        String body = response.text();
        if (body.isEmpty() || !body.contains("<i")) return new ArrayList<>();
        return DanmakuParser.xml(body);
    }

    /** Resolves the cid with the script's fallback order. */
    public static String resolveCid(String query, DanmakuHttp http) {
        String fromUrl = cidFromUrlPatterns(query);
        if (fromUrl != null) return fromUrl;

        String[] ids = getBilibiliIdAndPage(query);
        if (ids[0] != null || ids[1] != null) {
            String cid = pagelistCid(ids[0], ids[1], ids[2], http);
            if (cid != null) return cid;
        }
        if (query != null && query.contains("bangumi/")) {
            String cid = episodeCid(BANGUMI_API, epId(query), true, http);
            if (cid != null) return cid;
        }
        if (query != null && query.contains("cheese/")) {
            String cid = episodeCid(CHEESE_API, epId(query), false, http);
            if (cid != null) return cid;
        }
        return null;
    }

    /** {@code get_bilibili_id_and_page}: {@code {bvid, aid, page}}. */
    public static String[] getBilibiliIdAndPage(String path) {
        String[] result = new String[]{null, null, "1"};
        if (path == null) return result;
        Matcher bvid = BVID_PATH.matcher(path);
        if (bvid.find()) result[0] = bvid.group(1);
        if (result[0] == null) {
            Matcher query = BVID_QUERY.matcher(path);
            if (query.find()) result[0] = query.group(1);
        }
        Matcher aid = AID_PATH.matcher(path);
        if (aid.find()) result[1] = aid.group(1);
        Matcher page = PAGE_QUERY.matcher(path);
        if (page.find()) result[2] = page.group(1);
        return result;
    }

    public static String cidFromUrlPatterns(String path) {
        if (path == null) return null;
        // string.find style search: the CDN patterns are not anchored to the whole url.
        for (Pattern pattern : new Pattern[]{CDN_RESOURCE, CDN_SEGMENT}) {
            Matcher matcher = pattern.matcher(path);
            if (matcher.find()) return matcher.group(1);
        }
        return null;
    }

    static String epId(String path) {
        if (path == null) return null;
        Matcher matcher = EP_ID.matcher(path);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static String pagelistCid(String bvid, String aid, String page, DanmakuHttp http) {
        String url = bvid != null ? PAGELIST_API + "?bvid=" + bvid : PAGELIST_API + "?aid=" + aid;
        DanmakuHttp.Call call = DanmakuHttp.Call.get(url)
                .header("Referer", "https://www.bilibili.com/video/" + (bvid != null ? bvid : "av" + aid))
                .header("User-Agent", USER_AGENT)
                .timeouts(4000, 15000);
        try {
            DanmakuHttp.Response response = http.execute(call);
            if (response == null || !response.isSuccessful()) return null;
            return parsePagelistCid(response.text(), page);
        } catch (Exception e) {
            return null;
        }
    }

    /** {@code pages[p] or pages[1]} then {@code cid}. */
    public static String parsePagelistCid(String json, String page) {
        JsonObject root = DanmakuJson.object(json);
        JsonArray pages = DanmakuJson.array(root, "data");
        if (pages == null || pages.size() == 0) return null;
        // Lua pages[p] or pages[1]: an out of range page falls back to the first entry.
        int index = 0;
        try {
            int requested = Integer.parseInt(page);
            if (requested >= 1 && requested <= pages.size()) index = requested - 1;
        } catch (Exception ignored) {
            index = 0;
        }
        JsonElement element = pages.get(index);
        if (element == null || !element.isJsonObject()) return null;
        String cid = DanmakuJson.string(element.getAsJsonObject(), "cid");
        return cid.isEmpty() ? null : cid;
    }

    private static String episodeCid(String api, String epid, boolean bangumi, DanmakuHttp http) {
        if (epid == null) return null;
        try {
            DanmakuHttp.Response response = http.execute(DanmakuHttp.Call
                    .get(api + "?ep_id=" + epid)
                    .header("User-Agent", USER_AGENT)
                    .timeouts(4000, 15000));
            if (response == null || !response.isSuccessful()) return null;
            return bangumi ? parseBangumiCid(response.text(), epid) : parseCheeseCid(response.text(), epid);
        } catch (Exception e) {
            return null;
        }
    }

    /** {@code pgc/view/web/season}: {@code result.episodes} then {@code result.section[].episodes}. */
    public static String parseBangumiCid(String json, String epid) {
        JsonObject root = DanmakuJson.object(json);
        if (root == null) return null;
        JsonObject result = DanmakuJson.object(root, "result");
        if (result == null) return null;
        String cid = findEpisodeCid(DanmakuJson.array(result, "episodes"), epid);
        if (cid != null) return cid;
        JsonArray sections = DanmakuJson.array(result, "section");
        if (sections != null) {
            for (JsonElement section : sections) {
                if (section == null || !section.isJsonObject()) continue;
                cid = findEpisodeCid(DanmakuJson.array(section.getAsJsonObject(), "episodes"), epid);
                if (cid != null) return cid;
            }
        }
        return null;
    }

    /** {@code pugv/view/web/season}: {@code data.episodes}. */
    public static String parseCheeseCid(String json, String epid) {
        JsonObject root = DanmakuJson.object(json);
        if (root == null) return null;
        return findEpisodeCid(DanmakuJson.array(DanmakuJson.object(root, "data"), "episodes"), epid);
    }

    private static String findEpisodeCid(JsonArray episodes, String epid) {
        if (episodes == null) return null;
        for (JsonElement element : episodes) {
            if (element == null || !element.isJsonObject()) continue;
            JsonObject episode = element.getAsJsonObject();
            if (!epid.equals(DanmakuJson.string(episode, "id"))) continue;
            String cid = DanmakuJson.string(episode, "cid");
            return cid.isEmpty() ? null : cid;
        }
        return null;
    }
}
