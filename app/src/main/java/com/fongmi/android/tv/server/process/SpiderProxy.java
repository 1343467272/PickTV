package com.fongmi.android.tv.server.process;

import android.net.Uri;
import android.text.TextUtils;
import android.util.Base64;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.server.Nano;
import com.fongmi.android.tv.server.impl.Process;
import com.fongmi.android.tv.setting.SpiderProxySetting;
import com.github.catvod.crawler.Spider;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import fi.iki.elonen.NanoHTTPD;
import fi.iki.elonen.NanoHTTPD.IHTTPSession;
import fi.iki.elonen.NanoHTTPD.Response;

/**
 * 安卓蜘蛛代理：复用本机 {@link com.fongmi.android.tv.api.loader.JarLoader} 执行 Android dex 蜘蛛，
 * 以 TVBox 的 {@code /spider/<key>/3/<method>} 协议提供服务（{@code key} 为站点 key 或 {@code csp_} 后的类名）。
 *
 * <p>调用方（WinUI）只负责把这类站点的 apiBase 指到本机地址，方法体/返回体与内置 JS 引擎保持一致。</p>
 */
public class SpiderProxy implements Process {

    @Override
    public boolean isRequest(IHTTPSession session, String url) {
        return url.startsWith("/spider/");
    }

    @Override
    public Response doResponse(IHTTPSession session, String url, Map<String, String> files) {
        if (!SpiderProxySetting.isEnabled()) {
            return Nano.error(Response.Status.FORBIDDEN, "安卓蜘蛛代理未开启：请在手机端设置里打开「蜘蛛代理」");
        }
        try {
            String[] segments = url.split("/");
            if (segments.length < 5) return Nano.error(Response.Status.BAD_REQUEST, "无效的蜘蛛请求路径: " + url);
            String key = Uri.decode(segments[2]);
            String method = Uri.decode(segments[4]);
            Site site = resolveSite(key);
            if (site.isEmpty()) {
                return Nano.error(Response.Status.NOT_FOUND,
                        "本机未加载站点 " + key + "：请确认手机端已添加并激活同一份配置源");
            }
            Spider spider = site.recent().spider();
            String result = dispatch(spider, method, readBody(files), session);
            return NanoHTTPD.newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8",
                    TextUtils.isEmpty(result) ? "{}" : result);
        } catch (Throwable e) {
            e.printStackTrace();
            return Nano.error(e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    /** 先按站点 key 精确匹配，再按 api 类名（csp_XXX 的 XXX）匹配，兼容两种端点写法。 */
    private static Site resolveSite(String key) {
        Site site = VodConfig.get().getSite(key);
        if (!site.isEmpty()) return site;
        List<Site> sites = VodConfig.get().getSites();
        for (Site item : sites) if (item.getKey().equalsIgnoreCase(key)) return item;
        for (Site item : sites) {
            String api = item.getApi();
            if (api.regionMatches(true, 0, "csp_", 0, 4) && api.substring(4).equalsIgnoreCase(key)) return item;
        }
        return new Site();
    }

    private static String readBody(Map<String, String> files) {
        String body = files == null ? null : files.get("postData");
        return body == null ? "" : body.trim();
    }

    private String dispatch(Spider spider, String method, String body, IHTTPSession session) throws Exception {
        JsonObject json = parseJson(body);
        switch (method) {
            case "home":
                return spider.homeContent(getBoolean(json, "filter", true));
            case "homeVod":
                return spider.homeVideoContent();
            case "category":
                return spider.categoryContent(getString(json, "id", ""), getString(json, "page", "1"),
                        getBoolean(json, "filter", true), toMap(json.getAsJsonObject("extend")));
            case "detail": {
                List<String> ids = new ArrayList<>();
                String id = getString(json, "id", "");
                if (!TextUtils.isEmpty(id)) ids.add(id);
                return spider.detailContent(ids);
            }
            case "search": {
                String word = getString(json, "key", getString(json, "wd", ""));
                boolean quick = getBoolean(json, "quick", false);
                String page = getString(json, "page", "1");
                // 与安卓 SiteApi 一致：第一页用两参重载，多参重载的基类实现返回空串。
                return TextUtils.isEmpty(page) || "1".equals(page)
                        ? spider.searchContent(word, quick)
                        : spider.searchContent(word, quick, page);
            }
            case "play":
                return spider.playerContent(getString(json, "flag", ""), getString(json, "id", ""),
                        toStringList(json.getAsJsonArray("flags")));
            case "action": {
                String action = getString(json, "action", "");
                if (TextUtils.isEmpty(action) && json.has("args") && json.getAsJsonArray("args").size() > 0)
                    action = json.getAsJsonArray("args").get(0).getAsString();
                return spider.action(action);
            }
            case "proxy": {
                Map<String, String> params = session.getParms();
                return encodeProxy(spider.proxy(params == null ? new HashMap<>() : new HashMap<>(params)));
            }
            default:
                return "{}";
        }
    }

    private static JsonObject parseJson(String body) {
        try {
            if (TextUtils.isEmpty(body)) return new JsonObject();
            JsonElement element = JsonParser.parseString(body);
            return element.isJsonObject() ? element.getAsJsonObject() : new JsonObject();
        } catch (Exception e) {
            return new JsonObject();
        }
    }

    private static String getString(JsonObject json, String key, String fallback) {
        try {
            return json.has(key) && json.get(key).isJsonPrimitive() ? json.get(key).getAsString() : fallback;
        } catch (Exception e) {
            return fallback;
        }
    }

    private static boolean getBoolean(JsonObject json, String key, boolean fallback) {
        try {
            return json.has(key) && json.get(key).isJsonPrimitive() ? json.get(key).getAsBoolean() : fallback;
        } catch (Exception e) {
            return fallback;
        }
    }

    private static HashMap<String, String> toMap(JsonObject json) {
        HashMap<String, String> map = new HashMap<>();
        if (json == null) return map;
        for (Map.Entry<String, JsonElement> entry : json.entrySet())
            map.put(entry.getKey(), entry.getValue().isJsonNull() ? "" : entry.getValue().getAsString());
        return map;
    }

    private static List<String> toStringList(com.google.gson.JsonArray array) {
        List<String> list = new ArrayList<>();
        if (array == null) return list;
        for (JsonElement item : array) if (item.isJsonPrimitive()) list.add(item.getAsString());
        return list;
    }

    /** 把 Spider.proxy 的 Object[] 结果编码成 NodeSpider/WinUI 约定的 JSON（正文 base64）。 */
    private static String encodeProxy(Object[] result) throws Exception {
        if (result == null || result.length < 3) return "{}";
        JsonObject json = new JsonObject();
        json.addProperty("code", result[0] instanceof Number ? ((Number) result[0]).intValue() : 200);
        json.addProperty("type", result[1] == null ? "application/octet-stream" : String.valueOf(result[1]));
        Object content = result[2];
        byte[] bytes = content instanceof InputStream ? readAll((InputStream) content)
                : String.valueOf(content).getBytes(StandardCharsets.UTF_8);
        json.addProperty("body", Base64.encodeToString(bytes, Base64.NO_WRAP));
        json.addProperty("base64", 1);
        if (result.length > 3 && result[3] instanceof Map)
            json.add("header", App.gson().toJsonTree(result[3]));
        return json.toString();
    }

    private static byte[] readAll(InputStream input) throws Exception {
        try (InputStream stream = input; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = stream.read(buffer)) != -1) output.write(buffer, 0, read);
            return output.toByteArray();
        }
    }
}
