package com.fongmi.android.tv.node;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;
import android.os.SystemClock;
import android.util.Base64;

import com.fongmi.android.tv.App;
import com.github.catvod.net.OkHttp;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

public final class AndroidNodeSourceManager {
    public static final String RUNTIME_VERSION = "18.20.4";
    private static final int MAX_SCRIPT_BYTES = 64 * 1024 * 1024;
    private static final int MAX_RESPONSE_BYTES = 8 * 1024 * 1024;
    private static final long UPDATE_INTERVAL = TimeUnit.HOURS.toMillis(24);
    private static final long HEALTH_CACHE_MILLIS = 2000;
    private static final long HEALTH_PROBE_MILLIS = 800;
    private static final long HEALTH_RECOVERY_PROBE_MILLIS = 2000;
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");

    private final Object lock = new Object();
    private final ConcurrentHashMap<String, Object> spiderLocks = new ConcurrentHashMap<>();
    private final Set<Call> activeCalls = ConcurrentHashMap.newKeySet();
    private final Set<Call> activeSearchCalls = ConcurrentHashMap.newKeySet();
    private volatile NodeSourceStatus status = NodeSourceStatus.idle();
    private volatile INodeRuntimeService service;
    private volatile String activeManifest = "";
    private volatile int port;
    private volatile int playbackCount;
    private volatile boolean restartPending;
    private volatile boolean closePending;
    private volatile long runtimeGeneration;
    private volatile boolean healthOk;
    private volatile long healthCheckedAt;
    private ServiceConnection connection;

    private AndroidNodeSourceManager() {}

    public static AndroidNodeSourceManager get() { return Holder.INSTANCE; }
    private static final class Holder { private static final AndroidNodeSourceManager INSTANCE = new AndroidNodeSourceManager(); }

    public static boolean supports(String value) {
        if (value == null) return false;
        try {
            java.net.URI uri = new java.net.URI(value.trim());
            String scheme = uri.getScheme();
            return ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                    && uri.getPath() != null && uri.getPath().toLowerCase(Locale.ROOT).endsWith(".js.md5");
        } catch (Throwable e) {
            return false;
        }
    }

    public NodeSourceStatus getStatus() { return status; }

    public String getWebsiteUrl() throws NodeSourceException {
        int currentPort = port;
        if (currentPort < 1 || !healthy()) throw new NodeSourceException("配置中心", "Node 运行时未就绪，请稍后重试");
        return "http://127.0.0.1:" + currentPort + "/website";
    }

    static String normalizeForStorage(String raw) throws Exception { return SourceAddress.parse(raw).url; }

    public boolean requiresTrust(String raw) throws Exception {
        SourceAddress address = SourceAddress.parse(raw);
        return !("trusted:" + address.username).equals(NodeSourceSecretStore.get(trustKey(address.url)));
    }

    public String importSource(String raw) throws Exception {
        SourceAddress address = SourceAddress.parse(raw);
        if (!address.username.isEmpty() || !address.password.isEmpty()) {
            JsonObject credential = new JsonObject();
            credential.addProperty("username", address.username);
            credential.addProperty("password", address.password);
            NodeSourceSecretStore.put(secretKey(address.url), credential.toString());
        }
        NodeSourceSecretStore.put(trustKey(address.url), "trusted:" + address.username);
        return address.url;
    }

    public JsonObject ensureRunning(String manifest) throws Exception {
        assertWorkerThread();
        synchronized (lock) {
            String normalized = SourceAddress.parse(manifest).url;
            if (!NodeSourceSecretStore.get(trustKey(normalized)).startsWith("trusted:")) {
                throw new NodeSourceException("配置", "该 Node 点播源尚未获得运行许可，请重新添加并确认风险提示");
            }
            File source = sourceDir(normalized);
            updateIfNeeded(normalized, source, false);
            if (normalized.equals(activeManifest) && healthy()) return readConfig();
            if (!activeManifest.isEmpty() && !normalized.equals(activeManifest) && playbackCount > 0) {
                throw new NodeSourceException("切换", "请先结束当前 Node 源播放，再切换点播配置");
            }
            stopLocked();
            startLocked(normalized, source);
            return readConfig();
        }
    }

