package com.fongmi.android.tv.api.subtitle;

import android.text.TextUtils;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.utils.ResUtil;

import java.io.IOException;

import okhttp3.Response;

/** Shared response handling for the subtitle providers. */
public final class SubtitleHttp {

    private SubtitleHttp() {
    }

    public static String read(Response response) throws IOException {
        String text = response.body() == null ? "" : response.body().string();
        if (!response.isSuccessful()) throw new IOException(error(text, response));
        if (TextUtils.isEmpty(text)) throw new IOException(ResUtil.getString(R.string.error_empty));
        return text;
    }

    /** Prefers the JSON message of an error body over the bare HTTP status. */
    private static String error(String text, Response response) {
        String message = message(text);
        if (!TextUtils.isEmpty(message)) return message;
        return "HTTP " + response.code() + " " + response.message();
    }

    private static String message(String text) {
        if (TextUtils.isEmpty(text)) return "";
        String xml = xmlRpcStatus(text);
        if (!TextUtils.isEmpty(xml)) return xml;
        try {
            com.google.gson.JsonElement element = com.google.gson.JsonParser.parseString(text);
            if (!element.isJsonObject()) return "";
            com.google.gson.JsonObject object = element.getAsJsonObject();
            for (String key : new String[]{"message", "error", "errmsg"}) {
                com.google.gson.JsonElement value = object.get(key);
                if (value == null || value.isJsonNull()) continue;
                if (value.isJsonPrimitive()) return value.getAsString().trim();
                if (value.isJsonArray() && !value.getAsJsonArray().isEmpty()) return value.getAsJsonArray().get(0).getAsString().trim();
            }
            return "";
        } catch (Exception e) {
            return "";
        }
    }

    /** XML-RPC errors carry their reason in a status member, e.g. "506 Server under maintenance". */
    private static String xmlRpcStatus(String text) {
        try {
            java.util.regex.Matcher matcher = java.util.regex.Pattern
                    .compile("<name>status</name>\\s*<value>\\s*<string>([^<]+)</string>")
                    .matcher(text);
            return matcher.find() ? matcher.group(1).trim() : "";
        } catch (Exception e) {
            return "";
        }
    }
}
