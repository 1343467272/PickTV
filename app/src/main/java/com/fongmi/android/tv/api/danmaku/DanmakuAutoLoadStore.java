package com.fongmi.android.tv.api.danmaku;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * Per-show override of the 「自动加载弹幕」 switch (设置 → 弹幕 → 自动搜索).
 *
 * <p>The switch used to be one global preference, so turning it off for one show turned it off for
 * every show, and turning it on again for a show the user did not want danmaku on brought the
 * noise back everywhere. A show can now deviate from the global default: the record lives in the
 * same {@code danmaku-history.json} document as {@link DanmakuManualSourceStore} under
 * {@code _auto_load}, keyed by {@code DanmakuApi.contextKey(title)} so all episodes of one show
 * share the setting and a different show keeps its own.</p>
 *
 * <p>No record means "follow the global switch", which is why {@link #get} returns {@code null}
 * instead of a boolean. Pure {@code java} + Gson keeps it unit testable.</p>
 */
public final class DanmakuAutoLoadStore {

    public static final String ROOT_KEY = "_auto_load";

    private DanmakuAutoLoadStore() {
    }

    /**
     * The show's own setting, or {@code null} when it never set one and has to follow the global
     * switch. A malformed record counts as "no record" so a broken document cannot silently turn
     * auto-loading off for a show the user never touched.
     */
    public static Boolean get(JsonObject root, String context) {
        if (root == null || context == null || context.isEmpty()) return null;
        JsonObject byContext = object(root);
        if (byContext == null) return null;
        JsonElement element = byContext.get(context);
        if (element == null || element.isJsonNull()) return null;
        try {
            // 兼容直接写成布尔值的旧记录（{"剧名": true}）；其它类型一律当作「没有记录」。
            if (element.isJsonPrimitive()) {
                return element.getAsJsonPrimitive().isBoolean() ? element.getAsBoolean() : null;
            }
            if (!element.isJsonObject()) return null;
            JsonObject record = element.getAsJsonObject();
            JsonElement enabled = record.get("enabled");
            return enabled == null || enabled.isJsonNull() ? null : enabled.getAsBoolean();
        } catch (Exception e) {
            return null;
        }
    }

    /** Stores the show's own switch value; it no longer follows the global switch. */
    public static boolean set(JsonObject root, String context, boolean enabled) {
        if (root == null || context == null || context.isEmpty()) return false;
        JsonObject record = new JsonObject();
        record.addProperty("enabled", enabled);
        record.addProperty("updated_at", System.currentTimeMillis() / 1000L);
        ensureRoot(root).add(context, record);
        return true;
    }

    /** Forgets the show's own value so it follows the global switch again. */
    public static boolean clear(JsonObject root, String context) {
        if (root == null || context == null || context.isEmpty()) return false;
        JsonObject byContext = object(root);
        if (byContext == null || !byContext.has(context)) return false;
        byContext.remove(context);
        if (byContext.isEmpty()) root.remove(ROOT_KEY);
        return true;
    }

    /** Shows that explicitly turned auto-loading on, i.e. the ones the global switch cannot stop. */
    public static int enabledCount(JsonObject root) {
        JsonObject byContext = object(root);
        if (byContext == null) return 0;
        int count = 0;
        for (String context : new java.util.ArrayList<>(byContext.keySet())) {
            if (Boolean.TRUE.equals(get(root, context))) count++;
        }
        return count;
    }

    private static JsonObject object(JsonObject root) {
        if (root == null) return null;
        JsonElement element = root.get(ROOT_KEY);
        return element != null && element.isJsonObject() ? element.getAsJsonObject() : null;
    }

    private static JsonObject ensureRoot(JsonObject root) {
        JsonElement element = root.get(ROOT_KEY);
        if (element != null && element.isJsonObject()) return element.getAsJsonObject();
        JsonObject created = new JsonObject();
        root.add(ROOT_KEY, created);
        return created;
    }
}