    public JsonObject checkForUpdate() throws Exception {
        assertWorkerThread();
        synchronized (lock) {
            if (activeManifest.isEmpty()) throw new NodeSourceException("更新", "尚未选择 Node 点播源");
            File source = sourceDir(activeManifest);
            boolean changed = updateIfNeeded(activeManifest, source, true);
            if (changed) {
                if (playbackCount > 0) restartPending = true;
                else { stopLocked(); startLocked(activeManifest, source); }
            }
            return readConfig();
        }
    }

    public JsonObject restart() throws Exception {
        assertWorkerThread();
        synchronized (lock) {
            if (activeManifest.isEmpty()) throw new NodeSourceException("启动", "尚未选择 Node 点播源");
            String manifest = activeManifest;
            File source = sourceDir(manifest);
            if (playbackCount > 0) {
                restartPending = true;
                return readConfig();
            }
            stopLocked();
            startLocked(manifest, source);
            return readConfig();
        }
    }

    public String spiderCall(String api, String method, JsonObject body, JsonElement ext) throws Exception {
        assertWorkerThread();
        String path = api.startsWith("/") ? api : "/" + api;
        Object spiderLock = spiderLocks.computeIfAbsent(path, ignored -> new Object());
        synchronized (spiderLock) {
            RuntimeSnapshot snapshot = prepareRuntime(method);
            try {
                return callSpider(snapshot, path, method, body, ext);
            } catch (Exception first) {
                int statusCode = first instanceof NodeSourceException error ? error.getStatusCode() : 0;
                if (statusCode != 0 || isSnapshotHealthy(snapshot)) {
                    if ("homeVod".equals(method) && (statusCode == 404 || statusCode == 405)) {
                        return post(snapshot, path + "/home", body == null ? new JsonObject() : body, false);
                    }
                    throw first;
                }
                RuntimeSnapshot recovered = recoverRuntime(snapshot, method);
                return callSpider(recovered, path, method, body, ext);
            }
        }
    }

    public void cancelSearches() {
        for (Call call : activeSearchCalls) call.cancel();
    }

    private RuntimeSnapshot prepareRuntime(String method) throws Exception {
        synchronized (lock) {
            if (activeManifest.isEmpty()) throw new NodeSourceException("Spider " + method, "Node 点播源未启动");
            // 只在 Node 进程真的不在时才拉起：/health 探测超时（事件循环被同步任务占住）不能触发重启，
            // 否则每次搜索都会重启运行时并等待最长 30 秒，表现为“Node 源搜索越来越慢”。
            if (!runtimeRunning()) startLocked(activeManifest, sourceDir(activeManifest));
            return new RuntimeSnapshot(port, runtimeGeneration, activeManifest);
        }
    }

    private RuntimeSnapshot recoverRuntime(RuntimeSnapshot failed, String method) throws Exception {
        synchronized (lock) {
            if (activeManifest.isEmpty()) throw new NodeSourceException("Spider " + method, "Node 点播源已停止");
            if (runtimeGeneration == failed.generation && (!runtimeRunning() || !healthy(HEALTH_RECOVERY_PROBE_MILLIS))) {
                String manifest = activeManifest;
                stopLocked();
                startLocked(manifest, sourceDir(manifest));
            }
            return new RuntimeSnapshot(port, runtimeGeneration, activeManifest);
        }
    }

    private String callSpider(RuntimeSnapshot snapshot, String path, String method, JsonObject body, JsonElement ext) throws Exception {
        JsonObject init = new JsonObject();
        init.add("ext", ext == null ? com.google.gson.JsonNull.INSTANCE : ext);
        boolean search = "search".equals(method);
        post(snapshot, path + "/init", init, search);
        ensureCurrent(snapshot, method);
        String value = post(snapshot, path + "/" + method, body == null ? new JsonObject() : body, search);
        ensureCurrent(snapshot, method);
        return value;
    }

