package com.fongmi.android.tv.node;

import com.github.catvod.net.OkHttp;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

import okhttp3.Request;
import okhttp3.Response;

/**
 * Manual updater for local Node projects.
 *
 * <p>It resolves a GitHub repository (see {@link #parseRepo(String)}), asks the
 * GitHub API for the latest commit, downloads the matching source archive from
 * codeload and merges it over the project directory while keeping the files that
 * must survive an update (user config, dependency manifests, {@code node_modules}
 * and runtime/log state). When the project ships the bundled
 * {@code danmu_api_release_downloader.cjs}, the auto-update hook is re-injected
 * into {@code danmu_api/server.js} so the project keeps its self-update ability.</p>
 *
 * <p>All network and filesystem work must run off the main thread. The pure
 * helpers are package-private so they can be unit tested on the JVM.</p>
 */
public final class LocalNodeUpdater {
    public static final long MAX_ARCHIVE_BYTES = 128L * 1024 * 1024;
    private static final long API_TIMEOUT_MILLIS = 30000L;
    private static final long DOWNLOAD_TIMEOUT_MILLIS = 120000L;
    private static final String STATE_FILE_NAME = ".picktv_update_state.json";
    private static final String DANMU_STATE_FILE_NAME = ".danmu_api_release_state.json";
    private static final String USER_AGENT = "PickTV-LocalNodeUpdater/1.0";
    private static final String DEFAULT_BRANCH = "main";
    private static final String AUTO_UPDATE_MARKER = "function startAutoUpdater()";
    private static final String AUTO_UPDATE_CALL_ANCHOR = "setTimeout(() => initBangumiData('node', true).catch(console.error), 1000);";
    private static final String AUTO_UPDATE_FN_ANCHOR = "async function initializeFavoriteScheduler(mainPort) {";

    private LocalNodeUpdater() {
    }

    /** A resolved GitHub repository. */
    public static final class Repo {
        public final String owner;
        public final String name;

        Repo(String owner, String name) {
            this.owner = owner;
            this.name = name;
        }

        public String slug() { return owner + "/" + name; }

        public String webUrl() { return "https://github.com/" + slug(); }
    }

    /** Result of a lightweight "is there a newer commit?" probe. */
    public static final class Check {
        public enum Status { UP_TO_DATE, AVAILABLE, UNKNOWN }

        public final Status status;
        public final String commit;
        public final String message;
        public final String date;

        Check(Status status, String commit, String message, String date) {
            this.status = status;
            this.commit = commit == null ? "" : commit;
            this.message = message == null ? "" : message;
            this.date = date == null ? "" : date;
        }

        public boolean isUpToDate() { return status == Status.UP_TO_DATE; }
        public boolean isAvailable() { return status == Status.AVAILABLE; }
        public boolean isUnknown() { return status == Status.UNKNOWN; }
        public String shortCommit() { return LocalNodeUpdater.shortCommit(commit); }
    }

    /** Result of an applied update. */
    public static final class Result {
        public final boolean updated;
        public final int files;
        public final String commit;

        Result(boolean updated, int files, String commit) {
            this.updated = updated;
            this.files = files;
            this.commit = commit == null ? "" : commit;
        }

        public String shortCommit() { return LocalNodeUpdater.shortCommit(commit); }
    }

    private static final class Latest {
        String sha = "";
        String message = "";
        String date = "";
    }

    private static final class UpdateState {
        String repo = "";
        String commit = "";
        String archiveSha256 = "";
        long checkedAt;
        long updatedAt;
    }

    /** Probes GitHub for the latest commit without downloading the archive. */
    public static Check check(LocalNodeProject project) throws Exception {
        Repo repo = requireRepo(project);
        Latest latest = null;
        try {
            latest = fetchLatest(repo);
        } catch (Exception ignored) {
        }
        UpdateState state = readState(LocalNodeProjectStore.get().projectDir(project));
        if (latest == null) return new Check(Check.Status.UNKNOWN, state.commit, "", "");
        if (latest.sha.equals(state.commit) && LocalNodeProjectStore.get().hasEntry(project)) {
            return new Check(Check.Status.UP_TO_DATE, latest.sha, latest.message, latest.date);
        }
        return new Check(Check.Status.AVAILABLE, latest.sha, latest.message, latest.date);
    }

