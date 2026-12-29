package com.fongmi.android.tv.node;

import android.content.ContentResolver;
import android.content.res.AssetManager;
import android.net.Uri;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.utils.FileUtil;
import com.github.catvod.net.OkHttp;

import com.google.gson.Gson;
import com.google.gson.JsonSyntaxException;
import com.google.gson.reflect.TypeToken;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import okhttp3.Request;
import okhttp3.Response;

/**
 * Persistent storage for local Node projects and their runtime assets.
 *
 * <p>The layout under {@code filesDir/local-node} is:</p>
 * <pre>
 *   projects.json        project configuration list
 *   runtime/             service_manager.cjs, worker_entry.cjs, run-bundle.cjs
 *   projects/&lt;id&gt;/      project files, service.log, server_port.txt, ...
 * </pre>
 */
public final class LocalNodeProjectStore {
    private static final long MAX_DOWNLOAD_BYTES = 128L * 1024 * 1024;
    private static final long DOWNLOAD_TIMEOUT_SECONDS = 120;
    private static final String DEFAULT_ENTRY = "index.js";

    private final Gson gson = App.gson();
    private final Object lock = new Object();
    private final File root;
    private final File runtimeDir;
    private final File projectsDir;
    private final File indexFile;
    private List<LocalNodeProject> projects;

    private LocalNodeProjectStore() {
        root = new File(App.get().getFilesDir(), "local-node");
        runtimeDir = new File(root, "runtime");
        projectsDir = new File(root, "projects");
        indexFile = new File(root, "projects.json");
        root.mkdirs();
    }

    private static final class Holder {
        private static final LocalNodeProjectStore INSTANCE = new LocalNodeProjectStore();
    }

    public static LocalNodeProjectStore get() { return Holder.INSTANCE; }

    public File getRoot() { return root; }
    public File getRuntimeDir() { return runtimeDir; }

    public File projectDir(LocalNodeProject project) { return new File(projectsDir, project.getId()); }

    public List<LocalNodeProject> list() {
        synchronized (lock) {
            loadLocked();
            return Collections.unmodifiableList(new ArrayList<>(projects));
        }
    }

    public LocalNodeProject get(String id) {
        if (id == null) return null;
        synchronized (lock) {
            loadLocked();
            for (LocalNodeProject project : projects) if (project.sameId(id)) return project;
            return null;
        }
    }

    public LocalNodeProject require(String id) throws NodeSourceException {
        LocalNodeProject project = get(id);
        if (project == null) throw new NodeSourceException("本地 Node", "项目不存在：" + id);
        return project;
    }

    public void persist() {
        synchronized (lock) { saveLocked(); }
    }

    public void put(LocalNodeProject project) {
        synchronized (lock) {
            loadLocked();
            boolean replaced = false;
            for (int i = 0; i < projects.size(); i++) {
                if (projects.get(i).sameId(project.getId())) { projects.set(i, project); replaced = true; break; }
            }
            if (!replaced) projects.add(project);
            saveLocked();
        }
    }

    public void remove(LocalNodeProject project) throws NodeSourceException {
        synchronized (lock) {
            loadLocked();
            projects.removeIf(item -> item.sameId(project.getId()));
            saveLocked();
            deleteRecursively(projectDir(project));
        }
    }

    /** Copies the bundled service manager scripts into the runtime directory. */
    public void installRuntimeAssets() throws Exception {
        File target = runtimeDir;
        target.mkdirs();
        copyAssetFile("node/local/service_manager.cjs", new File(target, "service_manager.cjs"));
        copyAssetFile("node/local/worker_entry.cjs", new File(target, "worker_entry.cjs"));
        copyAssetFile("node/local/run-bundle.cjs", new File(target, "run-bundle.cjs"));
    }

    public File runtimeScript(String name) { return new File(runtimeDir, name); }

    /** Creates a ready-to-run project from the bundled sample service. */
    public LocalNodeProject createSample() throws Exception {
        LocalNodeProject project = newProject("示例服务", "node/local/sample");
        project.setEntry(DEFAULT_ENTRY);
        project.setSourceUrl("");
        copyAssetTree("node/local/sample", projectDir(project));
        put(project);
        return project;
    }