    private boolean isSnapshotHealthy(RuntimeSnapshot snapshot) {
        synchronized (lock) {
            return isCurrent(snapshot) && healthy(HEALTH_RECOVERY_PROBE_MILLIS);
        }
    }

    private boolean isCurrent(RuntimeSnapshot snapshot) {
        return snapshot.port == port && snapshot.generation == runtimeGeneration && snapshot.manifest.equals(activeManifest);
    }

    private void ensureCurrent(RuntimeSnapshot snapshot, String method) throws NodeSourceException {
        if (!isCurrent(snapshot)) throw new NodeSourceException("Spider " + method, "Node 点播源已切换，请重试");
    }

    public void acquirePlayback() { synchronized (lock) { playbackCount++; } }

    public void releasePlayback() {
        synchronized (lock) {
            if (playbackCount > 0) playbackCount--;
            if (playbackCount == 0 && restartPending) {
                restartPending = false;
                new Thread(() -> { try { restart(); } catch (Throwable ignored) {} }, "Node-Restart").start();
            } else if (playbackCount == 0 && closePending) {
                closePending = false;
                stopLocked();
                activeManifest = "";
            }
        }
    }

    public void deactivate() {
        synchronized (lock) {
            if (playbackCount > 0) closePending = true;
            else { stopLocked(); activeManifest = ""; }
        }
    }

    public void close() {
        synchronized (lock) { closePending = false; restartPending = false; stopLocked(); activeManifest = ""; }
    }

    public void clearCurrentCache() throws Exception {
        synchronized (lock) {
            if (activeManifest.isEmpty()) return;
            if (playbackCount > 0) throw new NodeSourceException("缓存", "请先结束当前 Node 源播放，再清除缓存");
            File dir = sourceDir(activeManifest);
            stopLocked();
            delete(new File(dir, "data"));
            new File(dir, "data").mkdirs();
            startLocked(activeManifest, dir);
        }
    }

    public JsonObject normalizeConfig(JsonObject source) throws Exception {
        JsonObject result = new JsonObject();
        result.addProperty("name", "Android Node 点播");
        JsonArray sites = new JsonArray();
        JsonObject video = source.has("video") && source.get("video").isJsonObject() ? source.getAsJsonObject("video") : new JsonObject();
        JsonArray input = video.has("sites") && video.get("sites").isJsonArray() ? video.getAsJsonArray("sites") : new JsonArray();
        for (JsonElement element : input) {
            if (!element.isJsonObject()) continue;
            JsonObject site = element.getAsJsonObject().deepCopy();
            String key = string(site, "key");
            if (key.isEmpty()) continue;
            String path = apiPath(string(site, "api"), key);
            site.addProperty("key", key.startsWith("nodejs_") ? key : "nodejs_" + key);
            site.addProperty("type", 3);
            site.addProperty("api", "node://local" + path);
            sites.add(site);
        }
        result.add("sites", sites);
        result.add("lives", new JsonArray());
        String danmaku = string(source, "danmuSearchUrl");
        if (danmaku.isEmpty()) danmaku = string(video, "danmuSearchUrl");
        if (!danmaku.isEmpty()) result.addProperty("danmaku", resolveLoopback(danmaku));
        return result;
    }

    public String resolveLoopback(String value) {
        return resolveLoopback(value, port);
    }

    static String resolveLoopback(String value, int loopbackPort) {
        if (value == null || value.trim().isEmpty()) return "";
        String text = value.trim();
        try {
            java.net.URI uri = new java.net.URI(text);
            if (uri.isAbsolute() || uri.getRawAuthority() != null) {
                String host = uri.getHost();
                if (loopbackPort > 0 && ("127.0.0.1".equals(host) || "localhost".equalsIgnoreCase(host))) {
                    return new java.net.URI(uri.getScheme(), uri.getUserInfo(), "127.0.0.1", loopbackPort,
                            uri.getPath(), uri.getQuery(), uri.getFragment()).toString();
                }
                return value;
            }
        } catch (Exception ignored) {
            return value;
        }
        if (loopbackPort < 1 || loopbackPort > 65535) return value;
        HttpUrl base = HttpUrl.parse("http://127.0.0.1:" + loopbackPort + "/");
        HttpUrl resolved = base == null ? null : base.resolve(text);
        return resolved == null ? value : resolved.toString();
    }

