package com.fongmi.android.tv.ui.custom;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserFactory;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Safe parser for the optional rich-danmaku XML/JSON protocol. */
public final class RichDanmakuParser {
    private static final int MAX_BYTES = 16 * 1024 * 1024;
    private static final int MAX_ENTRIES = 100000;
    private static final int MAX_TEXT = 500;
    private static final String[] EFFECT_FIELDS = {
            "prefix", "level", "avatar", "icon", "badgeIcon", "particleCount", "imagePath", "asset",
            "rotate", "rotation", "scale", "scaleFrom", "scaleTo",
            "alpha", "opacityFrom", "opacityTo", "badge", "bubble",
            "decoration", "wave"
    };
    private RichDanmakuParser() {}

    public static List<RichDanmakuView.Item> parse(String source) throws Exception {
        if (source == null || source.length() > MAX_BYTES) throw new IllegalArgumentException("danmaku exceeds 16 MiB");
        String value = source.trim();
        if (value.startsWith("{") || value.startsWith("[")) return parseJson(JsonParser.parseString(value));
        return parseXml(value);
    }

    private static List<RichDanmakuView.Item> parseJson(JsonElement root) {
        List<RichDanmakuView.Item> result = new ArrayList<>();
        JsonArray array = root.isJsonArray() ? root.getAsJsonArray() : new JsonArray();
        if (root.isJsonObject()) array.add(root);
        for (JsonElement element : array) {
            if (result.size() >= MAX_ENTRIES || !element.isJsonObject()) break;
            JsonObject o = element.getAsJsonObject();
            String text = string(o, "text", string(o, "content", "")).trim();
            if (text.isEmpty()) continue;
            double time = number(o, "time", number(o, "timestamp", number(o, "start", 0)));
            if (!Double.isFinite(time) || time < 0) continue;
            String effect = string(o, "effect", "").toLowerCase(java.util.Locale.ROOT);
            java.util.Map<String, Object> data = new java.util.HashMap<>();
            if (o.has("effectData") && o.get("effectData").isJsonObject())
                readEffectData(o.getAsJsonObject("effectData"), data);
            if (o.has("animation") && o.get("animation").isJsonObject())
                readEffectData(o.getAsJsonObject("animation"), data);
            readEffectData(o, data);
            long duration = (long) number(o, "duration", number(o, "durationMs", 5000));
            if (o.has("animation") && o.get("animation").isJsonObject()) {
                JsonObject animation = o.getAsJsonObject("animation");
                duration = (long) number(animation, "duration", number(animation, "durationMs", duration));
            }
            result.add(new RichDanmakuView.Item(result.size(), (long) (time * 1000), duration, (int) number(o, "type", 1), (int) number(o, "color", 0xFFFFFF), (float) number(o, "size", 25), limit(text), effect, data));
        }
        return Collections.unmodifiableList(result);
    }

    private static List<RichDanmakuView.Item> parseXml(String source) throws Exception {
        List<RichDanmakuView.Item> result = new ArrayList<>();
        XmlPullParser parser = XmlPullParserFactory.newInstance().newPullParser(); parser.setInput(new StringReader(source));
        for (int event = parser.getEventType(); event != XmlPullParser.END_DOCUMENT; event = parser.next()) {
            if (event != XmlPullParser.START_TAG || !"d".equals(parser.getName()) || result.size() >= MAX_ENTRIES) continue;
            String[] p = parser.getAttributeValue(null, "p") == null ? new String[0] : parser.getAttributeValue(null, "p").split(",");
            if (p.length < 4) continue;
            // Save attributes before nextText() advances the pull parser.
            String effect = parser.getAttributeValue(null, "effect");
            double time; try { time = Double.parseDouble(p[0]); } catch (Exception e) { continue; }
            String text = limit(parser.nextText().trim()); if (text.isEmpty()) continue;
            java.util.Map<String, Object> data = new java.util.HashMap<>();
            for (int i = 0; i < parser.getAttributeCount(); i++) {
                String name = parser.getAttributeName(i);
                if (!"p".equals(name) && !"effect".equals(name)) data.put(name, parser.getAttributeValue(i));
            }
            result.add(new RichDanmakuView.Item(result.size(), (long)(time * 1000), 5000, intValue(p[1], 1), intValue(p[3], 0xFFFFFF), floatValue(p[2], 25), text, effect, data));
        }
        return Collections.unmodifiableList(result);
    }
    private static String limit(String value) { return value.length() > MAX_TEXT ? value.substring(0, MAX_TEXT) : value; }
    private static int intValue(String value, int fallback) { try { return Integer.parseInt(value); } catch (Exception e) { return fallback; } }
    private static float floatValue(String value, float fallback) { try { return Float.parseFloat(value); } catch (Exception e) { return fallback; } }
    private static String string(JsonObject o, String key, String fallback) { return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : fallback; }
    private static double number(JsonObject o, String key, double fallback) { try { return o.has(key) ? o.get(key).getAsDouble() : fallback; } catch (Exception e) { return fallback; } }
    private static Object primitive(JsonElement e) { return e.isJsonPrimitive() ? e.getAsJsonPrimitive().isBoolean() ? e.getAsBoolean() : e.getAsJsonPrimitive().isNumber() ? e.getAsDouble() : e.getAsString() : e.toString(); }

    private static void readEffectData(JsonObject source, java.util.Map<String, Object> output) {
        for (String key : EFFECT_FIELDS) {
            if (!source.has(key) || source.get(key).isJsonNull() || !source.get(key).isJsonPrimitive()) continue;
            Object value = primitive(source.get(key));
            if (isValidEffectValue(key, value)) output.put(key, value);
        }
    }

    private static boolean isValidEffectValue(String key, Object value) {
        if (value instanceof String text) {
            if (text.length() > 1024) return false;
            return key.equals("prefix") || key.equals("avatar") || key.equals("icon") || key.equals("badgeIcon") || key.equals("imagePath") || key.equals("asset") ||
                    key.equals("badge") || key.equals("bubble") || key.equals("decoration") || key.equals("wave");
        }
        if (value instanceof Boolean) return key.equals("badge") || key.equals("bubble") ||
                key.equals("decoration") || key.equals("wave");
        if (!(value instanceof Number number)) return false;
        double numeric = number.doubleValue();
        if (!Double.isFinite(numeric)) return false;
        if (key.equals("particleCount")) return numeric >= 0 && numeric <= 128 && numeric == Math.rint(numeric);
        if (key.equals("level")) return numeric >= 0 && numeric <= 999 && numeric == Math.rint(numeric);
        if (key.equals("alpha") || key.startsWith("opacity")) return numeric >= 0 && numeric <= 1;
        if (key.startsWith("scale")) return numeric >= 0.25 && numeric <= 4;
        if (key.equals("rotate") || key.equals("rotation")) return numeric >= -360 && numeric <= 360;
        return false;
    }
}
