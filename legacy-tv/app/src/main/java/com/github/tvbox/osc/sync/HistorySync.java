package com.github.tvbox.osc.sync;

import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.widget.Toast;

import com.github.catvod.net.OkHttp;
import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.base.App;
import com.github.tvbox.osc.bean.VodInfo;
import com.github.tvbox.osc.cache.VodRecord;
import com.github.tvbox.osc.cache.VodRecordDao;
import com.github.tvbox.osc.data.AppDataBase;
import com.github.tvbox.osc.data.AppDataManager;
import com.github.tvbox.osc.event.HistoryStateEvent;
import com.github.tvbox.osc.event.RefreshEvent;
import com.github.tvbox.osc.util.HawkConfig;
import com.github.tvbox.osc.util.LOG;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.orhanobut.hawk.Hawk;

import org.greenrobot.eventbus.EventBus;

import java.util.List;
import java.util.Locale;
import java.util.Map;

import okhttp3.FormBody;

/**
 * Passive history sync, wire-compatible with the Android phone app's
 * {@code POST /action?do=sync&type=history&mode={0|1|2}&device={Device}}.
 *
 * <p>The peer drives the direction: mode 0 = receive + send back, 1 = receive
 * only, 2 = send back only. This device never initiates a sync on its own.</p>
 */
public final class HistorySync {

    /** Same separator as the phone app's AppDatabase.SYMBOL. */
    private static final String SYMBOL = "@@@";
    /** Same sentinel as C.TIME_UNSET / the phone's History defaults. */
    private static final long TIME_UNSET = -9223372036854775807L;
    private static final int MAX_TARGETS = 20000;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Gson GSON = new Gson();

    private HistorySync() {
    }

    /** Entry point called by the /action server routes. */
    public static void handle(Map<String, String> params) {
        if (params == null) return;
        if (!"history".equals(params.get("type"))) return;
        String mode = TextUtils.isEmpty(params.get("mode")) ? "0" : params.get("mode");
        boolean force = "true".equals(params.get("force"));
        String incomingUrl = configUrl(params.get("config"));
        String localUrl = Hawk.get(HawkConfig.API_URL, "");
        LOG.i("echo-history-sync request mode=" + mode + " force=" + force + " configMatch=" + incomingUrl.equals(localUrl)
                + " device=" + (params.get("device") != null) + " targets=" + params.get("targets"));
        // History only syncs when both devices selected the same source; otherwise
        // neither send nor receive (mirrors the phone app).
        if (TextUtils.isEmpty(incomingUrl) || !incomingUrl.equals(localUrl)) {
            toast("两端当前片源不同，未同步历史记录");
            return;
        }
        if ((mode.equals("0") || mode.equals("2")) && !TextUtils.isEmpty(params.get("device"))) {
            sendBack(params.get("device"));
        }
        if (mode.equals("0") || mode.equals("1")) {
            receive(params.get("targets"), force);
        }
    }

    private static void receive(String targetsJson, boolean force) {
        if (TextUtils.isEmpty(targetsJson)) return;
        JsonArray targets;
        try {
            targets = JsonParser.parseString(targetsJson).getAsJsonArray();
        } catch (Throwable th) {
            LOG.e("history-sync parse targets: " + th.getMessage());
            return;
        }
        try {
            AppDataBase db = AppDataManager.get();
            VodRecordDao dao = db.getVodRecordDao();
            if (force) dao.deleteAll();
            List<VodRecord> local = dao.getAll(MAX_TARGETS);
            int imported = 0, updated = 0, skipped = 0;
            for (JsonElement element : targets) {
                if (!element.isJsonObject()) continue;
                int result = apply(dao, local, element.getAsJsonObject());
                if (result == 1) imported++;
                else if (result == 2) updated++;
                else skipped++;
            }
            LOG.i("echo-history-sync receive imported=" + imported + " updated=" + updated + " skipped=" + skipped);
        } catch (Throwable th) {
            LOG.e("history-sync receive: " + th.getMessage());
        }
        refreshHistory();
    }

    /** @return 1 imported, 2 updated, 0 skipped. */
    private static int apply(VodRecordDao dao, List<VodRecord> local, JsonObject remote) {
        String[] parts = splitKey(string(remote, "key"));
        if (parts == null) return 0;
        String sourceKey = parts[0];
        String vodId = parts[1];
        long incomingTime = number(remote, "createTime");
        VodRecord record = dao.getVodRecord(sourceKey, vodId);
        if (record == null) record = findByName(local, string(remote, "vodName"));
        if (record != null) {
            // Keep the newer record; only refresh episode/time, keep local line/cover (phone mergeProgress).
            if (record.updateTime > incomingTime) return 0;
            VodInfo info = parseInfo(record);
            if (info == null) info = new VodInfo();
            info.id = vodId;
            info.sourceKey = sourceKey;
            if (TextUtils.isEmpty(info.name)) info.name = string(remote, "vodName");
            if (TextUtils.isEmpty(info.pic)) info.pic = string(remote, "vodPic");
            info.playNote = string(remote, "vodRemarks");
            info.reverseSort = bool(remote, "revSort");
            record.updateTime = incomingTime;
            record.dataJson = GSON.toJson(info);
            dao.insert(record);
            return 2;
        } else if (ApiConfig.get().getSource(sourceKey) != null) {
            // Only import when the source exists locally, so the TV cannot get
            // history entries that it cannot open.
            VodInfo info = new VodInfo();
            info.id = vodId;
            info.sourceKey = sourceKey;
            info.name = string(remote, "vodName");
            info.pic = string(remote, "vodPic");
            info.playFlag = string(remote, "vodFlag");
            info.playNote = string(remote, "vodRemarks");
            info.reverseSort = bool(remote, "revSort");
            VodRecord record2 = new VodRecord();
            record2.sourceKey = sourceKey;
            record2.vodId = vodId;
            record2.updateTime = incomingTime;
            record2.dataJson = GSON.toJson(info);
            dao.insert(record2);
            return 1;
        }
        return 0;
    }

