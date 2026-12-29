package com.fongmi.android.tv.sync;

import android.text.TextUtils;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.Constant;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.bean.Device;
import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.db.AppDatabase;
import com.fongmi.android.tv.event.RefreshEvent;
import com.fongmi.android.tv.setting.Setting;
import com.fongmi.android.tv.utils.Notify;
import com.github.catvod.net.OkHttp;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import okhttp3.Call;
import okhttp3.FormBody;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Response;

/**
 * 自建同步服务器通道：与局域网设备间同步（SyncDialog）互不影响。
 * 上传把本机当前配置源的历史推给服务器（FormBody: device + targets），
 * 拉取拿到服务端历史池后走 History.sync() 既有的合并策略（按站点/片名匹配、只写回进度与集数）。
 * 服务器地址可带 ?token=xxx 查询参数，GET/POST 时自动保留。
 *
 * <p>自动同步对齐主流视频 App（爱奇艺/腾讯视频）的行为：
 * 打开 App / 片源配置加载完成后静默拉取合并；退出播放页等关键节点后防抖上报。
 * 默认开启，可在设置中关闭（Setting.isAutoSync()）。失败静默，不打扰用户。</p>
 */
public class ServerSync {

    public static final int ALL = 0;
    public static final int PUSH = 1;
    public static final int PULL = 2;

    /** 退出播放后的防抖上报延迟：等异步的历史保存落库，再快速连续退出也只推一次。 */
    private static final long AUTO_PUSH_DELAY = 5000;

    /** 删除上报的防抖延迟：连删多条合并成一次请求。 */
    private static final long AUTO_DELETE_DELAY = 2000;

    /** 删除上报失败后的最大重试次数，超过则放弃（静默尽力而为，下次删除会再带新的）。 */
    private static final int AUTO_DELETE_RETRIES = 3;

    private static final Runnable AUTO_PUSH = ServerSync::doAutoPush;
    private static final Runnable AUTO_PULL = ServerSync::doAutoPull;
    private static final Runnable AUTO_DELETE = ServerSync::doAutoDelete;

    /** 待删除上报的身份（site@@@vodId，跨设备 key 的 cid 不同，不能拿完整 key 当身份）。 */
    private static final Set<String> PENDING_DELETE = new HashSet<>();

    private static int deleteRetries;

    public static void start(int action) {
        HttpUrl url = target(Setting.getSyncServer());
        if (url == null) {
            App.post(() -> Notify.show(R.string.sync_server_invalid));
            return;
        }
        OkHttpClient client = OkHttp.client(Constant.TIMEOUT_VOD);
        if (action == PULL) pull(client, url, 0, false);
        else push(client, url, action == ALL, false);
    }

    /** 配置源加载完成后调用：静默拉取服务端历史并合并。 */
    public static void autoPull() {
        if (!autoEnabled()) return;
        App.post(AUTO_PULL);
    }

    /** 退出播放页 / 删除历史等关键节点后调用：防抖静默上报本机历史。 */
    public static void scheduleAutoPush() {
        if (!autoEnabled()) return;
        App.post(AUTO_PUSH, AUTO_PUSH_DELAY);
    }

    /** 删除历史后调用：防抖把删除同步到服务器（墓碑），否则下次拉取会把已删记录"复活"。 */
    public static void scheduleAutoDelete(String... keys) {
        if (!autoEnabled()) return;
        for (String key : keys) {
            String identity = identityOfKey(key);
            if (!TextUtils.isEmpty(identity)) PENDING_DELETE.add(identity);
        }
        if (PENDING_DELETE.isEmpty()) return;
        App.post(AUTO_DELETE, AUTO_DELETE_DELAY);
    }

    private static boolean autoEnabled() {
        return Setting.isAutoSync() && !TextUtils.isEmpty(Setting.getSyncServer());
    }

    private static void doAutoPull() {
        HttpUrl url = target(Setting.getSyncServer());
        if (url == null) return;
        pull(OkHttp.client(Constant.TIMEOUT_VOD), url, 0, true);
    }

    private static void doAutoPush() {
        HttpUrl url = target(Setting.getSyncServer());
        if (url == null) return;
        push(OkHttp.client(Constant.TIMEOUT_VOD), url, false, true);
    }