    /**
     * Imports a project from an HTTP(S) URL. A {@code .zip} archive is unpacked;
     * any other payload is stored as the project entry file.
     */
    public LocalNodeProject importUrl(String url, String name) throws Exception {
        String trimmed = url == null ? "" : url.trim();
        if (!trimmed.toLowerCase(Locale.ROOT).startsWith("http://") && !trimmed.toLowerCase(Locale.ROOT).startsWith("https://")) {
            throw new NodeSourceException("导入", "项目地址必须是 http(s) 直链");
        }
        String clean = trimmed.split("#", 2)[0];
        String label = name == null || name.trim().isEmpty() ? nameFromUrl(clean) : name.trim();
        LocalNodeProject project = newProject(label, null);
        File dir = projectDir(project);
        dir.mkdirs();
        try {
            Request request = new Request.Builder().url(clean).build();
            // OkHttp.client() takes milliseconds; the constant above is in seconds.
            try (Response response = OkHttp.client(DOWNLOAD_TIMEOUT_SECONDS * 1000L).newCall(request).execute()) {
                if (!response.isSuccessful() || response.body() == null) {
                    throw new NodeSourceException("导入", "下载失败：HTTP " + response.code());
                }
                byte[] bytes = readLimited(response.body().byteStream(), MAX_DOWNLOAD_BYTES);
                applyPayload(project, clean, bytes);
            }
        } catch (Exception error) {
            deleteRecursively(dir);
            throw error;
        }
        project.setSourceUrl(clean);
        project.setUpdateUrl(LocalNodeUpdater.repoFromUrl(clean));
        put(project);
        return project;
    }

    /**
     * Imports a project from a local file selected with the system or in-app
     * file picker. A {@code .zip} archive is unpacked; a script file becomes the
     * project entry.
     */
    public LocalNodeProject importUri(Uri uri, String name) throws Exception {
        if (uri == null) throw new NodeSourceException("导入", "未选择文件");
        String displayName = FileUtil.getDisplayName(uri, "project");
        String label = name == null || name.trim().isEmpty() ? nameFromFileName(displayName) : name.trim();
        LocalNodeProject project = newProject(label, null);
        File dir = projectDir(project);
        dir.mkdirs();
        try {
            byte[] bytes;
            try (InputStream input = openUri(uri)) {
                bytes = readLimited(input, MAX_DOWNLOAD_BYTES);
            }
            applyPayload(project, displayName, bytes);
        } catch (Exception error) {
            deleteRecursively(dir);
            throw error;
        }
        project.setSourceUrl("");
        put(project);
        return project;
    }

    /**
     * Imports a project from a bundled asset archive (used by the built-in
     * default configuration / “懒人版” build). A {@code .zip} is unpacked;
     * missing assets surface as a normal exception for the caller to ignore.
     */
    public LocalNodeProject importAssetZip(String assetPath, String name) throws Exception {
        String label = name == null || name.trim().isEmpty() ? "本地 Node 项目" : name.trim();
        LocalNodeProject project = newProject(label, null);
        File dir = projectDir(project);
        dir.mkdirs();
        try {
            byte[] bytes;
            try (InputStream input = App.get().getAssets().open(assetPath)) {
                bytes = readLimited(input, MAX_DOWNLOAD_BYTES);
            }
            applyPayload(project, assetPath, bytes);
        } catch (Exception error) {
            deleteRecursively(dir);
            throw error;
        }
        project.setSourceUrl("");
        put(project);
        return project;
    }

    /** Writes a downloaded or locally picked payload into the project directory. */
    private void applyPayload(LocalNodeProject project, String fileName, byte[] bytes) throws Exception {
        File dir = projectDir(project);
        dir.mkdirs();
        if (looksLikeZip(fileName, bytes)) {
            File archive = new File(root, "import-" + project.getId() + ".zip");
            try {
                writeAtomic(archive, bytes);
                unzip(archive, dir);
            } finally {
                archive.delete();
            }
        } else {
            String entry = scriptName(fileName);
            if (entry.isEmpty()) throw new NodeSourceException("导入", "仅支持 .zip 或 .js/.cjs/.mjs 项目文件");
            writeAtomic(new File(dir, entry), bytes);
            project.setEntry(entry);
        }
        if (project.getEntry().isEmpty()) project.setEntry(DEFAULT_ENTRY);
    }

