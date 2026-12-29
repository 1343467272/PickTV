package com.fongmi.android.tv.node;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;

import com.fongmi.android.tv.App;
import com.github.catvod.net.OkHttp;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * Android side of the local Node service manager.
 *
 * <p>It boots the embedded runtime with the bundled {@code service_manager.cjs}
 * script and talks to its loopback control API to start, stop, list and inspect
 * local Node projects. Every blocking call must run off the main thread.</p>
 */
public final class LocalNodeServiceManager {
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    private static final long HEALTH_CACHE_MILLIS = 2000;
    private static final long HEALTH_PROBE_MILLIS = 1000;
    private static final String PORT_FILE = "service_manager_port.txt";
    private static final String STARTUP_ERROR = "startup_error.log";
    private static final String SERVICE_LOG = "service.log";

    private final Object lock = new Object();
    private final LocalNodeProjectStore store = LocalNodeProjectStore.get();
    private volatile INodeRuntimeService service;
    private volatile ServiceConnection connection;
    private volatile int controlPort;
    private volatile long runtimeGeneration;
    private volatile boolean healthOk;
    private volatile long healthCheckedAt;
    private static volatile boolean runtimeUnsupported;

    private LocalNodeServiceManager() {
    }

    private static final class Holder {
        private static final LocalNodeServiceManager INSTANCE = new LocalNodeServiceManager();
    }

    public static LocalNodeServiceManager get() { return Holder.INSTANCE; }

    public boolean isRuntimeReady() { return controlPort > 0; }

    /** Starts (or restarts) one project and returns its loopback port. */
    public LocalNodeProject start(LocalNodeProject project) throws Exception {
        assertWorkerThread();
        ensureRuntime();
        File dir = store.projectDir(project);
        dir.mkdirs();
        if (!store.hasEntry(project)) throw new NodeSourceException("启动", "项目目录缺少入口文件（index.js / package.json）");
        JsonObject body = new JsonObject();
        body.addProperty("id", project.getId());
        body.addProperty("scriptPath", resolveScript(project, dir));
        body.addProperty("workingDir", dir.getAbsolutePath());
        body.add("env", buildEnv(project));
        project.setState(LocalNodeProject.State.STARTING);
        project.setError("");
        JsonObject response = postControl("/start", body, 90000);
        if (!success(response)) {
            String error = readSmall(new File(dir, STARTUP_ERROR));
            int newline = error.indexOf('\n');
            if (newline >= 0) error = error.substring(0, newline).trim();
            if (error.isEmpty()) error = message(response, "启动失败");
            project.setState(LocalNodeProject.State.FAILED);
            project.setError(error);
            store.persist();
            throw new NodeSourceException("启动", error);
        }
        int port = response.has("port") && !response.get("port").isJsonNull() ? response.get("port").getAsInt() : 0;
        project.setPort(port);
        if (port > 0) {
            project.setState(LocalNodeProject.State.RUNNING);
        } else {
            String error = readSmall(new File(dir, STARTUP_ERROR));
            if (!error.isEmpty()) {
                project.setState(LocalNodeProject.State.FAILED);
                project.setError(error);
                store.persist();
                throw new NodeSourceException("启动", error);
            }
            project.setState(LocalNodeProject.State.STARTING);
        }
        store.persist();
        syncForeground();
        return project;
    }

    public void stop(LocalNodeProject project) throws Exception {
        assertWorkerThread();
        project.setState(LocalNodeProject.State.STOPPING);
        if (controlPort > 0) {
            JsonObject body = new JsonObject();
            body.addProperty("id", project.getId());
            try {
                postControl("/stop", body, 15000);
            } catch (Throwable ignored) {
            }
        }
        project.setState(LocalNodeProject.State.STOPPED);
        project.setPort(0);
        project.setError("");
        store.persist();
        syncForeground();
    }

    public LocalNodeProject restart(LocalNodeProject project) throws Exception {
        assertWorkerThread();
        stop(project);
        return start(project);
    }

