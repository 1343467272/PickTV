package com.fongmi.android.tv.api.danmaku;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java port of the response side of {@code uosc_danmaku/modules/parse.lua}
 * ({@code parse_xml_danmaku}, {@code parse_json_danmaku}) plus
 * {@code apis/dandanplay.lua normalize_danmaku_response}.
 *
 * <p>Two payload dialects have to be understood, exactly like the script:
 * <ul>
 *   <li>bilibili XML {@code <d p="time,mode,size,color,...">text</d>};</li>
 *   <li>the node/site JSON shapes — an array of {@code {c: "time,color,mode,size", m: text}} and
 *       an object with either {@code comments: [{p,m}]} or {@code danmuku: [[time,pos,color,,text]]}.</li>
 * </ul>
 * Returns engine-neutral {@link Comment} entries so every source feeds the same pipeline.
 */
public final class DanmakuParser {

    private static final Pattern XML_D = Pattern.compile("<d\\s+[^>]*?p=\"([^\"]+)\"[^>]*>([^<]+)</d>");

    private DanmakuParser() {
    }

    /** The parsed payload plus which dialect produced it (useful for logs and the UI). */
    public static final class Result {
        public final List<Comment> comments;
        public final String kind;

        Result(List<Comment> comments, String kind) {
            this.comments = comments;
            this.kind = kind;
        }

        public boolean isEmpty() {
            return comments.isEmpty();
        }
    }

    /**
     * Normalises any supported payload, mirroring {@code fetch_danmaku_data}: JSON first, then XML.
     * A payload that is neither yields an empty result instead of an exception.
     */
    public static Result normalize(String body) {
        String text = stripBom(body);
        if (text.isEmpty()) return new Result(new ArrayList<>(), "empty");

        JsonElement root = tryParse(text);
        if (root != null) {
            List<Comment> comments = fromJson(root);
            if (!comments.isEmpty()) return new Result(comments, "json");
            // A valid JSON payload with no usable entries: fall through to XML like the script does.
        }

        List<Comment> xml = xml(text);
        if (!xml.isEmpty()) return new Result(xml, "xml");
        return new Result(new ArrayList<>(), "empty");
    }

    /** Drops a UTF-8 BOM, which the script strips before parsing JSON. */
    public static String stripBom(String body) {
        if (body == null) return "";
        return body.startsWith("\uFEFF") ? body.substring(1) : body;
    }

    /** {@code parse_xml_danmaku}: bilibili XML entries, sorted by appearance time. */
    public static List<Comment> xml(String body) {
        List<Comment> comments = new ArrayList<>();
        if (body == null || body.isEmpty()) return comments;
        Matcher matcher = XML_D.matcher(body);
        while (matcher.find()) {
            Comment comment = Comment.fromXml(matcher.group(1), unescape(matcher.group(2)));
            comments.add(comment);
        }
        comments.sort((left, right) -> Double.compare(left.time, right.time));
        return comments;
    }

    /** {@code parse_json_danmaku}: array of {@code {c,m}}. */
    public static List<Comment> json(String body) {
        JsonElement root = tryParse(stripBom(body));
        if (root == null) return new ArrayList<>();
        if (root.isJsonArray()) return fromArray(root.getAsJsonArray());
        if (root.isJsonObject()) return fromJson(root);
        return new ArrayList<>();
    }

    /** JSON object dialects: {@code comments[]} (node payload) or {@code danmuku[]} (alternative). */
    public static List<Comment> object(JsonObject object) {
        if (object == null) return new ArrayList<>();
        if (object.has("comments") && object.get("comments").isJsonArray()) {
            return fromComments(object.getAsJsonArray("comments"));
        }
        if (object.has("danmuku") && object.get("danmuku").isJsonArray()) {
            return fromDanmuku(object.getAsJsonArray("danmuku"));
        }
        return new ArrayList<>();
    }

    /** {@code normalize_danmaku_response}: fills {@code comments} from a {@code danmuku} array. */
    public static boolean hasComments(JsonElement root) {
        if (root == null || !root.isJsonObject()) return false;
        JsonObject object = root.getAsJsonObject();
        return object.has("comments") || object.has("count");
    }

    public static int count(JsonElement root) {
        if (root == null || !root.isJsonObject()) return 0;
        JsonObject object = root.getAsJsonObject();
        if (object.has("danum")) {
            try {
                return object.get("danum").getAsInt();
            } catch (Exception ignored) {
                // fall through to the comment list
            }
        }
        if (object.has("count") && object.get("count").isJsonPrimitive()) {
            try {
                return object.get("count").getAsInt();
            } catch (Exception ignored) {
                // fall through to the comment list
            }
        }
        return object.has("comments") && object.get("comments").isJsonArray()
                ? object.getAsJsonArray("comments").size() : 0;
    }

    private static List<Comment> fromJson(JsonElement root) {
        if (root == null) return new ArrayList<>();
        if (root.isJsonArray()) return fromArray(root.getAsJsonArray());
        if (root.isJsonObject()) return object(root.getAsJsonObject());
        return new ArrayList<>();
    }

