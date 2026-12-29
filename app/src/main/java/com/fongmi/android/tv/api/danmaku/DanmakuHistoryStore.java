package com.fongmi.android.tv.api.danmaku;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.annotations.SerializedName;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Android counterpart of the {@code uosc_danmaku} {@code danmaku-history.json} document.
 *
 * <p>The script remembers, per media directory, which anime and episode a show resolved to so the
 * next episode keeps the same association without a fresh search, and it stores the node that
 * actually answered under {@code _resolver_affinity}. Android has no media directory property, so
 * the caller passes whatever stable key it has (the watched site id or the play key).
 *
 * <p>Owns the JSON document and its file IO; {@link ResolverAffinityStore} operates on the same
 * root object. Pure {@code java.io} + Gson keeps it unit testable.
 */
public final class DanmakuHistoryStore {

    /** Association record, key names kept compatible with the script. */
    public static final class Record {
        @SerializedName("animeTitle")
        public String animeTitle;
        @SerializedName("episodeTitle")
        public String episodeTitle;
        @SerializedName("episodeNumber")
        public Integer episodeNumber;
        @SerializedName("episodeId")
        public String episodeId;
        @SerializedName("fname")
        public String fileName;
        @SerializedName("api_server")
        public String apiServer;
        @SerializedName("source")
        public String source;
        @SerializedName("extra")
        public Extra extra;
    }

    /** 360kan association payload, mirroring the script's {@code DANMAKU.extra}. */
    public static final class Extra {
        @SerializedName("class")
        public String classType;
        @SerializedName("id")
        public String id;
        @SerializedName("site")
        public String site;
        @SerializedName("title")
        public String title;
        @SerializedName("year")
        public String year;
        @SerializedName("number")
        public String number;
        @SerializedName("episodenum")
        public Integer episodeNumber;
        /** Resolved page of the selected episode, needed to rebuild it without re-searching. */
        @SerializedName("playlink")
        public String playlink;
        @SerializedName("siteName")
        public String siteName;
    }

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    private final File file;
    private JsonObject root;

    public DanmakuHistoryStore(File file) {
        this.file = file;
    }

    public File getFile() {
        return file;
    }

    /** Loads (or reloads) the document, tolerating a missing or corrupt file. */
    public JsonObject root() {
        if (root != null) return root;
        root = new JsonObject();
        if (file == null || !file.isFile()) return root;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            StringBuilder builder = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) builder.append(line);
            JsonElement parsed = JsonParser.parseString(builder.toString());
            if (parsed != null && parsed.isJsonObject()) root = parsed.getAsJsonObject();
        } catch (Exception ignored) {
            // 历史损坏时按「无记录」继续，下一次 save 会重建文件。
            root = new JsonObject();
        }
        return root;
    }

    public Record get(String directory) {
        if (directory == null) return null;
        JsonElement element = root().get(directory);
        if (element == null || !element.isJsonObject()) return null;
        try {
            Record record = GSON.fromJson(element, Record.class);
            return record == null ? null : record;
        } catch (Exception e) {
            return null;
        }
    }

    public void put(String directory, Record record) {
        if (directory == null || record == null) return;
        root().add(directory, GSON.toJsonTree(record));
    }

    public void remove(String directory) {
        if (directory == null) return;
        root().remove(directory);
    }

    /** Directory keys that currently hold an association (used by the history UI). */
    public List<String> directories() {
        List<String> keys = new ArrayList<>();
        for (java.util.Map.Entry<String, JsonElement> entry : root().entrySet()) {
            if (ResolverAffinityStore.ROOT_KEY.equals(entry.getKey())) continue;
            keys.add(entry.getKey());
        }
        return keys;
    }

    public DanmakuHistoryStore save() throws IOException {
        if (file == null) return this;
        File parent = file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.isDirectory()) {
            throw new IOException("无法创建弹幕历史目录: " + parent);
        }
        try (Writer writer = new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8)) {
            writer.write(GSON.toJson(root()));
        }
        return this;
    }

    /** Drops affinity entries pointing at nodes the caller no longer configures. */
    public int pruneResolverAffinity(List<String> configuredServers) {
        return ResolverAffinityStore.prune(root(), configuredServers);
    }

    /** Removes history records whose media directory no longer exists (script behaviour on delete). */
    public int removeMissingDirectories(List<String> existing) {
        int removed = 0;
        for (String directory : directories()) {
            if (existing != null && existing.contains(directory)) continue;
            root().remove(directory);
            removed++;
        }
        return removed;
    }

    /** Human readable label for a record, matching the script's {@code animeTitle · episodeTitle}. */
    public static String label(Record record) {
        if (record == null) return "";
        String anime = record.animeTitle == null ? "" : record.animeTitle.trim();
        String episode = record.episodeTitle == null ? "" : record.episodeTitle.trim();
        if (anime.isEmpty()) return episode;
        if (episode.isEmpty()) return anime;
        return String.format(Locale.ROOT, "%s · %s", anime, episode);
    }
}