    /** Refreshes every persisted project from the runtime control API. */
    public void refresh() {
        assertWorkerThread();
        List<LocalNodeProject> projects = store.list();
        if (controlPort <= 0 || !healthy(controlPort, HEALTH_PROBE_MILLIS)) {
            for (LocalNodeProject project : projects) {
                project.setState(LocalNodeProject.State.STOPPED);
                project.setPort(0);
            }
            return;
        }
        Map<String, JsonObject> runtime = new HashMap<>();
        try {
            JsonObject response = getControl("/list", 5000);
            if (response.has("services") && response.get("services").isJsonArray()) {
                for (JsonElement element : response.getAsJsonArray("services")) {
                    if (!element.isJsonObject()) continue;
                    JsonObject item = element.getAsJsonObject();
                    if (item.has("id")) runtime.put(item.get("id").getAsString(), item);
                }
            }
        } catch (Throwable ignored) {
        }
        for (LocalNodeProject project : projects) {
            JsonObject item = runtime.get(project.getId());
            if (item == null) {
                project.setState(LocalNodeProject.State.STOPPED);
                project.setPort(0);
                continue;
            }
            project.setPort(item.has("port") ? item.get("port").getAsInt() : 0);
            project.setState(mapState(item.has("status") ? item.get("status").getAsString() : ""));
            if (project.getState() == LocalNodeProject.State.FAILED) {
                String error = readSmall(new File(store.projectDir(project), STARTUP_ERROR));
                if (!error.isEmpty()) project.setError(error);
            }
        }
    }

    public int runningCount() {
        int count = 0;
        for (LocalNodeProject project : store.list()) if (project.getState() == LocalNodeProject.State.RUNNING) count++;
        return count;
    }

    public String openUrl(LocalNodeProject project) throws NodeSourceException {
        if (project.getPort() <= 0) throw new NodeSourceException("打开", "服务未在运行");
        return "http://127.0.0.1:" + project.getPort() + "/";
    }

    public String readLogs(LocalNodeProject project) {
        File dir = store.projectDir(project);
        String logs = readTail(new File(dir, SERVICE_LOG), 96 * 1024);
        if (logs.isEmpty()) {
            String error = readSmall(new File(dir, STARTUP_ERROR));
            if (!error.isEmpty()) logs = error;
        }
        return logs;
    }

