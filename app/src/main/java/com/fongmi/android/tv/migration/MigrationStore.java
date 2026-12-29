package com.fongmi.android.tv.migration;

import android.content.Context;
import android.content.SharedPreferences;
import android.webkit.CookieManager;

import androidx.sqlite.db.SupportSQLiteDatabase;

import com.fongmi.android.tv.BuildConfig;
import com.fongmi.android.tv.bean.Config;
import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.bean.HistorySyncPolicy;
import com.fongmi.android.tv.bean.Keep;
import com.fongmi.android.tv.bean.Track;
import com.fongmi.android.tv.db.AppDatabase;
import com.fongmi.android.tv.watchparty.WatchPartySetting;
import com.github.catvod.utils.Prefers;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class MigrationStore {

    public record HistorySyncResult(int imported, int updated, int skipped) {}

    private static final int MAX_ITEMS = 20_000;

    private MigrationStore() {
    }

    public static MigrationArchiveV2 capture(Context context, MigrationSelection selection) {
        MigrationArchiveV2 archive = new MigrationArchiveV2();
        archive.appVersion = BuildConfig.VERSION_NAME;
        archive.exportedAt = System.currentTimeMillis();
        archive.selection = selection;
        AppDatabase db = AppDatabase.get();
        if (selection.sources || selection.favorites || selection.history) {
            archive.configs = db.getConfigDao().findAll();
            if (!selection.sources) {
                // Keep only URL/type/name mapping metadata for history sync.
                for (Config config : archive.configs) {
                    config.setJson("");
                    config.setLogo("");
                    config.setHome("");
                    config.setParse("");
                }
            }
        }
        if (selection.sources) {
            archive.sites = db.getSiteDao().findAll();
            archive.lives = db.getLiveDao().findAll();
        }
        if (selection.favorites) archive.favorites = db.getKeepDao().findAll();
        if (selection.history) {
            archive.history = db.getHistoryDao().findAll();
            archive.tracks = db.getTrackDao().findAll();
        }
        if (selection.devices) archive.devices = db.getDeviceDao().findAll();
        collectPreferences(archive, selection);
        if (selection.watchParty) {
            archive.watchParty = new MigrationArchiveV2.WatchPartySecrets();
            WatchPartySetting.exportTo(context, archive.watchParty);
        }
        if (selection.cookies) collectCookies(archive);
        validate(archive);
        return archive;
    }

    public static void restore(Context context, MigrationArchiveV2 archive, MigrationSelection selected, boolean replace) {
        validate(archive);
        selected.normalizeDependencies(replace);
        AppDatabase db = AppDatabase.get();
        db.runInTransaction(() -> restoreDatabase(db, archive, selected, replace));
        restorePreferences(archive, selected, replace);
        if (selected.watchParty && archive.watchParty != null) WatchPartySetting.importFrom(context, archive.watchParty);
        if (selected.cookies) restoreCookies(archive.cookies, replace);
    }

    public static HistorySyncResult restoreHistory(MigrationArchiveV2 archive) {
        validate(archive);
        AppDatabase db = AppDatabase.get();
        final HistorySyncResult[] result = {new HistorySyncResult(0, 0, 0)};
        db.runInTransaction(() -> {
            Map<Integer, Integer> configIds = mergeConfigs(db, archive.configs, false);
            result[0] = mergeHistory(db, archive.history, archive.tracks, configIds, false);
        });
        return result[0];
    }

    private static void restoreDatabase(AppDatabase db, MigrationArchiveV2 archive, MigrationSelection selected, boolean replace) {
        SupportSQLiteDatabase sql = db.getOpenHelper().getWritableDatabase();
        if (replace && selected.sources) {
            sql.execSQL("DELETE FROM Site");
            sql.execSQL("DELETE FROM Live");
            sql.execSQL("DELETE FROM Config");
        }
        Map<Integer, Integer> configIds = mergeConfigs(db, archive.configs, selected.sources);
        if (selected.sources) {
            db.getSiteDao().insertOrUpdate(archive.sites);
            db.getLiveDao().insertOrUpdate(archive.lives);
        }
        if (replace && selected.favorites) sql.execSQL("DELETE FROM Keep");
        if (selected.favorites) mergeFavorites(db, archive.favorites, configIds, replace);
        if (replace && selected.history) {
            db.getHistoryDao().delete();
            db.getTrackDao().delete();
        }
        if (selected.history) mergeHistory(db, archive.history, archive.tracks, configIds, replace);
        if (replace && selected.devices) db.getDeviceDao().delete();
        if (selected.devices) mergeDevices(db, archive.devices);
    }

    private static Map<Integer, Integer> mergeConfigs(AppDatabase db, List<Config> incoming, boolean importSources) {
        Map<Integer, Integer> ids = new HashMap<>();
        for (Config source : incoming) {
            int oldId = source.getId();
            Config local = db.getConfigDao().find(source.getUrl(), source.getType());
            if (local == null && source.getUrl() != null) {
                String normalized = normalizeConfigUrl(source.getUrl());
                for (Config candidate : db.getConfigDao().findAll()) {
                    if (candidate.getType() == source.getType() && normalized.equals(normalizeConfigUrl(candidate.getUrl()))) {
                        local = candidate;
                        break;
                    }
                }
            }
            if (!importSources) {
                if (local != null) ids.put(oldId, local.getId());
                continue;
            }
            Config copy = clone(source, Config.class);
            if (local != null) {
                copy.setId(local.getId());
                db.getConfigDao().update(copy);
                ids.put(oldId, local.getId());
            } else {
                copy.setId(0);
                long id = db.getConfigDao().insert(copy);
                if (id > 0) ids.put(oldId, (int) id);
            }
        }
        return ids;
    }

    private static String normalizeConfigUrl(String value) {
        if (value == null) return "";
        return value.trim().replaceAll("/+$", "");
    }

    private static void mergeFavorites(AppDatabase db, List<Keep> incoming, Map<Integer, Integer> ids, boolean replace) {
        Map<String, Keep> current = new HashMap<>();
        if (!replace) for (Keep item : db.getKeepDao().findAll()) current.put(item.getKey(), item);
        for (Keep source : incoming) {
            Integer cid = ids.get(source.getCid());
            if (source.getType() == 0 && cid == null) continue;
            Keep copy = clone(source, Keep.class);
            if (cid != null) copy.setCid(cid);
            Keep old = current.get(copy.getKey());
            if (old == null || copy.getCreateTime() > old.getCreateTime()) db.getKeepDao().insertOrUpdate(copy);
        }
    }

    private static HistorySyncResult mergeHistory(AppDatabase db, List<History> incoming, List<Track> tracks, Map<Integer, Integer> ids, boolean replace) {
        Map<String, History> current = new HashMap<>();
        if (!replace) for (History item : db.getHistoryDao().findAll()) current.put(item.getKey(), item);
        Map<String, List<Track>> tracksByKey = new HashMap<>();
        for (Track track : tracks) tracksByKey.computeIfAbsent(track.getKey(), key -> new ArrayList<>()).add(track);
        int imported = 0;
        int updated = 0;
        int skipped = 0;
        for (History source : incoming) {
            Integer cid = ids.get(source.getCid());
            if (cid == null) { skipped++; continue; }
            History copy = clone(source, History.class);
            copy.setCid(cid);
            String originalKey = copy.getKey();
            String canonicalKey = HistorySyncPolicy.canonicalKey(originalKey, copy.getArchiveSiteKey(), cid);
            if (canonicalKey.isEmpty()) { skipped++; continue; }
            copy.setKey(canonicalKey);
            History old = current.get(copy.getKey());
            if (old != null && copy.getCreateTime() <= old.getCreateTime()) { skipped++; continue; }
            db.getHistoryDao().insertOrUpdate(copy);
            if (!canonicalKey.equals(originalKey)) {
                db.getHistoryDao().delete(cid, originalKey);
                db.getTrackDao().delete(originalKey);
            }
            if (old == null) imported++; else updated++;
            current.put(canonicalKey, copy);
            db.getTrackDao().delete(canonicalKey);
            List<Track> sourceTracks = tracksByKey.getOrDefault(originalKey, List.of());
            if (sourceTracks.isEmpty()) sourceTracks = tracksByKey.getOrDefault(canonicalKey, List.of());
            for (Track sourceTrack : sourceTracks) {
                Track track = clone(sourceTrack, Track.class);
                track.setId(0);
                track.setKey(canonicalKey);
                db.getTrackDao().insert(track);
            }
        }
        return new HistorySyncResult(imported, updated, skipped);
    }

    private static void mergeDevices(AppDatabase db, List<com.fongmi.android.tv.bean.Device> incoming) {
        for (com.fongmi.android.tv.bean.Device source : incoming) {
            com.fongmi.android.tv.bean.Device copy = clone(source, com.fongmi.android.tv.bean.Device.class);
            com.fongmi.android.tv.bean.Device local = db.getDeviceDao().find(copy.getUuid(), copy.getName());
            copy.setId(local == null ? null : local.getId());
            db.getDeviceDao().insertOrUpdate(copy);
        }
    }

    private static void collectPreferences(MigrationArchiveV2 archive, MigrationSelection selection) {
        for (Map.Entry<String, ?> entry : Prefers.getPrefers().getAll().entrySet()) {
            String key = entry.getKey();
            if (isExcluded(key) || WebCookieRegistry.PREF_KEY.equals(key) || key.startsWith("watch_party_")) continue;
            if (key.startsWith("cache_")) {
                if (selection.credentials) archive.credentials.put(key, entry.getValue());
            } else if (isUnknownPluginKey(key)) {
                if (selection.unknownPreferences) archive.unknownPreferences.put(key, entry.getValue());
            } else if (selection.preferences) {
                archive.preferences.put(key, entry.getValue());
            }
        }
    }

    private static void restorePreferences(MigrationArchiveV2 archive, MigrationSelection selected, boolean replace) {
        SharedPreferences preferences = Prefers.getPrefers();
        SharedPreferences.Editor editor = preferences.edit();
        if (replace) {
            for (String key : preferences.getAll().keySet()) {
                if (isExcluded(key) || WebCookieRegistry.PREF_KEY.equals(key) || key.startsWith("watch_party_")) continue;
                if (selected.credentials && key.startsWith("cache_")) editor.remove(key);
                else if (selected.unknownPreferences && isUnknownPluginKey(key)) editor.remove(key);
                else if (selected.preferences && !key.startsWith("cache_") && !isUnknownPluginKey(key)) editor.remove(key);
            }
        }
        if (selected.preferences) putAll(editor, archive.preferences);
        if (selected.credentials) putAll(editor, archive.credentials);
        if (selected.unknownPreferences) putAll(editor, archive.unknownPreferences);
        if (!editor.commit()) throw new IllegalStateException("Unable to save imported preferences");
    }

    private static void putAll(SharedPreferences.Editor editor, Map<String, Object> values) {
        for (Map.Entry<String, Object> entry : values.entrySet()) {
            String key = normalizePreferenceKey(entry.getKey());
            Object value = entry.getValue();
            if (isExcluded(key) || key.startsWith("watch_party_") || WebCookieRegistry.PREF_KEY.equals(key)) continue;
            if (value instanceof Boolean item) editor.putBoolean(key, item);
            else if (value instanceof String item) editor.putString(key, item);
            else if (value instanceof Number item) {
                String text = item.toString().toLowerCase(Locale.ROOT);
                if (text.contains(".") || text.contains("e")) editor.putFloat(key, item.floatValue());
                else if (item.longValue() > Integer.MAX_VALUE || item.longValue() < Integer.MIN_VALUE) editor.putLong(key, item.longValue());
                else editor.putInt(key, item.intValue());
            }
        }
    }

    private static String normalizePreferenceKey(String key) {
        return key;
    }

    private static void collectCookies(MigrationArchiveV2 archive) {
        for (Config config : archive.configs) WebCookieRegistry.register(config.getUrl());
        for (String origin : WebCookieRegistry.get()) {
            String value = CookieManager.getInstance().getCookie(origin);
            if (value != null && !value.isEmpty()) archive.cookies.put(origin, value);
        }
        archive.cookieRegistryComplete = false;
    }

    private static void restoreCookies(Map<String, String> cookies, boolean replace) {
        CookieManager manager = CookieManager.getInstance();
        if (replace) manager.removeAllCookies(null);
        for (Map.Entry<String, String> entry : cookies.entrySet()) {
            String origin = WebCookieRegistry.origin(entry.getKey());
            if (origin.isEmpty()) continue;
            manager.setCookie(origin, entry.getValue());
            WebCookieRegistry.register(origin);
        }
        manager.flush();
    }

    public static void validate(MigrationArchiveV2 archive) {
        if (archive == null || archive.formatVersion != 2) throw new IllegalArgumentException("Unsupported migration archive");
        checkCount(archive.configs, "configs");
        checkCount(archive.sites, "sites");
        checkCount(archive.lives, "lives");
        checkCount(archive.favorites, "favorites");
        checkCount(archive.history, "history");
        checkCount(archive.tracks, "tracks");
        checkCount(archive.devices, "devices");
        if (archive.preferences.size() + archive.credentials.size() + archive.unknownPreferences.size() > MAX_ITEMS) throw new IllegalArgumentException("Too many preference entries");
        if (archive.cookies.size() > 1000) throw new IllegalArgumentException("Too many cookie domains");
    }

    private static void checkCount(List<?> list, String name) {
        if (list == null || list.size() > MAX_ITEMS) throw new IllegalArgumentException("Invalid " + name + " entries");
    }

    private static boolean isExcluded(String key) {
        String value = key.toLowerCase(Locale.ROOT);
        return value.equals("crash") || value.equals("watch_party_device_id") || value.contains("android_id") || value.contains("device_id") || value.contains("session_token") || value.contains("room_token") || value.contains("uri_permission") || value.contains("file_grant");
    }

    private static boolean isUnknownPluginKey(String key) {
        return key.startsWith("plugin_") || key.startsWith("spider_") || key.startsWith("ext_");
    }

    private static <T> T clone(T source, Class<T> type) {
        return com.fongmi.android.tv.App.gson().fromJson(com.fongmi.android.tv.App.gson().toJson(source), type);
    }
}