    private void startLocked(String manifest, File source) throws Exception {
        if (service != null) stopLocked();
        File script = new File(source, "index.js");
        if (!script.isFile()) throw new NodeSourceException("启动", "Node 点播脚本不存在");
        File data = new File(source, "data");
        data.mkdirs();
        File bootstrap = bootstrapFile();
        int requestedPort = freePort();
        JsonObject runtime = new JsonObject();
        runtime.addProperty("script", script.getAbsolutePath());
        runtime.addProperty("dataDir", data.getAbsolutePath());
        runtime.addProperty("port", requestedPort);
        JsonObject environment = new JsonObject();
        String proxy = systemProxy();
        if (!proxy.isEmpty()) {
            environment.addProperty("HTTP_PROXY", proxy);
            environment.addProperty("HTTPS_PROXY", proxy);
            environment.addProperty("http_proxy", proxy);
            environment.addProperty("https_proxy", proxy);
        }
        runtime.add("environment", environment);
        File runtimeFile = new File(source, "runtime.json");
        writeAtomic(runtimeFile, runtime.toString().getBytes(StandardCharsets.UTF_8));
        bindService();
        emit(NodeSourceStatus.State.STARTING, "启动", "", requestedPort);
        service.start(bootstrap.getAbsolutePath(), runtimeFile.getAbsolutePath(), data.getAbsolutePath(), new INodeRuntimeCallback.Stub() {
            @Override public void onExit(int code) { if (port != 0) emit(NodeSourceStatus.State.FAILED, "运行时", "Node 进程已退出（" + code + "）", 0); }
        });
        port = requestedPort;
        activeManifest = manifest;
        runtimeGeneration++;
        healthOk = false;
        healthCheckedAt = 0;
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (System.nanoTime() < deadline) {
            if (healthy()) {
                emit(NodeSourceStatus.State.HEALTHY, "运行", "", port);
                return;
            }
            if (status.state == NodeSourceStatus.State.FAILED || !runtimeRunning()) {
                String error = status.error.isEmpty() ? "Node 运行时已停止" : status.error;
                stopLocked();
                throw new NodeSourceException("启动", error);
            }
            Thread.sleep(250);
        }
        stopLocked();
        throw new NodeSourceException("启动", "Node 点播服务启动超时");
    }

