package com.fongmi.android.tv.utils;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.bean.Device;
import com.fongmi.android.tv.server.Server;
import com.github.catvod.net.OkHttp;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

import okhttp3.OkHttpClient;
import okhttp3.HttpUrl;
import okhttp3.Response;

public class ScanTask {

    private final CopyOnWriteArrayList<Future<?>> future;
    private final OkHttpClient client;
    private Listener listener;
    private final String self;

    public ScanTask(Listener listener) {
        this.client = OkHttp.client(1000);
        this.future = new CopyOnWriteArrayList<>();
        this.listener = listener;
        this.self = Util.getAndroidId();
    }

    public void start() {
        Task.execute(() -> run(getUrl()));
    }

    public void start(String url) {
        Task.execute(() -> run(List.of(url)));
    }

    public void startByAddress(String address) {
        Task.execute(() -> run(getUrl(address)));
    }

    public void stop() {
        listener = null;
        OkHttp.cancel(client, "scan");
        future.forEach(f -> f.cancel(true));
        future.clear();
    }

    private void run(List<String> urls) {
        for (String url : urls) future.add(Task.submitLarge(() -> findDevice(url)));
    }

    private List<String> getUrl() {
        String local = Server.get().getAddress();
        String base = local.substring(0, local.lastIndexOf(".") + 1);
        return IntStream.range(1, 256).mapToObj(i -> base + i + ":9978").toList();
    }

    // 手动输入地址时，按该 IP 所在的 /24 网段扫描，避免容器/跨网段环境下扫不到设备
    private List<String> getUrl(String address) {
        String url = address == null ? "" : address.trim().replaceAll("/+$", "");
        if (url.isEmpty()) return List.of();
        if (!url.contains("://")) url = "http://" + url;
        HttpUrl parsed = HttpUrl.parse(url);
        if (parsed == null) return List.of();
        String host = parsed.host();
        if (!host.contains(".")) return List.of(parsed.newBuilder().port(9978).encodedPath("/").query(null).build().toString().replaceAll("/$", ""));
        String base = "http://".concat(host.substring(0, host.lastIndexOf(".") + 1));
        return IntStream.range(1, 256).mapToObj(i -> base + i + ":9978").toList();
    }

    private void findDevice(String url) {
        if (url.equals(Server.get().getAddress())) return;
        try (Response res = OkHttp.newCall(client, url.concat("/device"), "scan").execute()) {
            Device device = Device.objectFrom(res.body().string());
            HttpUrl scanned = HttpUrl.parse(url);
            HttpUrl advertised = device == null ? null : HttpUrl.parse(device.getIp());
            if (device != null && (advertised == null || !("http".equals(advertised.scheme()) || "https".equals(advertised.scheme())))) {
                device.setIp(scanned == null ? "" : scanned.newBuilder().encodedPath("/").query(null).build().toString().replaceAll("/$", ""));
            }
            if (device != null && device.getUuid().equals(self)) return;
            if (device != null) App.post(() -> {
                if (listener != null) listener.onFind(device.save());
            });
        } catch (Exception ignored) {
        }
    }

    public interface Listener {

        void onFind(Device device);
    }
}
