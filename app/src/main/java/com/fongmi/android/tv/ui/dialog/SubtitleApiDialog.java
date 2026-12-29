package com.fongmi.android.tv.ui.dialog;

import android.content.DialogInterface;
import android.text.TextUtils;
import android.view.inputmethod.EditorInfo;

import androidx.fragment.app.Fragment;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.SubtitleApi;
import com.fongmi.android.tv.api.subtitle.SubtitleProvider;
import com.fongmi.android.tv.databinding.DialogSubtitleApiBinding;
import com.fongmi.android.tv.impl.SubtitleListener;
import com.fongmi.android.tv.setting.SubtitleSetting;
import com.fongmi.android.tv.utils.ResUtil;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/** Key/token entry for the active online subtitle source. */
public class SubtitleApiDialog extends BaseAlertDialog {

    private DialogSubtitleApiBinding binding;

    public static void show(Fragment fragment) {
        new SubtitleApiDialog().show(fragment.getChildFragmentManager(), null);
    }

    private SubtitleProvider provider() {
        return SubtitleApi.active();
    }

    @Override
    protected ViewBinding getBinding() {
        return binding = DialogSubtitleApiBinding.inflate(getLayoutInflater());
    }

    @Override
    protected MaterialAlertDialogBuilder getBuilder() {
        return builder()
                .setTitle(provider().label() + " · " + ResUtil.getString(R.string.subtitle_search_api_title))
                .setView(getBinding().getRoot())
                .setPositiveButton(R.string.dialog_positive, this::onPositive)
                .setNegativeButton(R.string.dialog_negative, null);
    }

    @Override
    protected void initView() {
        String text = SubtitleSetting.getProviderKey(provider().id());
        binding.text.setText(text);
        binding.text.setSelection(TextUtils.isEmpty(text) ? 0 : text.length());
        binding.input.setHelperText(provider().keyUrl());
    }

    @Override
    protected void initEvent() {
        binding.text.setOnEditorActionListener((textView, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) onPositive(null, 0);
            return true;
        });
    }

    private void onPositive(DialogInterface dialog, int which) {
        CharSequence text = binding.text.getText();
        String key = text == null ? "" : text.toString().trim();
        SubtitleSetting.putProviderKey(provider().id(), key);
        getListener().setSubtitleToken(key);
        dismiss();
    }

    private SubtitleListener getListener() {
        Fragment parent = getParentFragment();
        if (parent instanceof SubtitleListener) return (SubtitleListener) parent;
        return (SubtitleListener) requireActivity();
    }
}
