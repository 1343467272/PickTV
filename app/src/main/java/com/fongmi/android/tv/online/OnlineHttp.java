package com.fongmi.android.tv.online;

import com.github.catvod.net.OkHttp;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.util.Map;

import okhttp3.FormBody;
import okhttp3.Request;
import okhttp3.Response;

/**
 * Minimal HTTP seam for the external-link resolvers. It reuses the app's shared OkHttp client
 * (which already installs the permissive TLS setup the live CDNs need) but never mutates it, so
 * the spider / push traffic is unaffected.
 */
final class OnlineHttp {

    static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/132.0.0.0 Safari/537.36";
    private static final long TIMEOUT = 15000L;
    /** Shared owner tag so leaving the player can cancel every in-flight resolution. */
    static final String TAG = "online-media";

    private OnlineHttp() {
    }

    static String get(String url, Map<String, String> headers) throws IOException {
        return execute(new Request.Builder().url(url).tag(TAG).get(), headers);
    }

    /** Follows redirects and reports the final URL, used for {@code v.douyin.com} share links. */
    static String location(String url, Map<String, String> headers) throws IOException {
        Request.Builder builder = new Request.Builder().url(url).tag(TAG).get();
        if (headers != null) for (Map.Entry<String, String> entry : headers.entrySet()) builder.header(entry.getKey(), entry.getValue());
        try (Response response = OkHttp.client(TIMEOUT).newCall(builder.build()).execute()) {
            if (response.isRedirect() || response.code() >= 300) {
                String location = response.header("Location");
                if (location != null && !location.isEmpty()) return location;
            }
            return response.request().url().toString();
        }
    }

    static String post(String url, Map<String, String> headers, Map<String, String> form) throws IOException {
        FormBody.Builder body = new FormBody.Builder();
        if (form != null) for (Map.Entry<String, String> entry : form.entrySet()) body.add(entry.getKey(), entry.getValue());
        return execute(new Request.Builder().url(url).tag(TAG).post(body.build()), headers);
    }

    static JsonObject json(String url, Map<String, String> headers) throws IOException {
        return parse(get(url, headers));
    }

    static JsonObject parse(String body) {
        if (body == null) return new JsonObject();
        try {
            JsonElement element = JsonParser.parseString(body);
            return element != null && element.isJsonObject() ? element.getAsJsonObject() : new JsonObject();
        } catch (Exception e) {
            return new JsonObject();
        }
    }

    static String str(JsonObject object, String key) {
        if (object == null || !object.has(key)) return "";
        JsonElement element = object.get(key);
        if (element == null || element.isJsonNull()) return "";
        return element.isJsonPrimitive() ? element.getAsString() : "";
    }

    static int intValue(JsonObject object, String key, int fallback) {
        if (object == null || !object.has(key)) return fallback;
        try {
            return object.get(key).getAsInt();
        } catch (Exception e) {
            return fallback;
        }
    }

    static JsonObject object(JsonObject object, String key) {
        if (object == null || !object.has(key)) return null;
        JsonElement element = object.get(key);
        return element != null && element.isJsonObject() ? element.getAsJsonObject() : null;
    }

    static JsonArray array(JsonObject object, String key) {
        if (object == null || !object.has(key)) return null;
        JsonElement element = object.get(key);
        return element != null && element.isJsonArray() ? element.getAsJsonArray() : null;
    }

    private static String execute(Request.Builder builder, Map<String, String> headers) throws IOException {
        if (headers != null) for (Map.Entry<String, String> entry : headers.entrySet()) builder.header(entry.getKey(), entry.getValue());
        try (Response response = OkHttp.client(TIMEOUT).newCall(builder.build()).execute()) {
            if (response.body() == null) throw new IOException("HTTP " + response.code());
            String text = response.body().string();
            if (!response.isSuccessful()) throw new IOException("HTTP " + response.code());
            return text;
        }
    }
}
