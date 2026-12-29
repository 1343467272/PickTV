package com.fongmi.android.tv.ui.dialog;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.TypedArray;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.Constant;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Config;
import com.fongmi.android.tv.bean.Device;
import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.bean.Keep;
import com.fongmi.android.tv.databinding.DialogDeviceBinding;
import com.fongmi.android.tv.impl.Callback;
import com.fongmi.android.tv.setting.Setting;
import com.fongmi.android.tv.ui.activity.ScanActivity;
import com.fongmi.android.tv.ui.adapter.DeviceAdapter;
import com.fongmi.android.tv.ui.custom.SpaceItemDecoration;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.ResUtil;
import com.fongmi.android.tv.utils.ScanTask;
import com.github.catvod.net.OkHttp;

import java.io.IOException;
import java.util.Locale;

import okhttp3.Call;
import okhttp3.FormBody;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Response;

public class SyncDialog extends BaseBottomSheetDialog implements DeviceAdapter.OnClickListener, ScanTask.Listener, SyncAddressDialog.Listener {

    private final FormBody.Builder body;
    private final OkHttpClient client;
    private final TypedArray mode;

    private DialogDeviceBinding binding;
    private DeviceAdapter adapter;
    private ScanTask scanTask;
    private String type;

    public SyncDialog() {
        body = new FormBody.Builder();
        scanTask = new ScanTask(this);
        client = OkHttp.client(Constant.TIMEOUT_SYNC);
        mode = ResUtil.getTypedArray(R.array.cast_mode);
    }

    public static SyncDialog create() {
        return new SyncDialog();
    }

    public SyncDialog history() {
        body.add("device", Device.get().toString());
        body.add("config", Config.vod().toString());
        body.add("targets", App.gson().toJson(History.prepareSync()));
        return type("history");
    }

    public SyncDialog keep() {
        body.add("device", Device.get().toString());
        body.add("targets", App.gson().toJson(Keep.getVod()));
        body.add("configs", App.gson().toJson(Config.findUrls()));
        return type("keep");
    }

    public void show(FragmentActivity activity) {
        for (Fragment f : activity.getSupportFragmentManager().getFragments()) if (f instanceof SyncDialog) return;
        show(activity.getSupportFragmentManager(), null);
    }

    private SyncDialog type(String type) {
        this.type = type;
        return this;
    }

    @Override
    protected ViewBinding getBinding(@NonNull LayoutInflater inflater, @Nullable ViewGroup container) {
        return binding = DialogDeviceBinding.inflate(inflater, container, false);
    }

    @Override
    protected void initView() {
        binding.mode.setVisibility(View.VISIBLE);
        setRecyclerView();
        getDevice();
        setMode();
    }

    @Override
    protected void initEvent() {
        binding.mode.setOnClickListener(v -> onMode());
        binding.mode.setOnLongClickListener(v -> onPublic());
        binding.scan.setOnClickListener(v -> onScan());
        binding.scan.setOnLongClickListener(v -> onAddress());
        binding.refresh.setOnClickListener(v -> onRefresh());
        binding.refresh.setOnLongClickListener(v -> onAddress());
    }

    private void setRecyclerView() {
        binding.recycler.setHasFixedSize(false);
        binding.recycler.setAdapter(adapter = new DeviceAdapter(this));
        binding.recycler.addItemDecoration(new SpaceItemDecoration(1, 16));
    }

    private void getDevice() {
        adapter.setItems(Device.getAll(), () -> {
            if (adapter.getItemCount() == 0) onRefresh();
            else binding.recycler.setVisibility(View.VISIBLE);
        });
    }

    private void setMode() {
        int index = Setting.getSyncMode();
        binding.mode.setImageResource(mode.getResourceId(index, 0));
        binding.mode.setTag(String.valueOf(index));
    }

    private void onMode() {
        int index = Setting.getSyncMode();
        Setting.putSyncMode(index = index == mode.length() - 1 ? 0 : ++index);
        binding.mode.setImageResource(mode.getResourceId(index, 0));
        binding.mode.setTag(String.valueOf(index));
    }

