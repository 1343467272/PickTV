package com.fongmi.android.tv.ui.dialog;

import android.content.DialogInterface;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.bean.PlaybackCommand;
import com.fongmi.android.tv.databinding.DialogCommandBinding;
import com.fongmi.android.tv.player.PlayerManager;
import com.fongmi.android.tv.player.exo.ExoCommand;
import com.fongmi.android.tv.ui.adapter.CommandAdapter;
import com.fongmi.android.tv.ui.custom.SpaceItemDecoration;
import com.fongmi.android.tv.utils.Notify;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/**
 * 控制栏「指令」面板：输入一条播放指令立刻执行，也可以存成按钮下次一键触发。
 */
public class CommandDialog extends BaseBottomSheetDialog implements CommandAdapter.OnClickListener {

    private DialogCommandBinding binding;
    private CommandAdapter adapter;
    private PlayerManager player;
    private Runnable onDismiss;

    public static CommandDialog create() {
        return new CommandDialog();
    }

    public CommandDialog player(PlayerManager player) {
        this.player = player;
        return this;
    }

    /** 关闭后回调，用于刷新控制栏上的指令按钮。 */
    public CommandDialog onDismiss(Runnable onDismiss) {
        this.onDismiss = onDismiss;
        return this;
    }

    @Override
    public void onDismiss(@NonNull DialogInterface dialog) {
        super.onDismiss(dialog);
        if (onDismiss != null) onDismiss.run();
    }

    public void show(FragmentActivity activity) {
        for (Fragment f : activity.getSupportFragmentManager().getFragments()) if (f instanceof CommandDialog) return;
        show(activity.getSupportFragmentManager(), null);
    }

    @Override
    protected ViewBinding getBinding(@NonNull LayoutInflater inflater, @Nullable ViewGroup container) {
        return binding = DialogCommandBinding.inflate(inflater, container, false);
    }

    @Override
    protected void initView() {
        adapter = new CommandAdapter(this);
        binding.recycler.setItemAnimator(null);
        binding.recycler.addItemDecoration(new SpaceItemDecoration(1, 8));
        binding.recycler.setAdapter(adapter);
        load();
    }

    @Override
    protected void initEvent() {
        binding.run.setOnClickListener(view -> onRun());
        binding.save.setOnClickListener(view -> onSave());
        binding.input.setOnEditorActionListener((view, actionId, event) -> {
            if (actionId != EditorInfo.IME_ACTION_DONE) return false;
            onRun();
            return true;
        });
    }

    private void load() {
        adapter.addAll(PlaybackCommand.read());
        binding.recycler.setVisibility(adapter.getItemCount() == 0 ? View.GONE : View.VISIBLE);
    }

    private String getText() {
        return binding.input.getText() == null ? "" : binding.input.getText().toString().trim();
    }

    private void onRun() {
        String text = getText();
        if (TextUtils.isEmpty(text)) {
            Notify.show(R.string.command_empty);
            return;
        }
        if (execute(text)) binding.input.setText("");
    }

    private void onSave() {
        String text = getText();
        if (TextUtils.isEmpty(text)) {
            Notify.show(R.string.command_empty);
            return;
        }
        if (!ExoCommand.isSupported(text)) {
            Notify.show(R.string.command_unsupported);
            return;
        }
        PlaybackCommand.add(text, text);
        binding.input.setText("");
        load();
        Notify.show(R.string.command_saved);
    }

    private boolean execute(String text) {
        if (player == null) {
            Notify.show(R.string.command_unavailable);
            return false;
        }
        ExoCommand.Result result = ExoCommand.execute(player, text);
        if (result == ExoCommand.Result.APPLIED) return true;
        Notify.show(result == ExoCommand.Result.UNSUPPORTED ? R.string.command_unsupported : R.string.command_unavailable);
        return false;
    }

    private void confirmDelete(PlaybackCommand item) {
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.command_delete)
                .setMessage(item.getTitle())
                .setNegativeButton(R.string.dialog_negative, null)
                .setPositiveButton(R.string.dialog_positive, (dialog, which) -> {
                    PlaybackCommand.delete(item.getId());
                    load();
                })
                .show();
    }

    @Override
    public void onItemClick(PlaybackCommand item) {
        if (execute(item.getCommand())) dismiss();
    }

    @Override
    public void onItemLongClick(PlaybackCommand item) {
        confirmDelete(item);
    }
}
