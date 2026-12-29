package com.fongmi.android.tv.ui.dialog;

import android.app.Dialog;
import android.os.Bundle;
import android.view.inputmethod.EditorInfo;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.FragmentActivity;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.databinding.DialogSyncAddressBinding;
import com.fongmi.android.tv.setting.Setting;
import com.fongmi.android.tv.sync.ServerSync;
import com.fongmi.android.tv.utils.Notify;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/**
 * 自建同步服务器：输入服务器地址后可双向同步 / 仅上传 / 仅拉取观看历史。
 * 地址支持 ?token=xxx（服务端启用 TOKEN 时）。
 */
public class SyncServerDialog extends BaseAlertDialog {

    private DialogSyncAddressBinding binding;

    public static void show(FragmentActivity activity) {
        SyncServerDialog dialog = new SyncServerDialog();
        dialog.show(activity.getSupportFragmentManager(), null);
    }

    @Override
    protected ViewBinding getBinding() {
        return binding = DialogSyncAddressBinding.inflate(getLayoutInflater());
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        AlertDialog dialog = getBuilder().create();
        initView();
        initEvent();
        // 三个按钮都执行同步，校验失败时不自动关闭
        dialog.setOnShowListener(d -> {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> onAction(ServerSync.ALL));
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> onAction(ServerSync.PUSH));
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v -> onAction(ServerSync.PULL));
        });
        return dialog;
    }

    @Override
    protected MaterialAlertDialogBuilder getBuilder() {
        return builder().setTitle(R.string.sync_server_title).setView(getBinding().getRoot())
                .setPositiveButton(R.string.sync_server_all, null)
                .setNeutralButton(R.string.sync_server_push, null)
                .setNegativeButton(R.string.sync_server_pull, null);
    }

    @Override
    protected void initView() {
        binding.input.setHint(R.string.sync_server_hint);
        binding.text.setText(Setting.getSyncServer());
        binding.text.requestFocus();
    }

    @Override
    protected void initEvent() {
        binding.text.setOnEditorActionListener((textView, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) onAction(ServerSync.ALL);
            return true;
        });
    }

    private void onAction(int action) {
        String address = binding.text.getText().toString().trim();
        if (address.isEmpty()) {
            Notify.show(R.string.sync_server_empty);
            return;
        }
        if (ServerSync.target(address) == null) {
            Notify.show(R.string.sync_server_invalid);
            return;
        }
        Setting.putSyncServer(address);
        dismiss();
        ServerSync.start(action);
    }
}