    private void onScan() {
        // 没有相机的设备（如 Waydroid、部分电视盒子）无法扫码，直接改为手动输入地址
        if (!requireContext().getPackageManager().hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) {
            SyncAddressDialog.show(this, SyncAddressDialog.SCAN);
            return;
        }
        launcher.launch(new Intent(requireActivity(), ScanActivity.class));
    }

    private boolean onAddress() {
        SyncAddressDialog.show(this, SyncAddressDialog.SCAN);
        return true;
    }

    @Override
    public void onAddress(int mode, String address) {
        if (mode == SyncAddressDialog.PUBLIC) {
            Setting.putSyncAddress(normalize(address));
            return;
        }
        if (address.isEmpty()) return;
        adapter.clear(() -> {
            Device.delete();
            scanTask.startByAddress(address);
            binding.recycler.setVisibility(View.GONE);
        });
    }

    private boolean onPublic() {
        SyncAddressDialog.show(this, SyncAddressDialog.PUBLIC);
        return true;
    }

    /** 对外地址写进 Device 之前先规范化，缺端口默认补 9978。 */
    private String normalize(String address) {
        String url = address.trim().replaceAll("/+$", "");
        if (url.isEmpty()) return "";
        if (!url.contains("://")) url = "http://" + url;
        HttpUrl parsed = HttpUrl.parse(url);
        if (parsed == null) return "";
        return parsed.newBuilder().port(parsed.port() == 80 ? 9978 : parsed.port()).encodedPath("/").query(null).build().toString().replaceAll("/$", "");
    }

    private void onRefresh() {
        adapter.clear(() -> {
            Device.delete();
            scanTask.start();
            binding.recycler.setVisibility(View.GONE);
        });
    }

    private void onSuccess() {
        dismiss();
    }

    @Override
    public void onFind(Device device) {
        binding.recycler.setVisibility(View.VISIBLE);
        adapter.sort(device);
    }

    @Override
    public void onItemClick(Device item) {
        String base = validBase(item);
        if (base == null) return;
        OkHttp.newCall(client, String.format(Locale.getDefault(), "%s/action?do=sync&mode=%s&type=%s", base, binding.mode.getTag().toString(), type), body.build()).enqueue(getCallback());
    }

    @Override
    public boolean onLongClick(Device item) {
        String mode = binding.mode.getTag().toString();
        if (mode.equals("0")) return false;
        if (mode.equals("2")) deleteLocal();
        String force = mode.equals("1") ? "&force=true" : "";
        String base = validBase(item);
        if (base == null) return true;
        OkHttp.newCall(client, String.format(Locale.getDefault(), "%s/action?do=sync&mode=%s&type=%s%s", base, mode, type, force), body.build()).enqueue(getCallback());
        return true;
    }

    private String validBase(Device item) {
        HttpUrl url = HttpUrl.parse(item.getIp());
        if (url == null || !("http".equals(url.scheme()) || "https".equals(url.scheme()))) {
            Notify.show("同步设备地址无效，请重新扫描");
            return null;
        }
        return url.newBuilder().encodedPath("/").query(null).build().toString().replaceAll("/$", "");
    }

    private void deleteLocal() {
        if (type.equals("keep")) Keep.deleteAll();
        if (type.equals("history")) History.delete(VodConfig.getCid());
    }

    private Callback getCallback() {
        return new Callback() {
            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) {
                String text = "";
                try {
                    text = response.body() == null ? "" : response.body().string();
                } catch (IOException ignored) {
                }
                String result = text;
                App.post(() -> onResult(result));
            }

            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                App.post(() -> Notify.show(e.getMessage()));
            }
        };
    }

    /** 对端把执行结果写进响应体：配置源不一致 / 回推失败 / 只上传，都要显式告诉用户，不能静默。 */
    private void onResult(String result) {
        if (result.contains("skip:config_mismatch")) {
            Notify.show(R.string.history_sync_source_mismatch);
            return;
        }
        onSuccess();
        if (result.contains("push_fail")) Notify.show(R.string.sync_push_failed);
        else if (result.contains("ok:m1")) Notify.show(R.string.sync_upload_only);
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        scanTask.stop();
    }

    private final ActivityResultLauncher<Intent> launcher = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
        if (result.getResultCode() == Activity.RESULT_OK && result.getData() != null) scanTask.start(result.getData().getStringExtra("address"));
    });
}