    private static List<Comment> fromArray(JsonArray array) {
        List<Comment> comments = new ArrayList<>();
        for (JsonElement element : array) {
            if (element == null || !element.isJsonObject()) continue;
            JsonObject entry = element.getAsJsonObject();
            String c = string(entry, "c");
            if (c.isEmpty()) continue;
            Comment comment = Comment.fromJson(c, string(entry, "m"));
            comment.source = string(entry, "source");
            if (!comment.isEmpty()) comments.add(comment);
        }
        comments.sort((left, right) -> Double.compare(left.time, right.time));
        return comments;
    }

    /** {@code comments[].p} uses {@code time,mode,color}; {@code shift} nudges the timeline. */
    private static List<Comment> fromComments(JsonArray array) {
        List<Comment> comments = new ArrayList<>();
        for (JsonElement element : array) {
            if (element == null || !element.isJsonObject()) continue;
            JsonObject entry = element.getAsJsonObject();
            String p = string(entry, "p");
            if (p.isEmpty()) continue;
            double shift = 0;
            if (entry.has("shift") && entry.get("shift").isJsonPrimitive()) {
                try {
                    shift = entry.get("shift").getAsDouble();
                } catch (Exception ignored) {
                    shift = 0;
                }
            }
            Comment comment = Comment.fromServerP(p, string(entry, "m"), shift);
            if (!comment.isEmpty()) comments.add(comment);
        }
        comments.sort((left, right) -> Double.compare(left.time, right.time));
        return comments;
    }

    /**
     * {@code danmuku} entries are arrays: {@code [time, pos, color, ?, text]} with
     * {@code pos} in {@code right/top/bottom}.
     */
    private static List<Comment> fromDanmuku(JsonArray array) {
        List<Comment> comments = new ArrayList<>();
        for (JsonElement element : array) {
            if (element == null || !element.isJsonArray()) continue;
            JsonArray item = element.getAsJsonArray();
            double time = numberAt(item, 0);
            String position = stringAt(item, 1);
            Integer color = DanmakuColor.normalize(stringAt(item, 2), true);
            String text = stringAt(item, 4);
            if (text.isEmpty()) text = stringAt(item, 3);
            if (text.isEmpty()) continue;
            int mode = switch (position) {
                case "top" -> Comment.MODE_TOP;
                case "bottom" -> Comment.MODE_BOTTOM;
                default -> Comment.MODE_SCROLL;
            };
            comments.add(Comment.of(time, mode, color, text));
        }
        comments.sort((left, right) -> Double.compare(left.time, right.time));
        return comments;
    }

    private static JsonElement tryParse(String text) {
        if (text == null || text.isEmpty()) return null;
        String trimmed = text.trim();
        if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) return null;
        try {
            return JsonParser.parseString(trimmed);
        } catch (Exception e) {
            return null;
        }
    }

    /** {@code xml_unescape}; entity decoding runs afterwards like in the script. */
    public static String unescape(String text) {
        if (text == null) return "";
        String value = text.replace("&quot;", "\"")
                .replace("&apos;", "'")
                .replace("&gt;", ">")
                .replace("&lt;", "<")
                .replace("&amp;", "&");
        // Decoding runs after the fixed entities, exactly like the script; decoded '<' or '>'
        // characters are part of the comment text and must survive.
        return decodeNumericEntities(value);
    }

    /** {@code decode_html_entities}: {@code &#x...;} and {@code &#...;}. */
    static String decodeNumericEntities(String text) {
        if (text == null || text.isEmpty()) return "";
        StringBuilder builder = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c != '&' || i + 2 >= text.length() || text.charAt(i + 1) != '#') {
                builder.append(c);
                continue;
            }
            int end = text.indexOf(';', i + 2);
            if (end < 0 || end - i > 12) {
                builder.append(c);
                continue;
            }
            String digits = text.substring(i + 2, end);
            boolean hex = digits.startsWith("x") || digits.startsWith("X");
            if (hex) digits = digits.substring(1);
            if (digits.isEmpty()) {
                builder.append(c);
                continue;
            }
            int codePoint;
            try {
                codePoint = Integer.parseInt(digits, hex ? 16 : 10);
            } catch (NumberFormatException e) {
                builder.append(c);
                continue;
            }
            if (codePoint <= 0 || codePoint > 0x10FFFF) {
                builder.append(c);
                continue;
            }
            builder.appendCodePoint(codePoint);
            i = end;
        }
        return builder.toString();
    }

    private static String string(JsonObject object, String key) {
        if (object == null || !object.has(key) || object.get(key).isJsonNull()) return "";
        try {
            return object.get(key).getAsString();
        } catch (Exception e) {
            return "";
        }
    }

    private static String stringAt(JsonArray array, int index) {
        if (array == null || index < 0 || index >= array.size()) return "";
        JsonElement element = array.get(index);
        if (element == null || element.isJsonNull()) return "";
        try {
            return element.getAsString();
        } catch (Exception e) {
            return "";
        }
    }

    private static double numberAt(JsonArray array, int index) {
        if (array == null || index < 0 || index >= array.size()) return 0;
        JsonElement element = array.get(index);
        if (element == null || !element.isJsonPrimitive()) return 0;
        try {
            return element.getAsDouble();
        } catch (Exception e) {
            return 0;
        }
    }
}