    public void stopAll() {
        assertWorkerThread();
        for (LocalNodeProject project : store.list()) {
            if (project.getState() == LocalNodeProject.State.STOPPED) continue;
            try {
                stop(project);
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * Starts every project flagged with auto-start. Called once when the app
     * process launches; already running projects are left untouched.
     */
    public void autoStartAll() {
        assertWorkerThread();
        refresh();
        boolean any = false;
        for (LocalNodeProject project : store.list()) {
            if (project.isAutoStart()) {
                any = true;
                break;
            }
        }
        if (!any) return;
        for (LocalNodeProject project : store.list()) {
            if (!project.isAutoStart()) continue;
            if (project.getState() == LocalNodeProject.State.RUNNING || project.getState() == LocalNodeProject.State.STARTING) continue;
            try {
                start(project);
            } catch (Throwable ignored) {
            }
        }
    }

    /** Stops every project and shuts the control process down. */
    public void shutdown() {
        assertWorkerThread();
        synchronized (lock) {
            stopAll();
            if (controlPort > 0) {
                try {
                    postControl("/shutdown", new JsonObject(), 5000);
                } catch (Throwable ignored) {
                }
            }
            controlPort = 0;
            runtimeGeneration++;
            try {
                if (service != null) service.stop();
            } catch (Throwable ignored) {
            }
            ServiceConnection old = connection;
            connection = null;
            service = null;
            if (old != null) try { App.get().unbindService(old); } catch (Throwable ignored) {}
            LocalNodeForegroundService.stop(App.get());
        }
    }

    private void ensureRuntime() throws Exception {
        synchronized (lock) {
            if (runtimeUnsupported) throw new NodeSourceException("本地 Node", "本地 Node 运行时在当前系统上不可用（V8 trap handler 兼容性问题）");
            if (controlPort > 0 && healthy(controlPort, HEALTH_PROBE_MILLIS)) return;
            store.installRuntimeAssets();
            File portFile = store.runtimeScript(PORT_FILE);
            portFile.delete();
            resetLocked();
            bindServiceLocked();
            File script = store.runtimeScript("service_manager.cjs");
            if (!script.isFile()) throw new NodeSourceException("本地 Node", "运行时脚本缺失");
            runtimeGeneration++;
            service.start(script.getAbsolutePath(), "", store.getRuntimeDir().getAbsolutePath(), new INodeRuntimeCallback.Stub() {
                @Override
                public void onExit(int code) {
                    controlPort = 0;
                    healthOk = false;
                }
            });
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (System.nanoTime() < deadline) {
                int port = readPortFile(portFile);
                if (port > 0 && healthy(port, 800)) {
                    controlPort = port;
                    healthOk = true;
                    healthCheckedAt = SystemClock.elapsedRealtime();
                    return;
                }
                if (!runtimeRunning()) {
                    runtimeUnsupported = true;
                    throw new NodeSourceException("本地 Node", "本地 Node 运行时启动失败（当前 Android/V8 组合不兼容）");
                }
                Thread.sleep(200);
            }
            throw new NodeSourceException("本地 Node", "Node 服务管理器启动超时");
        }
    }

    private void resetLocked() {
        try {
            if (service != null) service.stop();
        } catch (Throwable ignored) {
        }
        ServiceConnection old = connection;
        connection = null;
        service = null;
        controlPort = 0;
        if (old != null) try { App.get().unbindService(old); } catch (Throwable ignored) {}
        try {
            Thread.sleep(150);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
        }
    }

    private void bindServiceLocked() throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        connection = new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName name, IBinder binder) {
                service = INodeRuntimeService.Stub.asInterface(binder);
                latch.countDown();
            }

            @Override
            public void onServiceDisconnected(ComponentName name) {
                service = null;
                controlPort = 0;
            }
        };
        Intent intent = new Intent(App.get(), LocalNodeRuntimeService.class);
        if (!App.get().bindService(intent, connection, Context.BIND_AUTO_CREATE)) {
            throw new NodeSourceException("本地 Node", "无法绑定 Node 运行时服务");
        }
        if (!latch.await(5, TimeUnit.SECONDS) || service == null) {
            throw new NodeSourceException("本地 Node", "Node 运行时服务连接超时");
        }
    }

    private boolean runtimeRunning() {
        try {
            return service != null && service.isRunning();
        } catch (Throwable error) {
            return false;
        }
    }

    private JsonObject buildEnv(LocalNodeProject project) {
        JsonObject env = new JsonObject();
        env.addProperty("HOST", "127.0.0.1");
        env.addProperty("NODE_ENV", "production");
        env.addProperty("PICKTV_PROJECT_ID", project.getId());
        return env;
    }

    private String resolveScript(LocalNodeProject project, File dir) {
        String entry = project.getEntry();
        if (entry == null || entry.trim().isEmpty() || "index.js".equalsIgnoreCase(entry.trim())) {
            return store.runtimeScript("run-bundle.cjs").getAbsolutePath();
        }
        File candidate = new File(dir, entry);
        if (candidate.isFile()) return candidate.getAbsolutePath();
        return store.runtimeScript("run-bundle.cjs").getAbsolutePath();
    }

    private void syncForeground() {
        try {
            int running = runningCount();
            if (running > 0) LocalNodeForegroundService.sync(App.get(), running);
            else LocalNodeForegroundService.stop(App.get());
        } catch (Throwable ignored) {
        }
    }

    private boolean healthy(int port, long timeoutMillis) {
        long now = SystemClock.elapsedRealtime();
        if (healthOk && now - healthCheckedAt < HEALTH_CACHE_MILLIS) return true;
        boolean ok = false;
        try {
            JsonObject value = get("http://127.0.0.1:" + port + "/health", timeoutMillis);
            ok = success(value);
        } catch (Throwable ignored) {
        }
        healthOk = ok;
        healthCheckedAt = ok ? now : 0;
        return ok;
    }

