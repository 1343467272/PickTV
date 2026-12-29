package com.fongmi.android.tv.gson;

import com.fongmi.android.tv.bean.SkipSegment;
import com.google.gson.JsonArray;
import com.google.gson.JsonDeserializationContext;
import com.google.gson.JsonDeserializer;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;

/**
 * Parses the {@code skips} field of a play result.
 *
 * <p>Three shapes are accepted, because sites in the wild use all of them:</p>
 * <pre>
 * [{"type":"opening","start":90000,"end":180000}, {"type":"ending","start":1300000}]
 * {"opening":[90000,180000], "ending":[1300000,null]}
 * "{\"opening\":[90000,180000]}"
 * </pre>
 *
 * <p>Anything that cannot be understood is dropped instead of failing the whole result: a broken
 * skip hint must never stop an episode from playing.</p>
 */
public class SkipAdapter implements JsonDeserializer<List<SkipSegment>> {

    @Override
    public List<SkipSegment> deserialize(JsonElement json, Type typeOfT, JsonDeserializationContext context) throws JsonParseException {
        List<SkipSegment> items = new ArrayList<>();
        read(json, items);
        return items;
    }

    private void read(JsonElement json, List<SkipSegment> out) {
        if (json == null || json.isJsonNull()) return;
        if (json.isJsonPrimitive() && json.getAsJsonPrimitive().isString()) {
            readString(json.getAsString(), out);
            return;
        }
        if (json.isJsonArray()) {
            for (JsonElement element : json.getAsJsonArray()) readItem(element, null, out);
            return;
        }
        if (!json.isJsonObject()) return;
        JsonObject object = json.getAsJsonObject();
        if (object.has("type") || object.has("start")) {
            readItem(object, null, out);
            return;
        }
        for (String type : object.keySet()) readItem(object.get(type), type, out);
    }

    private void readString(String text, List<SkipSegment> out) {
        if (text == null) return;
        String trimmed = text.trim();
        if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
            try {
                read(com.fongmi.android.tv.App.gson().fromJson(trimmed, JsonElement.class), out);
            } catch (Exception ignored) {
            }
        }
    }

    /** @param type key of the surrounding map, or null when the element carries its own type */
    private void readItem(JsonElement element, String type, List<SkipSegment> out) {
        if (element == null || element.isJsonNull()) return;
        Long start;
        Long end;
        String itemType = type;
        if (element.isJsonArray()) {
            JsonArray array = element.getAsJsonArray();
            if (array.size() == 0) return;
            start = number(array.get(0));
            end = array.size() > 1 ? number(array.get(1)) : null;
        } else if (element.isJsonObject()) {
            JsonObject object = element.getAsJsonObject();
            if (object.has("type")) itemType = string(object.get("type"));
            start = number(first(object, "start", "from"));
            end = number(first(object, "end", "to"));
        } else {
            start = number(element);
            end = null;
        }
        if (start == null || itemType == null) return;
        SkipSegment segment = new SkipSegment(itemType, start, end);
        if (segment.isValid()) out.add(segment);
    }

    private JsonElement first(JsonObject object, String primary, String alias) {
        if (object.has(primary)) return object.get(primary);
        return object.has(alias) ? object.get(alias) : null;
    }

    private String string(JsonElement element) {
        if (element == null || element.isJsonNull()) return null;
        try {
            return element.getAsString();
        } catch (Exception e) {
            return null;
        }
    }

    private Long number(JsonElement element) {
        if (element == null || element.isJsonNull()) return null;
        try {
            if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) {
                String text = element.getAsString().trim();
                return text.isEmpty() ? null : Long.parseLong(text);
            }
            return element.getAsLong();
        } catch (Exception e) {
            return null;
        }
    }
}