    private static void sendBack(final String deviceJson) {
        final String ip = deviceAddress(deviceJson);
        if (TextUtils.isEmpty(ip)) return;
        LOG.i("echo-history-sync send to " + ip);
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    FormBody.Builder body = new FormBody.Builder();
                    body.add("config", configJson());
                    body.add("targets", targetsJson());
                    OkHttp.newCall(ip + "/action?do=sync&mode=0&type=history", body.build(), "history-sync").execute().close();
                } catch (Throwable th) {
                    LOG.e("history-sync send: " + th.getMessage());
                }
            }
        }, "history-sync-send").start();
    }

    /** Serialize local history in the phone app's History JSON shape. */
    private static String targetsJson() {
        JsonArray array = new JsonArray();
        try {
            List<VodRecord> records = AppDataManager.get().getVodRecordDao().getAll(MAX_TARGETS);
            for (VodRecord record : records) array.add(historyJson(record));
        } catch (Throwable th) {
            LOG.e("history-sync export: " + th.getMessage());
        }
        return array.toString();
    }

    private static JsonObject historyJson(VodRecord record) {
        VodInfo info = parseInfo(record);
        JsonObject value = new JsonObject();
        value.addProperty("key", safe(record.sourceKey) + SYMBOL + safe(record.vodId));
        value.addProperty("vodPic", info == null || info.pic == null ? "" : info.pic);
        value.addProperty("vodName", info == null || TextUtils.isEmpty(info.name) ? safe(record.vodId) : info.name);
        value.addProperty("vodFlag", info == null || info.playFlag == null ? "" : info.playFlag);
        value.addProperty("vodRemarks", info == null || info.playNote == null ? "" : info.playNote);
        value.addProperty("episodeUrl", "");
        value.addProperty("revSort", info != null && info.reverseSort);
        value.addProperty("revPlay", false);
        value.addProperty("createTime", record.updateTime);
        value.addProperty("opening", TIME_UNSET);
        value.addProperty("ending", TIME_UNSET);
        value.addProperty("position", TIME_UNSET);
        value.addProperty("duration", TIME_UNSET);
        value.addProperty("speed", 1.0f);
        value.addProperty("scale", -1);
        value.addProperty("cid", 1);
        value.addProperty("sourceKey", safe(record.sourceKey));
        return value;
    }

    private static String configJson() {
        JsonObject config = new JsonObject();
        config.addProperty("url", Hawk.get(HawkConfig.API_URL, ""));
        return config.toString();
    }

    private static String configUrl(String json) {
        if (TextUtils.isEmpty(json)) return "";
        try {
            JsonObject object = JsonParser.parseString(json).getAsJsonObject();
            JsonElement url = object.get("url");
            return url == null || url.isJsonNull() ? "" : url.getAsString();
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String deviceAddress(String json) {
        if (TextUtils.isEmpty(json)) return "";
        try {
            JsonObject object = JsonParser.parseString(json).getAsJsonObject();
            JsonElement ip = object.get("ip");
            if (ip == null || ip.isJsonNull()) return "";
            String value = ip.getAsString();
            if (TextUtils.isEmpty(value)) return "";
            if (!value.startsWith("http://") && !value.startsWith("https://")) value = "http://" + value;
            while (value.endsWith("/")) value = value.substring(0, value.length() - 1);
            return value;
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static VodRecord findByName(List<VodRecord> records, String name) {
        String target = normalizeName(name);
        if (target.isEmpty()) return null;
        for (VodRecord record : records) {
            VodInfo info = parseInfo(record);
            if (info != null && normalizeName(info.name).equals(target)) return record;
        }
        return null;
    }

    private static VodInfo parseInfo(VodRecord record) {
        try {
            if (record.dataJson == null || record.dataJson.isEmpty()) return null;
            return GSON.fromJson(record.dataJson, VodInfo.class);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String normalizeName(String value) {
        if (value == null) return "";
        return value.trim().replaceAll("[\\s\\p{Z}]+", " ").toLowerCase(Locale.ROOT);
    }

    private static String[] splitKey(String key) {
        if (TextUtils.isEmpty(key)) return null;
        int index = key.indexOf(SYMBOL);
        if (index <= 0 || index + SYMBOL.length() >= key.length()) return null;
        return new String[]{key.substring(0, index), key.substring(index + SYMBOL.length())};
    }

    private static void refreshHistory() {
        MAIN.post(new Runnable() {
            @Override
            public void run() {
                EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_HISTORY_REFRESH));
                EventBus.getDefault().post(new HistoryStateEvent(HistoryStateEvent.TYPE_TOP));
            }
        });
    }

    private static void toast(final String message) {
        MAIN.post(new Runnable() {
            @Override
            public void run() {
                Toast.makeText(App.getInstance(), message, Toast.LENGTH_SHORT).show();
            }
        });
    }

    private static String string(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value == null || value.isJsonNull() ? "" : value.getAsString();
    }

    private static long number(JsonObject object, String key) {
        JsonElement value = object.get(key);
        try {
            return value == null || value.isJsonNull() ? 0L : value.getAsLong();
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    private static boolean bool(JsonObject object, String key) {
        JsonElement value = object.get(key);
        try {
            return value != null && !value.isJsonNull() && value.getAsBoolean();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }
}
