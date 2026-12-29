package com.fongmi.android.tv.api.danmaku;

import com.fongmi.android.tv.bean.Danmaku;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.Map;

/**
 * Remembers, per show, the danmaku source the user picked in the manual search dialog, so the next
 * episode of the same show keeps loading that source.
 *
 * <p>This is the Android counterpart of the {@code uosc_danmaku} history record that carries
 * {@code api_server} / {@code source} so a later episode reuses the association ({@code from_history}).
 * Android has no media directory, so the key is the show title ({@code DanmakuApi.contextKey}).
 * The record lives in the same {@code danmaku-history.json} document as
 * {@link ResolverAffinityStore} under {@code _manual_source}, so it is saved with the history.
 *
 * <p>The record also carries the show's 集数修正 ({@link Record#episodeDelta}): a manual-search
 * long-press marks the picked entry as the reference for the current episode, and later episodes
 * of the same show are matched with that episode-number shift. Being part of the per-show record
 * keeps the correction scoped to that show.</p>
 *
 * <p>Pure {@code java} + Gson keeps it unit testable.
 */
public final class DanmakuManualSourceStore {

    /** {@code source} is the display label ("fallback:<node>"), {@code mode}/{@code server} its parse. */
    public static final String ROOT_KEY = "_manual_source";

    private DanmakuManualSourceStore() {
    }

    /** One remembered manual source. */
    public static final class Record {
        public final String source;
        public final String mode;
        public final String server;
        /**
         * The catalogue work (anime) the user actually picked. The same site carries several works
         * whose titles share a prefix ("斗破苍穹" / "斗破苍穹·止戈" / "斗破苍穹年番"), so remembering only
         * the site lets the episode matcher drift to another work. Empty for site/api/fallback picks.
         */
        public final String animeTitle;
        /** Upstream work id, so the exact work can be fetched without re-running the title search. */
        public final String animeId;
        public final long updatedAt;
        /**
         * 集数修正: the remembered danmaku work's episode number minus the video's own episode
         * number. A later episode N of the same show matches the work's episode {@code N + delta}.
         * 0 means no correction. Scoped to this show by the record key.
         */
        public final int episodeDelta;

        public Record(String source, String mode, String server, long updatedAt) {
            this(source, mode, server, "", "", updatedAt);
        }

        public Record(String source, String mode, String server, String animeTitle, long updatedAt) {
            this(source, mode, server, animeTitle, "", updatedAt);
        }

        public Record(String source, String mode, String server, String animeTitle, String animeId, long updatedAt) {
            this(source, mode, server, animeTitle, animeId, updatedAt, 0);
        }

        public Record(String source, String mode, String server, String animeTitle, String animeId,
                      long updatedAt, int episodeDelta) {
            this.source = source;
            this.mode = mode;
            this.server = server;
            this.animeTitle = animeTitle == null ? "" : animeTitle;
            this.animeId = animeId == null ? "" : animeId;
            this.updatedAt = updatedAt;
            this.episodeDelta = episodeDelta;
        }
    }

    public static Record get(JsonObject root, String context) {
        if (root == null || context == null || context.isEmpty()) return null;
        JsonObject byContext = object(root, ROOT_KEY, context);
        if (byContext == null) return null;
        String source = string(byContext, "source");
        if (source.isEmpty()) return null;
        return new Record(source, string(byContext, "mode"), string(byContext, "server"),
                string(byContext, "anime_title"), string(byContext, "anime_id"), longValue(byContext, "updated_at"),
                intValue(byContext, "episode_delta"));
    }

    public static boolean set(JsonObject root, String context, String source, String mode, String server) {
        return set(root, context, source, mode, server, "");
    }

    public static boolean set(JsonObject root, String context, String source, String mode, String server, String animeTitle) {
        return set(root, context, source, mode, server, animeTitle, "");
    }

    public static boolean set(JsonObject root, String context, String source, String mode, String server,
                              String animeTitle, String animeId) {
        return set(root, context, source, mode, server, animeTitle, animeId, 0);
    }

    /**
     * Same as above plus the show's 集数修正 (see {@link Record#episodeDelta}). Stored in the same
     * per-show record as the source/work, so one long-press remembers both and the correction can
     * never leak to another show.
     */
    public static boolean set(JsonObject root, String context, String source, String mode, String server,
                              String animeTitle, String animeId, int episodeDelta) {
        if (root == null || context == null || context.isEmpty() || source == null || source.isEmpty()) return false;
        JsonObject byContext = ensureRoot(root);
        JsonObject record = new JsonObject();
        record.addProperty("source", source);
        record.addProperty("mode", mode == null ? "" : mode);
        record.addProperty("server", server == null ? "" : server);
        record.addProperty("anime_title", animeTitle == null ? "" : animeTitle);
        record.addProperty("anime_id", animeId == null ? "" : animeId);
        record.addProperty("updated_at", System.currentTimeMillis() / 1000L);
        record.addProperty("episode_delta", episodeDelta);
        byContext.add(context, record);
        return true;
    }