    /** Downloads and merges the latest source archive over the project directory. */
    public static Result update(LocalNodeProject project) throws Exception {
        Repo repo = requireRepo(project);
        LocalNodeProjectStore store = LocalNodeProjectStore.get();
        File dir = store.projectDir(project);
        dir.mkdirs();
        UpdateState state = readState(dir);

        Latest latest = null;
        try {
            latest = fetchLatest(repo);
        } catch (Exception ignored) {
        }

        String url = latest != null ? archiveUrl(repo, latest.sha) : branchArchiveUrl(repo, DEFAULT_BRANCH);
        byte[] archive = download(url, MAX_ARCHIVE_BYTES);
        String archiveHash = sha256Hex(archive);
        String commit = latest != null ? latest.sha : state.commit;

        boolean sameCommit = latest != null && !state.commit.isEmpty() && latest.sha.equals(state.commit) && store.hasEntry(project);
        boolean sameArchive = latest == null && !state.archiveSha256.isEmpty() && state.archiveSha256.equals(archiveHash);
        if (sameCommit || sameArchive) {
            saveState(dir, repo, commit, archiveHash, false);
            return new Result(false, 0, commit);
        }

        File staging = new File(store.getRoot(), "update-" + project.getId());
        File archiveFile = new File(store.getRoot(), "update-" + project.getId() + ".zip");
        try {
            LocalNodeProjectStore.deleteRecursively(staging);
            LocalNodeProjectStore.writeAtomic(archiveFile, archive);
            LocalNodeProjectStore.unzip(archiveFile, staging);
            int files = mergeTree(staging, dir);
            patchAutoUpdateHook(dir);
            if (!commit.isEmpty()) writeDanmuState(dir, commit);
            saveState(dir, repo, commit, archiveHash, true);
            return new Result(true, files, commit);
        } finally {
            LocalNodeProjectStore.deleteRecursively(staging);
            archiveFile.delete();
        }
    }

    private static Repo requireRepo(LocalNodeProject project) throws NodeSourceException {
        Repo repo = parseRepo(project == null ? "" : project.getUpdateUrl());
        if (repo == null) throw new NodeSourceException("更新", "该项目没有配置 GitHub 更新地址");
        return repo;
    }

    private static Latest fetchLatest(Repo repo) throws Exception {
        String api = "https://api.github.com/repos/" + repo.slug() + "/commits?per_page=1";
        Request request = new Request.Builder()
                .url(api)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .build();
        try (Response response = OkHttp.client(API_TIMEOUT_MILLIS).newCall(request).execute()) {
            if (!response.isSuccessful() || response.body() == null) {
                throw new NodeSourceException("更新", "GitHub API 返回 HTTP " + response.code());
            }
            JsonElement parsed = JsonParser.parseString(response.body().string());
            if (!parsed.isJsonArray()) throw new NodeSourceException("更新", "GitHub API 响应格式无效");
            JsonArray array = parsed.getAsJsonArray();
            if (array.isEmpty()) throw new NodeSourceException("更新", "仓库没有提交记录");
            JsonObject first = array.get(0).getAsJsonObject();
            Latest latest = new Latest();
            latest.sha = optString(first, "sha");
            JsonObject commit = first.has("commit") && first.get("commit").isJsonObject() ? first.getAsJsonObject("commit") : null;
            if (commit != null) {
                latest.message = firstLine(optString(commit, "message"));
                JsonObject committer = commit.has("committer") && commit.get("committer").isJsonObject() ? commit.getAsJsonObject("committer") : null;
                if (committer != null) latest.date = optString(committer, "date");
            }
            if (latest.sha.isEmpty()) throw new NodeSourceException("更新", "GitHub API 未返回提交号");
            return latest;
        }
    }

