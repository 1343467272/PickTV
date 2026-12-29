package com.github.tvbox.osc.migration;

import android.content.Context;
import android.os.Build;
import android.text.TextUtils;
import android.util.Base64;
import android.webkit.CookieManager;

import com.github.tvbox.osc.BuildConfig;
import com.github.tvbox.osc.bean.VodInfo;
import com.github.tvbox.osc.cache.Cache;
import com.github.tvbox.osc.cache.VodCollect;
import com.github.tvbox.osc.cache.VodRecord;
import com.github.tvbox.osc.data.AppDataBase;
import com.github.tvbox.osc.data.AppDataManager;
import com.github.tvbox.osc.util.HawkConfig;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.orhanobut.hawk.Hawk;

import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class MigrationStore {

    private static final String SYMBOL = "@@@";
    private static final String CACHE_PREFIX = "legacy.room.";
    private static final Charset UTF_8 = Charset.forName("UTF-8");
    private static final Gson GSON = new Gson();
    private static final String[] PREFERENCE_KEYS = {
            HawkConfig.HOME_API, HawkConfig.DEFAULT_PARSE, HawkConfig.PARSE_WEBVIEW,
            HawkConfig.PLAY_SCALE, HawkConfig.LIVE_PLAY_SCALE, HawkConfig.PLAY_TIME_STEP,
            HawkConfig.HOME_REC, HawkConfig.HISTORY_NUM, HawkConfig.HISTORY_MERGE,
            HawkConfig.SEARCH_VIEW, HawkConfig.LIVE_CHANNEL, HawkConfig.LIVE_CHANNEL_REVERSE,
            HawkConfig.LIVE_CROSS_GROUP, HawkConfig.LIVE_CONNECT_TIMEOUT,
            HawkConfig.LIVE_SHOW_NET_SPEED, HawkConfig.LIVE_SHOW_RESOLUTION,
            HawkConfig.LIVE_SHOW_TIME, HawkConfig.FAST_SEARCH_MODE,
            HawkConfig.SUBTITLE_TEXT_SIZE, HawkConfig.SUBTITLE_TIME_DELAY,
            HawkConfig.SUBTITLE_EXO_SCALE, HawkConfig.SUBTITLE_EXO_POSITION,
            HawkConfig.M3U8_PURIFY,
            HawkConfig.AUTO_SWITCH_LINE, HawkConfig.SEARCH_HISTORY,
            HawkConfig.DANMU_OPEN, HawkConfig.DANMU_MAX_LINE, HawkConfig.DANMU_SPEED,
            HawkConfig.DANMU_ALPHA, HawkConfig.DANMU_SIZE_SCALE,
            HawkConfig.DANMU_RANDOM_COLOR, HawkConfig.DANMU_API
    };

    private MigrationStore() {
    }

    public static JsonObject capture(Context context) {
        JsonObject archive = emptyArchive();
        archive.addProperty("appVersion", BuildConfig.VERSION_NAME);
        archive.addProperty("exportedAt", System.currentTimeMillis());
        AppDataBase db = AppDataManager.get();
        String vodUrl = Hawk.get(HawkConfig.API_URL, "");
        String liveUrl = Hawk.get(HawkConfig.LIVE_API_URL, "");
        JsonArray configs = archive.getAsJsonArray("configs");
        if (!TextUtils.isEmpty(vodUrl)) configs.add(config(1, 0, vodUrl));
        if (!TextUtils.isEmpty(liveUrl) && !liveUrl.equals(vodUrl)) configs.add(config(2, 1, liveUrl));

        JsonArray favorites = archive.getAsJsonArray("favorites");
        for (VodCollect item : db.getVodCollectDao().getAll()) {
            JsonObject value = new JsonObject();
            value.addProperty("key", key(item.sourceKey, item.vodId));
            value.addProperty("siteName", item.sourceKey);
            value.addProperty("vodName", item.name);
            value.addProperty("vodPic", item.pic);
            value.addProperty("createTime", item.updateTime);
            value.addProperty("type", 0);
            value.addProperty("cid", 1);
            favorites.add(value);
        }

        JsonArray history = archive.getAsJsonArray("history");
        for (VodRecord item : db.getVodRecordDao().getAll(20000)) history.add(history(item));
        collectPreferences(archive.getAsJsonObject("preferences"));
        collectCredentials(db, archive.getAsJsonObject("credentials"));
        collectCookies(archive.getAsJsonObject("cookies"), vodUrl, liveUrl);
        return archive;
    }

    public static void restoreWithRollback(Context context, JsonObject archive, boolean replace) throws Exception {
        MigrationFile.validate(archive);
        JsonObject rollback = capture(context);
        try {
            restore(context, archive, replace);
        } catch (Exception original) {
            try {
                restore(context, rollback, true);
            } catch (Exception rollbackError) {
                original.addSuppressed(rollbackError);
            }
            throw original;
        }
    }

    static void restore(Context context, JsonObject archive, boolean replace) {
        AppDataBase db = AppDataManager.get();
        JsonObject preferences = object(archive, "preferences");
        restoreSources(array(archive, "configs"), preferences);

        if (replace) db.getVodCollectDao().deleteAll();
        for (JsonElement element : array(archive, "favorites")) {
            if (!element.isJsonObject()) continue;
            JsonObject source = element.getAsJsonObject();
            String[] parts = splitKey(string(source, "key"));
            if (parts == null) continue;
            VodCollect current = db.getVodCollectDao().getVodCollect(parts[0], parts[1]);
            long incomingTime = number(source, "createTime", 0);
            if (current != null && current.updateTime > incomingTime) continue;
            VodCollect value = current == null ? new VodCollect() : current;
            value.sourceKey = parts[0];
            value.vodId = parts[1];
            value.name = string(source, "vodName");
            value.pic = string(source, "vodPic");
            value.updateTime = incomingTime;
            db.getVodCollectDao().insert(value);
        }

        if (replace) db.getVodRecordDao().deleteAll();
        for (JsonElement element : array(archive, "history")) {
            if (!element.isJsonObject()) continue;
            JsonObject source = element.getAsJsonObject();
            String[] parts = splitKey(string(source, "key"));
            if (parts == null) continue;
            VodRecord current = db.getVodRecordDao().getVodRecord(parts[0], parts[1]);
            long incomingTime = number(source, "createTime", 0);
            if (current != null && current.updateTime > incomingTime) continue;
            VodInfo info = new VodInfo();
            info.sourceKey = parts[0];
            info.id = parts[1];
            info.name = string(source, "vodName");
            info.pic = string(source, "vodPic");
            info.note = string(source, "vodRemarks");
            info.playFlag = string(source, "vodFlag");
            info.playNote = string(source, "vodRemarks");
            info.reverseSort = bool(source, "revSort", false);
            VodRecord value = current == null ? new VodRecord() : current;
            value.sourceKey = parts[0];
            value.vodId = parts[1];
            value.updateTime = incomingTime;
            value.dataJson = GSON.toJson(info);
            db.getVodRecordDao().insert(value);
        }

        restorePreferences(preferences);
        restorePreferences(object(archive, "unknownPreferences"));
        restoreCredentials(db, object(archive, "credentials"), replace);
        restoreCookies(object(archive, "cookies"), replace);
        // Deliberately do not read or persist the optional watchParty object.
    }

    private static JsonObject emptyArchive() {
        JsonObject root = new JsonObject();
        root.addProperty("formatVersion", 2);
        root.addProperty("appVersion", "");
        root.addProperty("exportedAt", 0);
        JsonObject selection = new JsonObject();
        selection.addProperty("sources", true);
        selection.addProperty("favorites", true);
        selection.addProperty("history", true);
        selection.addProperty("preferences", true);
        selection.addProperty("credentials", true);
        selection.addProperty("cookies", true);
        selection.addProperty("devices", false);
        selection.addProperty("unknownPreferences", true);
        root.add("selection", selection);
        for (String key : new String[]{"configs", "sites", "lives", "favorites", "history", "tracks", "devices"}) root.add(key, new JsonArray());
        for (String key : new String[]{"preferences", "credentials", "unknownPreferences", "cookies"}) root.add(key, new JsonObject());
        root.addProperty("cookieRegistryComplete", false);
        return root;
    }

    private static JsonObject config(int id, int type, String url) {
        JsonObject value = new JsonObject();
        value.addProperty("id", id);
        value.addProperty("type", type);
        value.addProperty("time", System.currentTimeMillis());
        value.addProperty("url", url);
        value.addProperty("name", type == 0 ? "PickTV Legacy" : "PickTV Legacy Live");
        return value;
    }

    private static JsonObject history(VodRecord record) {
        JsonObject value = new JsonObject();
        VodInfo info = null;
        try {
            info = GSON.fromJson(record.dataJson, VodInfo.class);
        } catch (RuntimeException ignored) {
        }
        value.addProperty("key", key(record.sourceKey, record.vodId));
        value.addProperty("vodPic", info == null ? "" : info.pic);
        value.addProperty("vodName", info == null ? record.vodId : info.name);
        value.addProperty("vodFlag", info == null ? "" : info.playFlag);
        value.addProperty("vodRemarks", info == null ? "" : info.playNote);
        value.addProperty("episodeUrl", "");
        value.addProperty("revSort", info != null && info.reverseSort);
        value.addProperty("revPlay", false);
        value.addProperty("createTime", record.updateTime);
        value.addProperty("opening", -9223372036854775807L);
        value.addProperty("ending", -9223372036854775807L);
        value.addProperty("position", -9223372036854775807L);
        value.addProperty("duration", -9223372036854775807L);
        value.addProperty("speed", 1.0f);
        value.addProperty("scale", -1);
        value.addProperty("cid", 1);
        return value;
    }

    private static void collectPreferences(JsonObject target) {
        for (String key : PREFERENCE_KEYS) {
            Object value = Hawk.get(key);
            if (value != null) target.add(key, GSON.toJsonTree(value));
        }
        target.addProperty("config_0", Hawk.get(HawkConfig.API_URL, ""));
        target.addProperty("config_1", Hawk.get(HawkConfig.LIVE_API_URL, ""));
    }

    private static void collectCredentials(AppDataBase db, JsonObject target) {
        List<Cache> caches = db.getCacheDao().getAll();
        for (Cache cache : caches) {
            if (cache.data == null || cache.data.length > 1024 * 1024) continue;
            target.addProperty(CACHE_PREFIX + cache.key, Base64.encodeToString(cache.data, Base64.NO_WRAP));
        }
    }

    private static void collectCookies(JsonObject target, String... urls) {
        CookieManager manager = CookieManager.getInstance();
        for (String url : urls) {
            if (TextUtils.isEmpty(url)) continue;
            String cookie = manager.getCookie(url);
            if (!TextUtils.isEmpty(cookie)) target.addProperty(url, cookie);
        }
    }

    private static void restoreSources(JsonArray configs, JsonObject preferences) {
        Map<Integer, String> candidates = new HashMap<Integer, String>();
        for (JsonElement element : configs) {
            if (!element.isJsonObject()) continue;
            JsonObject config = element.getAsJsonObject();
            String url = string(config, "url");
            if (!TextUtils.isEmpty(url) && !candidates.containsKey(MigrationFile.integer(config, "type", 0))) {
                candidates.put(MigrationFile.integer(config, "type", 0), url);
            }
        }
        String vod = string(preferences, "config_0");
        String live = string(preferences, "config_1");
        if (TextUtils.isEmpty(vod)) vod = candidates.get(0);
        if (TextUtils.isEmpty(live)) live = candidates.get(1);
        if (!TextUtils.isEmpty(vod)) Hawk.put(HawkConfig.API_URL, vod);
        if (!TextUtils.isEmpty(live)) Hawk.put(HawkConfig.LIVE_API_URL, live);
    }

    private static void restorePreferences(JsonObject values) {
        for (Map.Entry<String, JsonElement> entry : values.entrySet()) {
            String key = entry.getKey();
            if (key.startsWith("watch_party_") || key.startsWith(CACHE_PREFIX) || key.startsWith("config_")) continue;
            JsonElement value = entry.getValue();
            if (value == null || value instanceof JsonNull) continue;
            if (value.isJsonPrimitive()) {
                JsonPrimitive primitive = value.getAsJsonPrimitive();
                if (primitive.isBoolean()) Hawk.put(key, primitive.getAsBoolean());
                else if (primitive.isString()) Hawk.put(key, primitive.getAsString());
                else if (primitive.isNumber()) {
                    double number = primitive.getAsDouble();
                    long integral = primitive.getAsLong();
                    if (number != integral) Hawk.put(key, primitive.getAsFloat());
                    else if (integral <= Integer.MAX_VALUE && integral >= Integer.MIN_VALUE) Hawk.put(key, (int) integral);
                    else Hawk.put(key, integral);
                }
            } else {
                Hawk.put(key, GSON.fromJson(value, Object.class));
            }
        }
    }

    private static void restoreCredentials(AppDataBase db, JsonObject values, boolean replace) {
        if (replace) db.getCacheDao().deleteAll();
        for (Map.Entry<String, JsonElement> entry : values.entrySet()) {
            if (entry.getKey().startsWith(CACHE_PREFIX)) {
                try {
                    Cache cache = new Cache();
                    cache.key = entry.getKey().substring(CACHE_PREFIX.length());
                    cache.data = Base64.decode(entry.getValue().getAsString(), Base64.DEFAULT);
                    db.getCacheDao().save(cache);
                } catch (RuntimeException ignored) {
                }
            } else if (entry.getKey().startsWith("cache_") && entry.getValue().isJsonPrimitive()) {
                Hawk.put(entry.getKey(), entry.getValue().getAsString());
            }
        }
    }

    @SuppressWarnings("deprecation")
    private static void restoreCookies(JsonObject cookies, boolean replace) {
        CookieManager manager = CookieManager.getInstance();
        if (replace) {
            if (Build.VERSION.SDK_INT >= 21) manager.removeAllCookies(null);
            else manager.removeAllCookie();
        }
        for (Map.Entry<String, JsonElement> entry : cookies.entrySet()) {
            if (!entry.getValue().isJsonPrimitive()) continue;
            manager.setCookie(entry.getKey(), entry.getValue().getAsString());
        }
        if (Build.VERSION.SDK_INT >= 21) manager.flush();
        else android.webkit.CookieSyncManager.getInstance().sync();
    }

    private static String key(String source, String vodId) {
        return safe(source) + SYMBOL + safe(vodId);
    }

    private static String[] splitKey(String key) {
        int index = key.indexOf(SYMBOL);
        if (index <= 0 || index + SYMBOL.length() >= key.length()) return null;
        return new String[]{key.substring(0, index), key.substring(index + SYMBOL.length())};
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }

    private static JsonArray array(JsonObject object, String name) {
        return object.has(name) && object.get(name).isJsonArray() ? object.getAsJsonArray(name) : new JsonArray();
    }

    private static JsonObject object(JsonObject object, String name) {
        return object.has(name) && object.get(name).isJsonObject() ? object.getAsJsonObject(name) : new JsonObject();
    }

    private static String string(JsonObject object, String name) {
        try {
            return object.has(name) && !object.get(name).isJsonNull() ? object.get(name).getAsString() : "";
        } catch (RuntimeException e) {
            return "";
        }
    }

    private static long number(JsonObject object, String name, long fallback) {
        try {
            return object.has(name) ? object.get(name).getAsLong() : fallback;
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    private static boolean bool(JsonObject object, String name, boolean fallback) {
        try {
            return object.has(name) ? object.get(name).getAsBoolean() : fallback;
        } catch (RuntimeException e) {
            return fallback;
        }
    }
}