    /**
     * True when a remembered record points at the same source the user just long-pressed.
     *
     * <p>A blank work title/id is treated as "unknown" and ignored, so switching from a
     * work-scoped pick to the same site still counts as the same source.</p>
     */
    public static boolean same(Record record, String source, String animeTitle, String animeId) {
        if (record == null || source == null || source.isEmpty()) return false;
        if (!source.equals(record.source)) return false;
        String title = animeTitle == null ? "" : animeTitle.trim();
        if (!title.isEmpty() && !record.animeTitle.isEmpty() && !title.equals(record.animeTitle)) return false;
        String id = animeId == null ? "" : animeId.trim();
        if (!id.isEmpty() && !record.animeId.isEmpty() && !id.equals(record.animeId)) return false;
        return true;
    }

    /**
     * True when the pressed pick is already this show's remembered reference, including the
     * 集数修正. A different episode correction counts as a new reference (the long-press updates it
     * instead of cancelling the show's default source), while a null delta means the episode number
     * could not be resolved and keeps the plain source toggle behaviour.
     */
    public static boolean sameReference(Record record, String source, String animeTitle, String animeId, Integer delta) {
        if (!same(record, source, animeTitle, animeId)) return false;
        return delta == null || record.episodeDelta == delta;
    }

    public static boolean clear(JsonObject root, String context) {
        if (root == null || context == null) return false;
        JsonElement element = root.get(ROOT_KEY);
        if (element == null || !element.isJsonObject()) return false;
        JsonObject byContext = element.getAsJsonObject();
        if (!byContext.has(context)) return false;
        byContext.remove(context);
        if (byContext.isEmpty()) root.remove(ROOT_KEY);
        return true;
    }

    /**
     * The catalogue entries that belong to one remembered source label.
     *
     * <p>The manual search lists catalogue entries per source ("bilibili" / "优酷" / "dandan" …),
     * and that per-site name is what gets remembered. Re-running the catalogue for a later episode
     * therefore has to keep only the same source; otherwise the episode matcher is free to pick
     * another one and the remembered choice looks like it was forgotten.</p>
     */
    public static java.util.List<Danmaku> bySource(java.util.List<Danmaku> entries, String source) {
        java.util.List<Danmaku> result = new ArrayList<>();
        if (entries == null || source == null || source.isEmpty()) return result;
        for (Danmaku entry : entries) {
            if (entry != null && source.equals(entry.getSource())) result.add(entry);
        }
        return result;
    }

    /**
     * The entries of one remembered catalogue work. Keeps the next episode on the exact anime the
     * user picked when the site returns several works that share the title prefix.
     */
    public static java.util.List<Danmaku> byAnimeTitle(java.util.List<Danmaku> entries, String animeTitle) {
        java.util.List<Danmaku> result = new ArrayList<>();
        if (entries == null || animeTitle == null || animeTitle.isEmpty()) return result;
        for (Danmaku entry : entries) {
            if (entry != null && animeTitle.equals(entry.getAnimeTitle())) result.add(entry);
        }
        return result;
    }

    /** Drops preferences that point at community nodes the user has since removed. */
    public static int prune(JsonObject root, java.util.List<String> apiServers, java.util.List<String> fallbackServers) {
        if (root == null) return 0;
        JsonElement element = root.get(ROOT_KEY);
        if (element == null || !element.isJsonObject()) return 0;
        JsonObject byContext = element.getAsJsonObject();
        int removed = 0;
        for (Map.Entry<String, JsonElement> entry : new ArrayList<>(byContext.entrySet())) {
            if (!entry.getValue().isJsonObject()) continue;
            JsonObject record = entry.getValue().getAsJsonObject();
            String mode = string(record, "mode");
            String server = string(record, "server");
            boolean api = ResolverAffinityStore.MODE_API.equals(mode);
            boolean fallback = ResolverAffinityStore.MODE_FALLBACK.equals(mode);
            if (!api && !fallback) continue;
            if (DanmakuServerPolicy.isConfigured(server, api ? apiServers : fallbackServers)) continue;
            byContext.remove(entry.getKey());
            removed++;
        }
        if (byContext.isEmpty()) root.remove(ROOT_KEY);
        return removed;
    }

    private static JsonObject ensureRoot(JsonObject root) {
        JsonElement element = root.get(ROOT_KEY);
        if (element != null && element.isJsonObject()) return element.getAsJsonObject();
        JsonObject created = new JsonObject();
        root.add(ROOT_KEY, created);
        return created;
    }

    private static JsonObject object(JsonObject parent, String key, String child) {
        if (parent == null) return null;
        JsonElement element = parent.get(key);
        if (element == null || !element.isJsonObject()) return null;
        JsonElement nested = element.getAsJsonObject().get(child);
        return nested != null && nested.isJsonObject() ? nested.getAsJsonObject() : null;
    }

    private static String string(JsonObject object, String key) {
        if (object == null || !object.has(key) || object.get(key).isJsonNull()) return "";
        try {
            return object.get(key).getAsString().trim();
        } catch (Exception e) {
            return "";
        }
    }

    private static long longValue(JsonObject object, String key) {
        if (object == null || !object.has(key) || object.get(key).isJsonNull()) return 0L;
        try {
            return object.get(key).getAsLong();
        } catch (Exception e) {
            return 0L;
        }
    }

    private static int intValue(JsonObject object, String key) {
        if (object == null || !object.has(key) || object.get(key).isJsonNull()) return 0;
        try {
            return object.get(key).getAsInt();
        } catch (Exception e) {
            return 0;
        }
    }
}