    private static byte[] download(String url, long limit) throws Exception {
        Request request = new Request.Builder().url(url).header("User-Agent", USER_AGENT).build();
        try (Response response = OkHttp.client(DOWNLOAD_TIMEOUT_MILLIS).newCall(request).execute()) {
            if (!response.isSuccessful() || response.body() == null) {
                throw new NodeSourceException("更新", "下载失败：HTTP " + response.code());
            }
            return LocalNodeProjectStore.readLimited(response.body().byteStream(), limit);
        }
    }

    static String archiveUrl(Repo repo, String sha) {
        return "https://codeload.github.com/" + repo.slug() + "/zip/" + sha;
    }

    static String branchArchiveUrl(Repo repo, String branch) {
        return "https://codeload.github.com/" + repo.slug() + "/zip/refs/heads/" + branch;
    }

    /**
     * Parses GitHub repository references: full repository URLs, archive URLs,
     * codeload URLs and the short {@code owner/repo} form.
     */
    public static Repo parseRepo(String raw) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) return null;
        value = value.replace('\\', '/');
        try {
            java.net.URI uri = new java.net.URI(value);
            String host = uri.getHost();
            if (host != null && !host.isEmpty()) {
                String lowerHost = host.toLowerCase(Locale.ROOT);
                if (!lowerHost.equals("github.com") && !lowerHost.equals("www.github.com")
                        && !lowerHost.equals("codeload.github.com") && !lowerHost.equals("api.github.com")) return null;
                return parseRepoPath(uri.getPath());
            }
        } catch (Exception ignored) {
        }
        String lowered = value.toLowerCase(Locale.ROOT);
        if (lowered.startsWith("github.com/")) value = value.substring("github.com/".length());
        else if (lowered.startsWith("codeload.github.com/")) value = value.substring("codeload.github.com/".length());
        else if (lowered.startsWith("www.github.com/")) value = value.substring("www.github.com/".length());
        return parseRepoPath(value);
    }

    private static Repo parseRepoPath(String path) {
        String cleaned = path == null ? "" : path.trim();
        while (cleaned.startsWith("/")) cleaned = cleaned.substring(1);
        if (cleaned.endsWith(".git")) cleaned = cleaned.substring(0, cleaned.length() - 4);
        String[] parts = cleaned.split("/");
        // GitHub REST paths look like repos/<owner>/<repo>/...; drop the prefix.
        if (parts.length >= 3 && "repos".equals(parts[0])) {
            parts = new String[]{parts[1], parts[2]};
        }
        if (parts.length < 2) return null;
        String owner = parts[0];
        String name = parts[1];
        if (!isValidSegment(owner) || !isValidSegment(name)) return null;
        return new Repo(owner, name);
    }

    /** Returns the canonical GitHub web URL when the value points at GitHub, else "". */
    public static String repoFromUrl(String url) {
        String value = url == null ? "" : url.trim();
        if (value.isEmpty()) return "";
        String lowered = value.toLowerCase(Locale.ROOT);
        if (!lowered.contains("github.com")) return "";
        Repo repo = parseRepo(value);
        return repo == null ? "" : repo.webUrl();
    }

    private static boolean isValidSegment(String value) {
        if (value == null || value.isEmpty() || ".".equals(value) || "..".equals(value)) return false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '-' || c == '_' || c == '.';
            if (!ok) return false;
        }
        return true;
    }

    /** Merges {@code source} into {@code target}, skipping preserved paths, returning the file count. */
    static int mergeTree(File source, File target) throws IOException {
        int[] count = new int[]{0};
        mergeInto(source, source, target, count);
        return count[0];
    }

    private static void mergeInto(File root, File current, File target, int[] count) throws IOException {
        File[] children = current.listFiles();
        if (children == null) return;
        for (File child : children) {
            String relative = relativePath(root, child);
            if (shouldPreserve(relative)) continue;
            File destination = new File(target, relative);
            if (child.isDirectory()) {
                destination.mkdirs();
                mergeInto(root, child, target, count);
            } else {
                destination.getParentFile().mkdirs();
                Files.copy(child.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING);
                count[0]++;
            }
        }
    }

    static String relativePath(File root, File file) {
        return root.toPath().relativize(file.toPath()).toString().replace('\\', '/');
    }

    /** Paths that must never be overwritten by an upstream source archive. */
    static boolean shouldPreserve(String relative) {
        if (relative == null || relative.isEmpty()) return false;
        if (relative.equals("package.json") || relative.equals("package-lock.json")) return true;
        if (relative.equals("config/.env")) return true;
        if (relative.equals(STATE_FILE_NAME) || relative.equals(DANMU_STATE_FILE_NAME)) return true;
        if (relative.equals(".peekpro_node_install.json")) return true;
        if (relative.equals("server_port.txt") || relative.equals("server_ports.json")) return true;
        if (relative.equals("service_manager_port.txt")) return true;
        if (relative.equals("node_modules") || relative.startsWith("node_modules/")) return true;
        if (relative.equals(".git") || relative.startsWith(".git/")) return true;
        if (relative.equals("danmu_api.log") || relative.equals("danmu_api_release_downloader.log")
                || relative.equals("peekpro_node_project.log")) return true;
        if (relative.equals("service.log") || relative.equals("startup_error.log")
                || relative.equals("message_queue.jsonl")) return true;
        return false;
    }

    /**
     * Re-injects the auto-update hook into {@code danmu_api/server.js} when the
     * bundled downloader is present. Mirrors {@code patchServerJs()} from
     * {@code danmu_api_release_downloader.cjs}. Returns the source unchanged when
     * the hook already exists or the upstream anchors are missing.
     */
    static String injectAutoUpdateHook(String source) {
        if (source == null || source.isEmpty() || source.contains(AUTO_UPDATE_MARKER)) return source;
        if (countOccurrences(source, AUTO_UPDATE_CALL_ANCHOR) != 1) return source;
        if (countOccurrences(source, AUTO_UPDATE_FN_ANCHOR) != 1) return source;
        String patched = source.replace(AUTO_UPDATE_CALL_ANCHOR,
                AUTO_UPDATE_CALL_ANCHOR + "\n\n  // 挂载自动更新下载器：本地 Node 服务只能启动本入口，更新器随服务一起后台运行\n  startAutoUpdater();");
        return patched.replace(AUTO_UPDATE_FN_ANCHOR, AUTO_UPDATE_HOOK + "\n\n" + AUTO_UPDATE_FN_ANCHOR);
    }

    private static void patchAutoUpdateHook(File projectDir) {
        File server = new File(projectDir, "danmu_api/server.js");
        File downloader = new File(projectDir, "danmu_api_release_downloader.cjs");
        if (!server.isFile() || !downloader.isFile()) return;
        try {
            String source = new String(Files.readAllBytes(server.toPath()), StandardCharsets.UTF_8);
            String patched = injectAutoUpdateHook(source);
            if (!patched.equals(source)) {
                LocalNodeProjectStore.writeAtomic(server, patched.getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {
        }
    }

    private static int countOccurrences(String source, String needle) {
        if (source == null || needle == null || needle.isEmpty()) return 0;
        int count = 0;
        int index = source.indexOf(needle);
        while (index >= 0) {
            count++;
            index = source.indexOf(needle, index + needle.length());
        }
        return count;
    }

    private static UpdateState readState(File dir) {
        UpdateState state = new UpdateState();
        File file = new File(dir, STATE_FILE_NAME);
        if (file.isFile()) {
            try {
                JsonElement parsed = JsonParser.parseString(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
                if (parsed.isJsonObject()) {
                    JsonObject object = parsed.getAsJsonObject();
                    state.repo = optString(object, "repo");
                    state.commit = optString(object, "commit");
                    state.archiveSha256 = optString(object, "archiveSha256");
                    state.checkedAt = optLong(object, "checkedAt");
                    state.updatedAt = optLong(object, "updatedAt");
                }
            } catch (Exception ignored) {
            }
        }
        if (state.commit.isEmpty()) state.commit = readDanmuCommit(dir);
        return state;
    }

    private static String readDanmuCommit(File dir) {
        File file = new File(dir, DANMU_STATE_FILE_NAME);
        if (!file.isFile()) return "";
        try {
            JsonElement parsed = JsonParser.parseString(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
            if (!parsed.isJsonObject()) return "";
            return optString(parsed.getAsJsonObject(), "last_commit");
        } catch (Exception ignored) {
            return "";
        }
    }

    private static void saveState(File dir, Repo repo, String commit, String archiveHash, boolean updated) {
        try {
            JsonObject object = new JsonObject();
            object.addProperty("repo", repo == null ? "" : repo.webUrl());
            object.addProperty("commit", commit == null ? "" : commit);
            object.addProperty("archiveSha256", archiveHash == null ? "" : archiveHash);
            object.addProperty("checkedAt", System.currentTimeMillis());
            object.addProperty("updatedAt", updated ? System.currentTimeMillis() : readState(dir).updatedAt);
            LocalNodeProjectStore.writeAtomic(new File(dir, STATE_FILE_NAME),
                    object.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {
        }
    }

    private static void writeDanmuState(File dir, String commit) {
        File file = new File(dir, DANMU_STATE_FILE_NAME);
        if (!file.isFile()) return;
        try {
            JsonElement parsed = JsonParser.parseString(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
            if (!parsed.isJsonObject()) return;
            JsonObject object = parsed.getAsJsonObject();
            object.addProperty("last_commit", commit);
            object.addProperty("last_check", localTimestamp());
            object.addProperty("last_zip_update", localTimestamp());
            LocalNodeProjectStore.writeAtomic(file, object.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {
        }
    }

    private static String localTimestamp() {
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT);
        format.setTimeZone(TimeZone.getTimeZone("GMT+8"));
        return format.format(new Date());
    }

    private static String optString(JsonObject object, String key) {
        if (object == null || !object.has(key) || object.get(key).isJsonNull()) return "";
        try {
            return object.get(key).getAsString();
        } catch (Exception ignored) {
            return "";
        }
    }

    private static long optLong(JsonObject object, String key) {
        if (object == null || !object.has(key) || object.get(key).isJsonNull()) return 0L;
        try {
            return object.get(key).getAsLong();
        } catch (Exception ignored) {
            return 0L;
        }
    }

    private static String firstLine(String value) {
        if (value == null) return "";
        int newline = value.indexOf('\n');
        String line = newline >= 0 ? value.substring(0, newline) : value;
        return line.trim();
    }

    static String shortCommit(String commit) {
        if (commit == null || commit.isEmpty()) return "";
        return commit.length() > 7 ? commit.substring(0, 7) : commit;
    }

    static String sha256Hex(byte[] bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(bytes);
            StringBuilder builder = new StringBuilder(hash.length * 2);
            for (byte value : hash) builder.append(String.format(Locale.ROOT, "%02x", value & 0xff));
            return builder.toString();
        } catch (Exception error) {
            return Integer.toHexString(bytes == null ? 0 : bytes.length);
        }
    }

    private static final String AUTO_UPDATE_HOOK =
            "/**\n" +
            " * 启动自动更新下载器（后台检测 GitHub 源码更新并下载）\n" +
            " * 说明：本地 Node 服务只能启动 server.js 入口，更新器随服务一起后台运行；\n" +
            " * 任何异常都不影响主服务。可通过 AUTO_UPDATE_ENABLED=false 关闭。\n" +
            " */\n" +
            "function startAutoUpdater() {\n" +
            "  if (String(process.env.AUTO_UPDATE_ENABLED || 'true').trim().toLowerCase() === 'false') {\n" +
            "    console.log('[server] Auto updater disabled (AUTO_UPDATE_ENABLED=false)');\n" +
            "    return;\n" +
            "  }\n" +
            "  setTimeout(() => {\n" +
            "    try {\n" +
            "      const downloader = require('../danmu_api_release_downloader.cjs');\n" +
            "      downloader.startAutoUpdate({ delaySec: 0 });\n" +
            "    } catch (e) {\n" +
            "      console.log('[server] Auto updater start failed:', e.message);\n" +
            "    }\n" +
            "  }, 3000);\n" +
            "}";
}