    private static InputStream openUri(Uri uri) throws IOException {
        if (ContentResolver.SCHEME_FILE.equalsIgnoreCase(uri.getScheme())) {
            String path = uri.getPath();
            if (path == null) throw new IOException("无法读取所选文件");
            return new FileInputStream(new File(path));
        }
        InputStream input = App.get().getContentResolver().openInputStream(uri);
        if (input == null) throw new IOException("无法读取所选文件");
        return input;
    }

    public boolean hasEntry(LocalNodeProject project) {
        File dir = projectDir(project);
        if (new File(dir, project.getEntry()).isFile()) return true;
        for (String candidate : new String[]{"index.js", "index.cjs", "index.mjs", "main.js", "server.js", "package.json"}) {
            if (new File(dir, candidate).isFile()) return true;
        }
        return false;
    }

    private LocalNodeProject newProject(String name, String assetSource) {
        String id = UUID.randomUUID().toString().replace("-", "");
        LocalNodeProject project = new LocalNodeProject(id, name, "", "");
        project.setCreatedAt(System.currentTimeMillis());
        return project;
    }

    private void loadLocked() {
        if (projects != null) return;
        projects = new ArrayList<>();
        if (!indexFile.isFile()) return;
        try (InputStream input = new FileInputStream(indexFile)) {
            Type type = new TypeToken<List<LocalNodeProject>>() { }.getType();
            List<LocalNodeProject> loaded = gson.fromJson(new String(readAll(input), StandardCharsets.UTF_8), type);
            if (loaded != null) projects = new ArrayList<>(loaded);
        } catch (JsonSyntaxException | IOException ignored) {
            projects = new ArrayList<>();
        }
    }