    private void bindService() throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        connection = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, IBinder binder) { service = INodeRuntimeService.Stub.asInterface(binder); latch.countDown(); }
            @Override public void onServiceDisconnected(ComponentName name) { service = null; port = 0; }
        };
        Intent intent = new Intent(App.get(), NodeRuntimeService.class);
        if (!App.get().bindService(intent, connection, Context.BIND_AUTO_CREATE)) throw new NodeSourceException("启动", "无法绑定 Node 运行时服务");
        if (!latch.await(5, TimeUnit.SECONDS) || service == null) throw new NodeSourceException("启动", "Node 运行时服务连接超时");
    }

    private void stopLocked() {
        runtimeGeneration++;
        for (Call call : activeCalls) call.cancel();
        int managedPid = 0;
        try { if (service != null) { managedPid = service.pid(); service.stop(); } } catch (Throwable ignored) {}
        ServiceConnection old = connection;
        connection = null;
        service = null;
        port = 0;
        healthOk = false;
        healthCheckedAt = 0;
        if (old != null) try { App.get().unbindService(old); } catch (Throwable ignored) {}
        if (managedPid > 0) try { Thread.sleep(100); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        emit(NodeSourceStatus.State.IDLE, "", "", 0);
    }

    private boolean updateIfNeeded(String manifest, File dir, boolean force) throws Exception {
        dir.mkdirs();
        File script = new File(dir, "index.js");
        File stamp = new File(dir, "updated-at");
        if (!force && script.isFile() && stamp.isFile() && System.currentTimeMillis() - stamp.lastModified() < UPDATE_INTERVAL) return false;
        try {
            emit(script.isFile() ? NodeSourceStatus.State.UPDATING : NodeSourceStatus.State.DOWNLOADING, "更新", "", port);
            String expected = new String(download(manifest, manifest, 1024), StandardCharsets.UTF_8).trim().toLowerCase(Locale.ROOT);
            if (!expected.matches("^[a-f0-9]{32}$")) throw new NodeSourceException("校验", "Node 点播源 MD5 文件无效");
            if (script.isFile() && expected.equals(md5(script))) {
                stamp.createNewFile(); stamp.setLastModified(System.currentTimeMillis());
                return false;
            }
            emit(NodeSourceStatus.State.VERIFYING, "校验", "", port);
            String scriptUrl = scriptUrl(manifest);
            byte[] bytes = download(scriptUrl, manifest, MAX_SCRIPT_BYTES);
            if (!expected.equals(md5(bytes))) throw new NodeSourceException("校验", "Node 点播源脚本 MD5 校验失败");
            File previous = new File(dir, "index.js.previous");
            if (script.isFile()) Files.copy(script.toPath(), previous.toPath(), StandardCopyOption.REPLACE_EXISTING);
            writeAtomic(script, bytes);
            stamp.createNewFile(); stamp.setLastModified(System.currentTimeMillis());
            return true;
        } catch (Exception e) {
            if (!script.isFile()) throw e;
            emit(NodeSourceStatus.State.HEALTHY, "更新", safe(e), port);
            return false;
        }
    }

    private byte[] download(String rawUrl, String credentialManifest, int limit) throws Exception {
        HttpUrl original = HttpUrl.get(rawUrl);
        HttpUrl current = original;
        String credential = NodeSourceSecretStore.get(secretKey(SourceAddress.parse(credentialManifest).url));
        for (int redirect = 0; redirect <= 5; redirect++) {
            Request.Builder builder = new Request.Builder().url(current);
            if (sameAuthority(original, current) && !credential.isEmpty()) {
                JsonObject value = JsonParser.parseString(credential).getAsJsonObject();
                String user = string(value, "username");
                String pass = string(value, "password");
                builder.header("Authorization", "Basic " + Base64.encodeToString((user + ":" + pass).getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP));
            }
            try (Response response = OkHttp.noRedirect(30000).newBuilder()
                    .callTimeout(120, TimeUnit.SECONDS).build().newCall(builder.build()).execute()) {
                if (response.isRedirect()) {
                    String location = response.header("Location");
                    HttpUrl next = location == null ? null : current.resolve(location);
                    if (next == null || !("http".equals(next.scheme()) || "https".equals(next.scheme()))) throw new NodeSourceException("下载", "Node 点播源重定向地址无效");
                    current = next;
                    continue;
                }
                byte[] bytes = readLimited(response.body().byteStream(), limit);
                if (!response.isSuccessful()) throw new NodeSourceException("下载", "Node 点播源返回 HTTP " + response.code() + safeBody(bytes), response.code());
                return bytes;
            }
        }
        throw new NodeSourceException("下载", "Node 点播源重定向次数过多");
    }

    private JsonObject readConfig() throws Exception {
        String value = get("/config", 10000);
        JsonElement json = JsonParser.parseString(value);
        if (!json.isJsonObject()) throw new NodeSourceException("配置", "Node 点播配置格式无效");
        return json.getAsJsonObject();
    }

    private boolean healthy() { return healthy(HEALTH_PROBE_MILLIS); }

    private boolean healthy(long timeoutMillis) {
        if (port == 0 || service == null) return false;
        long now = SystemClock.elapsedRealtime();
        // 短缓存命中直接返回：并发搜索时不必每个站点都打一次 /health，
        // 也避免事件循环繁忙时把“活着但忙”的运行时误判为挂了。
        if (healthOk && now - healthCheckedAt < HEALTH_CACHE_MILLIS) return true;
        boolean ok = probeHealth(timeoutMillis);
        healthOk = ok;
        healthCheckedAt = ok ? now : 0;
        return ok;
    }

    private boolean probeHealth(long timeoutMillis) {
        try {
            JsonObject value = JsonParser.parseString(get("/health", timeoutMillis)).getAsJsonObject();
            return value.has("ok") && value.get("ok").getAsBoolean();
        } catch (Throwable e) { return false; }
    }

    private boolean runtimeRunning() {
        try {
            return service != null && service.isRunning();
        } catch (Throwable e) {
            return false;
        }
    }

    private String get(String path, long timeoutMillis) throws Exception {
        Request request = new Request.Builder().url("http://127.0.0.1:" + port + path).build();
        try (Response response = OkHttp.noRedirect(timeoutMillis).newBuilder()
                .callTimeout(timeoutMillis, TimeUnit.MILLISECONDS).build().newCall(request).execute()) {
            byte[] bytes = readLimited(response.body().byteStream(), MAX_RESPONSE_BYTES);
            if (!response.isSuccessful()) throw new NodeSourceException("Node API", "Node 点播源返回 HTTP " + response.code() + safeBody(bytes), response.code());
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    private String post(RuntimeSnapshot snapshot, String path, JsonObject body, boolean search) throws Exception {
        ensureCurrent(snapshot, search ? "search" : "request");
        Request request = new Request.Builder().url("http://127.0.0.1:" + snapshot.port + path)
                .post(RequestBody.create(body.toString(), JSON)).build();
        Call call = OkHttp.noRedirect(30000).newBuilder()
                .callTimeout(30, TimeUnit.SECONDS).build().newCall(request);
        activeCalls.add(call);
        if (search) activeSearchCalls.add(call);
        try (Response response = call.execute()) {
            byte[] bytes = readLimited(response.body().byteStream(), MAX_RESPONSE_BYTES);
            if (!response.isSuccessful()) throw new NodeSourceException("Spider", "Node 点播源返回 HTTP " + response.code() + safeBody(bytes), response.code());
            return new String(bytes, StandardCharsets.UTF_8);
        } finally {
            activeCalls.remove(call);
            if (search) activeSearchCalls.remove(call);
        }
    }

    private record RuntimeSnapshot(int port, long generation, String manifest) {}

    private File bootstrapFile() throws Exception {
        File target = new File(App.get().getFilesDir(), "node-runtime/bootstrap.js");
        target.getParentFile().mkdirs();
        try (InputStream input = App.get().getAssets().open("node/bootstrap.js")) { writeAtomic(target, readLimited(input, 1024 * 1024)); }
        return target;
    }

    private File sourceDir(String manifest) { return new File(App.get().getFilesDir(), "node-source/" + sha256(manifest)); }
    private static String secretKey(String manifest) { return "node_source_secret_" + sha256(manifest); }
    private static String trustKey(String manifest) { return "node_source_trust_" + sha256(manifest); }

    private void emit(NodeSourceStatus.State state, String stage, String error, int valuePort) {
        status = new NodeSourceStatus(state, stage, error, valuePort, System.currentTimeMillis());
    }

    private static String apiPath(String api, String key) {
        if (api != null && !api.trim().isEmpty()) {
            HttpUrl url = HttpUrl.parse(api);
            if (url != null && url.encodedPath().contains("/spider/")) return url.encodedPath();
            if (api.startsWith("/")) return api;
        }
        return "/spider/" + java.net.URLEncoder.encode(key, StandardCharsets.UTF_8).replace("+", "%20") + "/3";
    }

    static String scriptUrl(String manifest) throws NodeSourceException {
        HttpUrl url = HttpUrl.parse(manifest);
        if (url == null || !url.encodedPath().toLowerCase(Locale.ROOT).endsWith(".js.md5")) {
            throw new NodeSourceException("配置", "Node 点播源地址必须以 .js.md5 结尾");
        }
        String path = url.encodedPath();
        return url.newBuilder().encodedPath(path.substring(0, path.length() - 4)).build().toString();
    }

    private static boolean sameAuthority(HttpUrl a, HttpUrl b) { return a.scheme().equals(b.scheme()) && a.host().equals(b.host()) && a.port() == b.port(); }
    private static String string(JsonObject object, String key) { return object.has(key) && !object.get(key).isJsonNull() ? object.get(key).getAsString().trim() : ""; }

    private static byte[] readLimited(InputStream input, int limit) throws Exception {
        try (input; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) {
                output.write(buffer, 0, read);
                if (output.size() > limit) throw new NodeSourceException("下载", "Node 点播源响应超过大小限制");
            }
            return output.toByteArray();
        }
    }

    private static void writeAtomic(File target, byte[] bytes) throws Exception {
        target.getParentFile().mkdirs();
        File staged = new File(target.getAbsolutePath() + ".new");
        try (FileOutputStream output = new FileOutputStream(staged)) { output.write(bytes); output.getFD().sync(); }
        Files.move(staged.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    private static String md5(File file) throws Exception { try (InputStream input = new FileInputStream(file)) { return digest("MD5", input); } }
    private static String md5(byte[] bytes) throws Exception { MessageDigest digest = MessageDigest.getInstance("MD5"); return hex(digest.digest(bytes)); }
    private static String sha256(String value) { try { return hex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); } catch (Exception e) { throw new IllegalStateException(e); } }
    private static String digest(String algorithm, InputStream input) throws Exception { MessageDigest digest = MessageDigest.getInstance(algorithm); byte[] buffer = new byte[8192]; int read; while ((read = input.read(buffer)) != -1) digest.update(buffer, 0, read); return hex(digest.digest()); }
    private static String hex(byte[] bytes) { StringBuilder value = new StringBuilder(bytes.length * 2); for (byte b : bytes) value.append(String.format(Locale.ROOT, "%02x", b & 0xff)); return value.toString(); }

    private static int freePort() throws Exception { try (ServerSocket socket = new ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) { return socket.getLocalPort(); } }
    private static String systemProxy() { String host = System.getProperty("http.proxyHost", "").trim(); String port = System.getProperty("http.proxyPort", "").trim(); return host.isEmpty() || port.isEmpty() ? "" : "http://" + host + ":" + port; }

    private static String safeBody(byte[] bytes) {
        String value = new String(bytes, StandardCharsets.UTF_8).trim().replaceAll("https?://[^\\s\\\"<>]+", "[url]")
                .replaceAll("(?i)(authorization|cookie|token|password|secret)\\s*[:=]\\s*[^,;\\s}]+", "$1=[redacted]")
                .replaceAll("\\s+", " ");
        if (value.length() > 512) value = value.substring(0, 512);
        return value.isEmpty() ? "" : "：" + value;
    }

    private static String safe(Throwable error) { String value = error.getMessage(); return value == null || value.isEmpty() ? error.getClass().getSimpleName() : value; }
    private static void assertWorkerThread() { if (Looper.myLooper() == Looper.getMainLooper()) throw new IllegalStateException("Node source operation cannot run on the main thread"); }

    private static void delete(File file) {
        if (!file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) delete(child);
        file.delete();
    }

    private record SourceAddress(String url, String username, String password) {
        static SourceAddress parse(String raw) throws Exception {
            if (!supports(raw)) throw new NodeSourceException("配置", "Node 点播源地址必须以 .js.md5 结尾");
            java.net.URI uri = new java.net.URI(raw.trim());
            String user = "", pass = "";
            if (uri.getRawUserInfo() != null) {
                String[] parts = uri.getRawUserInfo().split(":", 2);
                user = java.net.URLDecoder.decode(parts[0], StandardCharsets.UTF_8);
                pass = parts.length > 1 ? java.net.URLDecoder.decode(parts[1], StandardCharsets.UTF_8) : "";
            }
            java.net.URI clean = new java.net.URI(uri.getScheme().toLowerCase(Locale.ROOT), null, uri.getHost(), uri.getPort(), uri.getRawPath(), uri.getRawQuery(), null);
            return new SourceAddress(clean.toASCIIString(), user, pass);
        }
    }
}