    private static void doAutoDelete() {
        if (PENDING_DELETE.isEmpty()) return;
        HttpUrl url = target(Setting.getSyncServer());
        if (url == null) {
            PENDING_DELETE.clear();
            return;
        }
        List<String> keys = new ArrayList<>(PENDING_DELETE);
        HttpUrl deleteUrl = url.newBuilder().encodedPath("/history/delete").build();
        FormBody body = new FormBody.Builder().add("keys", App.gson().toJson(keys)).build();
        OkHttp.newCall(OkHttp.client(Constant.TIMEOUT_VOD), deleteUrl.toString(), body).enqueue(new okhttp3.Callback() {
            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) {
                int code = response.code();
                response.close();
                if (code < 300) {
                    // 成功才清空待删列表；删掉的身份服务端已打墓碑，拉取不会再拿到
                    PENDING_DELETE.removeAll(keys);
                    deleteRetries = 0;
                } else {
                    retryDelete();
                }
            }

            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                retryDelete();
            }
        });
    }

    private static void retryDelete() {
        if (++deleteRetries >= AUTO_DELETE_RETRIES) {
            deleteRetries = 0;
            PENDING_DELETE.clear();
            return;
        }
        App.post(AUTO_DELETE, AUTO_DELETE_DELAY);
    }

    /** 解析 key 的跨设备身份：site(小写)@@@vodId，与服务器 identityOf 规则一致。 */
    private static String identityOfKey(String key) {
        if (TextUtils.isEmpty(key)) return "";
        String[] parts = key.split(AppDatabase.SYMBOL);
        if (parts.length >= 2 && !parts[0].isEmpty() && !parts[1].isEmpty()) {
            return parts[0].trim().toLowerCase() + AppDatabase.SYMBOL + parts[1].trim();
        }
        return "";
    }

    /** 拉取合并前过滤仍在删除上报队列里的条目，防止"删除→马上重开历史页"的竞态复活。 */
    private static List<History> filterPendingDelete(List<History> items) {
        if (PENDING_DELETE.isEmpty() || items == null || items.isEmpty()) return items;
        List<History> result = new ArrayList<>();
        for (History item : items) {
            if (!PENDING_DELETE.contains(identityOfKey(item.getKey()))) result.add(item);
        }
        return result;
    }

    /** 服务器地址规范化：补 http:// 前缀，路径固定 /history，保留 query（token）。 */
    @Nullable
    public static HttpUrl target(String address) {
        String url = address == null ? "" : address.trim();
        if (url.isEmpty()) return null;
        if (!url.contains("://")) url = "http://" + url;
        HttpUrl parsed = HttpUrl.parse(url);
        if (parsed == null || !("http".equals(parsed.scheme()) || "https".equals(parsed.scheme()))) return null;
        return parsed.newBuilder().encodedPath("/history").build();
    }

    private static void push(OkHttpClient client, HttpUrl url, boolean pullAfter, boolean silent) {
        FormBody body = new FormBody.Builder()
                .add("device", Device.get().toString())
                .add("targets", App.gson().toJson(History.prepareSync()))
                .build();
        OkHttp.newCall(client, url.toString(), body).enqueue(new okhttp3.Callback() {
            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) {
                int code = response.code();
                response.close();
                if (code >= 300) {
                    fail(R.string.sync_server_fail, silent);
                    return;
                }
                if (pullAfter) pull(client, url, R.string.sync_server_all_done, silent);
                else if (!silent) App.post(() -> Notify.show(R.string.sync_server_push_done));
            }

            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                fail(e.getMessage(), silent);
            }
        });
    }

    private static void pull(OkHttpClient client, HttpUrl url, int doneRes, boolean silent) {
        OkHttp.newCall(client, url.toString()).enqueue(new okhttp3.Callback() {
            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) {
                try {
                    int code = response.code();
                    String text = response.body() == null ? "" : response.body().string();
                    if (code >= 300) {
                        fail(R.string.sync_server_fail, silent);
                        return;
                    }
                    JsonObject json = App.gson().fromJson(text, JsonObject.class);
                    if (json == null || !json.has("histories")) {
                        fail(R.string.sync_server_fail, silent);
                        return;
                    }
                    History.sync(filterPendingDelete(History.arrayFrom(json.getAsJsonArray("histories").toString())));
                    RefreshEvent.history();
                    if (!silent) App.post(() -> Notify.show(doneRes == 0 ? R.string.sync_server_pull_done : doneRes));
                } catch (Exception e) {
                    fail(e.getMessage(), silent);
                }
            }

            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                fail(e.getMessage(), silent);
            }
        });
    }

    private static void fail(Object message, boolean silent) {
        if (silent) return;
        App.post(() -> {
            if (message instanceof Integer) Notify.show((Integer) message);
            else Notify.show(message == null || String.valueOf(message).isEmpty() ? "Sync failed" : String.valueOf(message));
        });
    }
}
