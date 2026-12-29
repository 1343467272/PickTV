package com.fongmi.android.tv.api.danmaku;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Small Gson helpers shared by every ported source, so colour and numeric fields keep the same
 * type semantics as the Lua script (a JSON number stays a number; only strings go through the
 * colour text parser).
 */
public final class DanmakuJson {

    private DanmakuJson() {
    }

    public static JsonElement parse(String text) {
        if (text == null || text.isEmpty()) return null;
        try {
            return JsonParser.parseString(text.trim());
        } catch (Exception e) {
            return null;
        }
    }

    public static JsonObject object(String text) {
        JsonElement element = parse(text);
        return element != null && element.isJsonObject() ? element.getAsJsonObject() : null;
    }

    public static JsonArray array(String text) {
        JsonElement element = parse(text);
        return element != null && element.isJsonArray() ? element.getAsJsonArray() : null;
    }

    public static JsonObject object(JsonObject parent, String key) {
        if (parent == null || !parent.has(key) || !parent.get(key).isJsonObject()) return null;
        return parent.getAsJsonObject(key);
    }

    public static JsonArray array(JsonObject parent, String key) {
        if (parent == null || !parent.has(key) || !parent.get(key).isJsonArray()) return null;
        return parent.getAsJsonArray(key);
    }

    public static JsonObject firstObject(JsonArray array) {
        if (array == null) return null;
        for (JsonElement element : array) {
            if (element != null && element.isJsonObject()) return element.getAsJsonObject();
        }
        return null;
    }

    public static String string(JsonObject object, String key) {
        if (object == null || !object.has(key) || object.get(key).isJsonNull()) return "";
        JsonElement element = object.get(key);
        if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isNumber()) {
            return trimNumber(element.getAsString());
        }
        try {
            return element.getAsString();
        } catch (Exception e) {
            return "";
        }
    }

    public static String stringAt(JsonArray array, int index) {
        if (array == null || index < 0 || index >= array.size()) return "";
        JsonElement element = array.get(index);
        if (element == null || element.isJsonNull()) return "";
        try {
            return element.getAsString();
        } catch (Exception e) {
            return "";
        }
    }

    public static double numberAt(JsonArray array, int index) {
        if (array == null || index < 0 || index >= array.size()) return 0;
        JsonElement element = array.get(index);
        if (element == null || !element.isJsonPrimitive()) return 0;
        try {
            return element.getAsDouble();
        } catch (Exception e) {
            return 0;
        }
    }

    public static double number(JsonObject object, String key) {
        if (object == null || !object.has(key) || object.get(key).isJsonNull()) return 0;
        JsonElement element = object.get(key);
        if (!element.isJsonPrimitive()) return 0;
        try {
            return element.getAsDouble();
        } catch (Exception e) {
            return 0;
        }
    }

    public static int intValue(JsonObject object, String key, int fallback) {
        if (object == null || !object.has(key) || object.get(key).isJsonNull()) return fallback;
        JsonElement element = object.get(key);
        if (!element.isJsonPrimitive()) return fallback;
        try {
            return element.getAsInt();
        } catch (Exception e) {
            return fallback;
        }
    }

    /** Colour field with the script's type semantics: numbers pass through untouched. */
    public static Integer color(JsonObject object, String key) {
        return color(object, key, false);
    }

    public static Integer color(JsonObject object, String key, boolean hexHint) {
        if (object == null || !object.has(key) || object.get(key).isJsonNull()) return null;
        JsonElement element = object.get(key);
        if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isNumber()) {
            try {
                return DanmakuColor.normalize(element.getAsInt());
            } catch (Exception e) {
                return null;
            }
        }
        try {
            return DanmakuColor.normalize(element.getAsString(), hexHint);
        } catch (Exception e) {
            return null;
        }
    }

    /** Gson renders whole numbers as {@code 16777215.0} in some paths; drop the noise. */
    static String trimNumber(String value) {
        if (value == null || value.isEmpty()) return "";
        int dot = value.indexOf('.');
        if (dot < 0) return value;
        boolean whole = true;
        for (int i = dot + 1; i < value.length(); i++) {
            if (value.charAt(i) != '0') {
                whole = false;
                break;
            }
        }
        return whole ? value.substring(0, dot) : value;
    }
}