    private void saveLocked() {
        try {
            indexFile.getParentFile().mkdirs();
            writeAtomic(indexFile, gson.toJson(projects).getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {
        }
    }

    private void copyAssetFile(String assetPath, File target) throws IOException {
        try (InputStream input = App.get().getAssets().open(assetPath)) {
            writeAtomic(target, readLimited(input, MAX_DOWNLOAD_BYTES));
        }
    }

    private void copyAssetTree(String assetPath, File target) throws IOException {
        AssetManager assets = App.get().getAssets();
        String[] children = assets.list(assetPath);
        if (children != null && children.length > 0) {
            target.mkdirs();
            for (String child : children) copyAssetTree(assetPath + "/" + child, new File(target, child));
            return;
        }
        copyAssetFile(assetPath, target);
    }

    static void unzip(File archive, File target) throws Exception {
        target.mkdirs();
        String canonicalTarget = target.getCanonicalPath() + File.separator;
        try (ZipInputStream input = new ZipInputStream(new FileInputStream(archive))) {
            ZipEntry entry;
            while ((entry = input.getNextEntry()) != null) {
                String name = entry.getName();
                if (name == null || name.isEmpty()) continue;
                if (!isSafeEntryName(name)) throw new NodeSourceException("导入", "压缩包包含不安全路径：" + name);
                File output = new File(target, name);
                if (!output.getCanonicalPath().startsWith(canonicalTarget)) {
                    throw new NodeSourceException("导入", "压缩包包含越权路径：" + name);
                }
                if (entry.isDirectory()) { output.mkdirs(); continue; }
                output.getParentFile().mkdirs();
                try (OutputStream stream = new FileOutputStream(output)) {
                    byte[] buffer = new byte[8192];
                    int read;
                    while ((read = input.read(buffer)) != -1) stream.write(buffer, 0, read);
                }
            }
        }
        flattenSingleRoot(target);
    }

    /** Removes a redundant single top-level directory introduced by many archives. */
    static void flattenSingleRoot(File target) throws IOException {
        File[] children = target.listFiles();
        if (children == null || children.length != 1 || !children[0].isDirectory()) return;
        File nested = children[0];
        if (new File(target, DEFAULT_ENTRY).isFile() || new File(target, "package.json").isFile()) return;
        File[] nestedChildren = nested.listFiles();
        if (nestedChildren == null || nestedChildren.length == 0) return;
        for (File child : nestedChildren) {
            File destination = new File(target, child.getName());
            // A child sharing the nested directory's name is fine: that directory
            // is about to be removed (e.g. "danmu_api/danmu_api").
            if (destination.exists() && !destination.equals(nested)) return;
        }
        // Move the nested directory aside first so children can take its name.
        File staging = new File(target, ".picktv-flatten-" + System.nanoTime());
        if (!nested.renameTo(staging)) return;
        File[] staged = staging.listFiles();
        if (staged == null) {
            staging.renameTo(nested);
            return;
        }
        for (File child : staged) {
            Files.move(child.toPath(), new File(target, child.getName()).toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        deleteRecursively(staging);
    }

    static boolean isSafeEntryName(String name) {
        if (name == null || name.isEmpty()) return false;
        if (name.startsWith("/")) return false;
        if (name.indexOf('\\') >= 0) return false;
        if (name.indexOf(':') >= 0) return false;
        // Only a literal ".." path segment is traversal; a file may legitimately
        // contain dots (e.g. Next.js "[[...path]]..js").
        for (String segment : name.split("/")) {
            if ("..".equals(segment)) return false;
        }
        return true;
    }

    static String entryName(String url) {
        String name = scriptName(url);
        return name.isEmpty() ? DEFAULT_ENTRY : name;
    }

    /** Returns the script file name when it is a supported entry, otherwise "". */
    static String scriptName(String fileName) {
        String name = baseName(fileName);
        if (name.isEmpty()) return "";
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".js") || lower.endsWith(".cjs") || lower.endsWith(".mjs") || lower.endsWith(".json")) return name;
        return "";
    }

    /** Derives a human readable project name from a file name. */
    static String nameFromFileName(String fileName) {
        String name = baseName(fileName);
        int dot = name.lastIndexOf('.');
        if (dot > 0) name = name.substring(0, dot);
        name = name.trim();
        return name.isEmpty() ? "本地 Node 项目" : name;
    }

    static String nameFromUrl(String url) {
        String entry = entryName(url);
        if (entry.equals(DEFAULT_ENTRY)) {
            try {
                java.net.URI uri = new java.net.URI(url);
                String host = uri.getHost();
                if (host != null && !host.isEmpty()) return host;
            } catch (Exception ignored) {
            }
            return "本地 Node 项目";
        }
        int dot = entry.lastIndexOf('.');
        return dot > 0 ? entry.substring(0, dot) : entry;
    }

    /** Strips directory, query and fragment, returning the bare file name. */
    private static String baseName(String fileName) {
        String name = fileName == null ? "" : fileName.replace('\\', '/');
        int cut = name.length();
        int query = name.indexOf('?');
        if (query >= 0) cut = Math.min(cut, query);
        int fragment = name.indexOf('#');
        if (fragment >= 0) cut = Math.min(cut, fragment);
        name = name.substring(0, cut);
        int slash = name.lastIndexOf('/');
        return slash >= 0 ? name.substring(slash + 1) : name;
    }

    private static boolean looksLikeZip(String fileName, byte[] bytes) {
        if (baseName(fileName).toLowerCase(Locale.ROOT).endsWith(".zip")) return true;
        return bytes.length > 4 && bytes[0] == 0x50 && bytes[1] == 0x4B;
    }

    static byte[] readAll(InputStream input) throws IOException {
        try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) output.write(buffer, 0, read);
            return output.toByteArray();
        }
    }

    static byte[] readLimited(InputStream input, long limit) throws IOException {
        try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) {
                output.write(buffer, 0, read);
                if (output.size() > limit) throw new IOException("响应超过大小限制");
            }
            return output.toByteArray();
        }
    }

    static void writeAtomic(File target, byte[] bytes) throws IOException {
        target.getParentFile().mkdirs();
        File staged = new File(target.getAbsolutePath() + ".new");
        try (FileOutputStream output = new FileOutputStream(staged)) {
            output.write(bytes);
            output.getFD().sync();
        }
        try {
            Files.move(staged.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException error) {
            Files.move(staged.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    static void deleteRecursively(File file) {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteRecursively(child);
        file.delete();
    }

    static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder builder = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) builder.append(String.format(Locale.ROOT, "%02x", b & 0xff));
            return builder.toString();
        } catch (Exception error) {
            return Integer.toHexString(value.hashCode());
        }
    }
}
