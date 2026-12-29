package com.fongmi.android.tv.node;

import android.content.Context;
import android.net.Uri;
import android.util.Base64;

import com.github.catvod.crawler.Spider;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class NodeSpider extends Spider {
    private final AndroidNodeSourceManager manager = AndroidNodeSourceManager.get();
    private final String api;
    private JsonElement ext;

    public NodeSpider(String api, String ext) {
        this.api = Uri.parse(api).getPath();
        this.ext = parseExt(ext);
    }

    @Override
    public void init(Context context, String extend) { ext = parseExt(extend); }

    @Override
    public String homeContent(boolean filter) throws Exception {
        JsonObject body = new JsonObject(); body.addProperty("filter", filter);
        return call("home", body);
    }

    @Override
    public String homeVideoContent() throws Exception { return call("homeVod", new JsonObject()); }

    @Override
    public String categoryContent(String tid, String pg, boolean filter, HashMap<String, String> extend) throws Exception {
        JsonObject body = new JsonObject();
        body.addProperty("id", tid); body.addProperty("page", pg); body.addProperty("filter", filter);
        body.add("extend", com.fongmi.android.tv.App.gson().toJsonTree(extend));
        return call("category", body);
    }

    @Override
    public String detailContent(List<String> ids) throws Exception {
        JsonObject body = new JsonObject(); body.addProperty("id", ids.isEmpty() ? "" : ids.get(0));
        return normalizeCatVodPlayback(call("detail", body));
    }

    @Override
    public String searchContent(String key, boolean quick) throws Exception { return searchContent(key, quick, "1"); }

    @Override
    public String searchContent(String key, boolean quick, String pg) throws Exception {
        JsonObject body = new JsonObject(); body.addProperty("key", key); body.addProperty("quick", quick); body.addProperty("page", pg);
        return call("search", body);
    }

    @Override
    public String playerContent(String flag, String id, List<String> vipFlags) throws Exception {
        JsonObject body = new JsonObject(); body.addProperty("flag", flag); body.addProperty("id", id);
        body.add("flags", com.fongmi.android.tv.App.gson().toJsonTree(vipFlags));
        String value = call("play", body);
        return resolvePlaybackUrls(value);
    }

    @Override
    public String action(String action) throws Exception {
        JsonObject body = new JsonObject();
        JsonArray args = new JsonArray();
        args.add(action);
        body.add("args", args);
        return call("action", body);
    }

    @Override
    public Object[] proxy(Map<String, String> params) throws Exception {
        JsonObject body = new JsonObject();
        JsonArray args = new JsonArray(); args.add(com.fongmi.android.tv.App.gson().toJsonTree(params)); body.add("args", args);
        JsonElement value = JsonParser.parseString(call("proxy", body));
        if (!value.isJsonArray()) return null;
        JsonArray array = value.getAsJsonArray();
        int code = array.size() > 0 ? array.get(0).getAsInt() : 200;
        String type = array.size() > 1 ? array.get(1).getAsString() : "application/octet-stream";
        String content = array.size() > 2 ? array.get(2).getAsString() : "";
        boolean encoded = array.size() > 4 && array.get(4).getAsInt() == 1;
        byte[] bytes = encoded ? Base64.decode(content.contains("base64,") ? content.substring(content.indexOf("base64,") + 7) : content, Base64.DEFAULT) : content.getBytes(StandardCharsets.UTF_8);
        Map<String, String> headers = array.size() > 3 && array.get(3).isJsonObject()
                ? com.fongmi.android.tv.App.gson().fromJson(array.get(3), Map.class) : null;
        return new Object[]{code, type, new ByteArrayInputStream(bytes), headers};
    }

    private String call(String method, JsonObject body) throws Exception { return manager.spiderCall(api, method, body, ext); }

    private String resolvePlaybackUrls(String raw) {
        try {
            JsonElement root = JsonParser.parseString(raw);
            return resolve(root, "").toString();
        } catch (Throwable ignored) { return raw; }
    }

    private JsonElement resolve(JsonElement value, String key) {
        if (value == null || value.isJsonNull()) return value;
        if (value.isJsonObject()) {
            JsonObject object = value.getAsJsonObject();
            for (Map.Entry<String, JsonElement> entry : object.entrySet()) entry.setValue(resolve(entry.getValue(), entry.getKey()));
        } else if (value.isJsonArray()) {
            JsonArray source = value.getAsJsonArray();
            JsonArray target = new JsonArray();
            for (JsonElement child : source) target.add(resolve(child, key));
            return target;
        } else if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                && ("url".equalsIgnoreCase(key) || "danmaku".equalsIgnoreCase(key))) {
            String text = value.getAsString();
            String resolved = manager.resolveLoopback(text);
            if (!resolved.equals(text)) return new com.google.gson.JsonPrimitive(resolved);
        }
        return value;
    }

    private static JsonElement parseExt(String value) {
        if (value == null || value.trim().isEmpty()) return JsonNull.INSTANCE;
        try { return JsonParser.parseString(value); } catch (Throwable ignored) { return new com.google.gson.JsonPrimitive(value); }
    }

    static String normalizeCatVodPlayback(String raw) {
        try {
            JsonElement root = JsonParser.parseString(raw);
            normalizeCatVodPlayback(root);
            return root.toString();
        } catch (Throwable ignored) {
            return raw;
        }
    }

    private static void normalizeCatVodPlayback(JsonElement value) {
        if (value == null || value.isJsonNull()) return;
        if (value.isJsonArray()) {
            for (JsonElement child : value.getAsJsonArray()) normalizeCatVodPlayback(child);
            return;
        }
        if (!value.isJsonObject()) return;
        JsonObject object = value.getAsJsonObject();
        for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
            String key = entry.getKey();
            JsonElement child = entry.getValue();
            if (("vod_play_from".equals(key) || "vod_play_url".equals(key))
                    && child.isJsonPrimitive() && child.getAsJsonPrimitive().isString()) {
                object.addProperty(key, child.getAsString()
                        .replace('＆', '&').replace('＝', '=').replace('＄', '$').replace('＃', '#'));
            } else {
                normalizeCatVodPlayback(child);
            }
        }
    }
}
