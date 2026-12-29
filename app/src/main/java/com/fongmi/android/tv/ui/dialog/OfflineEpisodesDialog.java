package com.fongmi.android.tv.ui.dialog;

import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.databinding.DialogOfflineEpisodesBinding;
import com.fongmi.android.tv.offline.OfflineDownload;
import com.fongmi.android.tv.offline.OfflineDownloader;
import com.fongmi.android.tv.offline.OfflineGroup;
import com.fongmi.android.tv.offline.OfflineIntents;
import com.fongmi.android.tv.ui.adapter.OfflineAdapter;
import com.fongmi.android.tv.utils.Task;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.ArrayList;
import java.util.List;

/** Episode list of one show from the offline library. */
public class OfflineEpisodesDialog extends BaseBottomSheetDialog implements OfflineAdapter.Listener, OfflineDownloader.Listener {

    private DialogOfflineEpisodesBinding binding;
    private OfflineAdapter adapter;
    private String groupKey = "";
    private String groupTitle = "";

    public static OfflineEpisodesDialog create() {
        return new OfflineEpisodesDialog();
    }

    public OfflineEpisodesDialog group(OfflineGroup<OfflineDownload> group) {
        this.groupKey = group.getKey();
        this.groupTitle = group.getTitle();
        return this;
    }

    public OfflineEpisodesDialog show(FragmentActivity activity) {
        for (Fragment fragment : activity.getSupportFragmentManager().getFragments()) {
            if (fragment instanceof OfflineEpisodesDialog) return this;
        }
        show(activity.getSupportFragmentManager(), null);
        return this;
    }

    @Override
    protected ViewBinding getBinding(@NonNull LayoutInflater inflater, @Nullable ViewGroup container) {
        binding = DialogOfflineEpisodesBinding.inflate(inflater, container, false);
        return binding;
    }

    @Override
    protected void initView() {
        binding.title.setText(groupTitle);
        adapter = new OfflineAdapter(this);
        binding.recycler.setLayoutManager(new LinearLayoutManager(requireContext()));
        binding.recycler.setAdapter(adapter);
        refresh();
        // A long show must scroll inside the sheet instead of overflowing the screen.
        binding.recycler.post(() -> {
            if (binding == null) return;
            int max = (int) (getResources().getDisplayMetrics().heightPixels * 0.7f);
            if (binding.recycler.getHeight() > max) {
                ViewGroup.LayoutParams params = binding.recycler.getLayoutParams();
                params.height = max;
                binding.recycler.setLayoutParams(params);
            }
        });
    }

    @Override
    public void onStart() {
        super.onStart();
        OfflineDownloader.get().addListener(this);
    }

    @Override
    public void onStop() {
        OfflineDownloader.get().removeListener(this);
        super.onStop();
    }

    @Override
    public void onOfflineChanged() {
        refresh();
    }

    private void refresh() {
        Task.execute(() -> {
            List<OfflineDownload> mine = new ArrayList<>();
            for (OfflineDownload item : OfflineDownloader.get().list()) {
                if (OfflineGroup.key(item.getItem()).equals(groupKey)) mine.add(item);
            }
            App.post(() -> {
                if (!isAdded() || adapter == null) return;
                adapter.setItems(mine);
            });
        });
    }

    @Override
    public void onPlay(OfflineDownload item) {
        OfflineIntents.start(requireContext(), item.getItem());
    }

    @Override
    public void onPause(OfflineDownload item) {
        OfflineDownloader.get().pause(item.getItem().getId());
        refresh();
    }

    @Override
    public void onResume(OfflineDownload item) {
        OfflineDownloader.get().resume(item.getItem().getId());
        refresh();
    }

    @Override
    public void onDelete(OfflineDownload item) {
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.offline_delete_title)
                .setMessage(getString(R.string.offline_delete_message, item.getItem().getDisplayName()))
                .setNegativeButton(R.string.dialog_negative, null)
                .setPositiveButton(R.string.dialog_positive, (dialog, which) -> {
                    OfflineDownloader.get().remove(item.getItem().getId());
                    refresh();
                })
                .show();
    }
}