    private JsonObject postControl(String path, JsonObject body, long timeoutMillis) throws Exception {
        int port = controlPort;
        if (port <= 0) throw new NodeSourceException("本地 Node", "服务管理器未就绪");
        Request request = new Request.Builder()
                .url("http://127.0.0.1:" + port + path)
                .post(RequestBody.create(body.toString(), JSON))
                .build();
        try (Response response = OkHttp.client(timeoutMillis).newCall(request).execute()) {
            if (!response.isSuccessful()) throw new NodeSourceException("本地 Node", "控制接口返回 HTTP " + response.code());
            return parse(response);
        }
    }

    private JsonObject getControl(String path, long timeoutMillis) throws Exception {
        int port = controlPort;
        if (port <= 0) throw new NodeSourceException("本地 Node", "服务管理器未就绪");
        return get("http://127.0.0.1:" + port + path, timeoutMillis);
    }

    private JsonObject get(String url, long timeoutMillis) throws Exception {
        Request request = new Request.Builder().url(url).build();
        try (Response response = OkHttp.client(timeoutMillis).newCall(request).execute()) {
            if (!response.isSuccessful()) throw new NodeSourceException("本地 Node", "HTTP " + response.code());
            return parse(response);
        }
    }

    private static JsonObject parse(Response response) throws Exception {
        if (response.body() == null) throw new NodeSourceException("本地 Node", "响应为空");
        String text = response.body().string();
        JsonElement json = JsonParser.parseString(text);
        if (!json.isJsonObject()) throw new NodeSourceException("本地 Node", "响应格式无效");
        return json.getAsJsonObject();
    }

    private static boolean success(JsonObject object) {
        return object != null && object.has("success") && object.get("success").getAsBoolean();
    }

    private static String message(JsonObject object, String fallback) {
        if (object != null && object.has("error") && !object.get("error").isJsonNull()) {
            String value = object.get("error").getAsString().trim();
            if (!value.isEmpty()) return value;
        }
        return fallback;
    }

    private static LocalNodeProject.State mapState(String status) {
        if (status == null) return LocalNodeProject.State.STOPPED;
        switch (status.toLowerCase(Locale.ROOT)) {
            case "running": return LocalNodeProject.State.RUNNING;
            case "starting": return LocalNodeProject.State.STARTING;
            case "stopping": return LocalNodeProject.State.STOPPING;
            case "error": return LocalNodeProject.State.FAILED;
            default: return LocalNodeProject.State.STOPPED;
        }
    }

    private static int readPortFile(File file) {
        try {
            if (!file.isFile()) return 0;
            String text = new String(readAll(new FileInputStream(file)), StandardCharsets.UTF_8).trim();
            int port = Integer.parseInt(text);
            return port > 0 && port <= 65535 ? port : 0;
        } catch (Throwable error) {
            return 0;
        }
    }

    private static String readSmall(File file) {
        try {
            if (!file.isFile()) return "";
            byte[] bytes = readAll(new FileInputStream(file));
            String text = new String(bytes, StandardCharsets.UTF_8).trim();
            return text.length() > 2000 ? text.substring(0, 2000) : text;
        } catch (Throwable error) {
            return "";
        }
    }

    private static String readTail(File file, int maxBytes) {
        try {
            if (!file.isFile()) return "";
            long length = file.length();
            long start = Math.max(0, length - maxBytes);
            try (InputStream input = new FileInputStream(file)) {
                long skipped = 0;
                while (skipped < start) {
                    long value = input.skip(start - skipped);
                    if (value <= 0) break;
                    skipped += value;
                }
                String text = new String(readAll(input), StandardCharsets.UTF_8);
                if (skipped > 0) {
                    int newline = text.indexOf('\n');
                    if (newline >= 0) text = text.substring(newline + 1);
                }
                return text;
            }
        } catch (Throwable error) {
            return "";
        }
    }

    private static byte[] readAll(InputStream input) throws IOException {
        try (input; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) output.write(buffer, 0, read);
            return output.toByteArray();
        }
    }

    private static void assertWorkerThread() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            throw new IllegalStateException("Local node operation cannot run on the main thread");
        }
    }
}
