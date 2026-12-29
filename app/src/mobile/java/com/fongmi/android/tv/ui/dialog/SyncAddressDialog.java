package com.fongmi.android.tv.ui.dialog;

import android.content.DialogInterface;
import android.os.Bundle;
import android.view.inputmethod.EditorInfo;

import androidx.fragment.app.Fragment;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.databinding.DialogSyncAddressBinding;
import com.fongmi.android.tv.setting.Setting;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

public class SyncAddressDialog extends BaseAlertDialog {

    public static final int SCAN = 0;
    public static final int PUBLIC = 1;

    private DialogSyncAddressBinding binding;
    private Listener listener;

    public static void show(Fragment fragment, int mode) {
        SyncAddressDialog dialog = new SyncAddressDialog();
        Bundle args = new Bundle();
        args.putInt("mode", mode);
        dialog.setArguments(args);
        dialog.listener = fragment instanceof Listener ? (Listener) fragment : null;
        dialog.show(fragment.getChildFragmentManager(), null);
    }

    private int getMode() {
        Bundle args = getArguments();
        return args == null ? SCAN : args.getInt("mode", SCAN);
    }

    private boolean isPublic() {
        return getMode() == PUBLIC;
    }

    private Listener getListener() {
        if (listener != null) return listener;
        Fragment parent = getParentFragment();
        return parent instanceof Listener ? (Listener) parent : null;
    }

    @Override
    protected ViewBinding getBinding() {
        return binding = DialogSyncAddressBinding.inflate(getLayoutInflater());
    }

    @Override
    protected MaterialAlertDialogBuilder getBuilder() {
        int title = isPublic() ? R.string.sync_public : R.string.sync_address;
        return builder().setTitle(title).setView(getBinding().getRoot()).setPositiveButton(R.string.dialog_positive, this::onPositive).setNegativeButton(R.string.dialog_negative, null);
    }

    @Override
    protected void initView() {
        if (isPublic()) binding.text.setText(Setting.getSyncAddress());
        binding.text.requestFocus();
    }

    @Override
    protected void initEvent() {
        binding.text.setOnEditorActionListener((textView, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) onPositive(null, 0);
            return true;
        });
    }

    private void onPositive(DialogInterface dialog, int which) {
        Listener listener = getListener();
        if (listener != null) listener.onAddress(getMode(), binding.text.getText().toString().trim());
        dismiss();
    }

    public interface Listener {

        void onAddress(int mode, String address);
    }
}
