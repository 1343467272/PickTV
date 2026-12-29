package com.fongmi.android.tv.ui.activity;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.text.format.Formatter;
import android.view.View;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.databinding.ActivityOfflineBinding;
import com.fongmi.android.tv.offline.OfflineCache;
import com.fongmi.android.tv.offline.OfflineDanmakuBatch;
import com.fongmi.android.tv.offline.OfflineDownload;
import com.fongmi.android.tv.offline.OfflineDownloader;
import com.fongmi.android.tv.offline.OfflineGroup;
import com.fongmi.android.tv.offline.OfflineIntents;
import com.fongmi.android.tv.offline.OfflineItem;
import com.fongmi.android.tv.offline.OfflineResume;
import com.fongmi.android.tv.ui.adapter.OfflineGroupAdapter;
import com.fongmi.android.tv.ui.base.BaseActivity;
import com.fongmi.android.tv.ui.dialog.DanmakuSearchDialog;
import com.fongmi.android.tv.ui.dialog.OfflineEpisodesDialog;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.Task;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.ArrayList;
import java.util.List;

/**
 * Offline library: one entry per show, with play/pause/delete per show or per episode, plus a batch
 * danmaku download for episodes that were cached without one.
 */
public class OfflineActivity extends BaseActivity implements OfflineDownloader.Listener, OfflineGroupAdapter.Listener {

    private ActivityOfflineBinding binding;
    private OfflineGroupAdapter adapter;

    public static void start(Context context) {
        Intent intent = new Intent(context, OfflineActivity.class);
        if (!(context instanceof Activity)) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        context.startActivity(intent);
    }

    /** Extending the flavour base activity is what puts the same wallpaper behind this page as the settings page. */
    @Override
    protected ViewBinding getBinding() {
        return binding = ActivityOfflineBinding.inflate(getLayoutInflater());
    }

    @Override
    protected void initView(Bundle savedInstanceState) {
        adapter = new OfflineGroupAdapter(this);
        binding.recycler.setLayoutManager(new LinearLayoutManager(this));
        binding.recycler.setAdapter(adapter);
        binding.toolbar.setTitle(R.string.offline_title);
        binding.toolbar.setNavigationOnClickListener(view -> finish());
        binding.danmaku.setOnClickListener(view -> onDanmaku());
    }

    @Override
    protected void onStart() {
        super.onStart();
        OfflineDownloader.get().addListener(this);
        updateDanmakuAction();
        refresh();
    }

    @Override
    protected void onStop() {
        OfflineDownloader.get().removeListener(this);
        super.onStop();
    }

    @Override
    public void onOfflineChanged() {
        refresh();
    }

    private void refresh() {
        Task.execute(() -> {
            List<OfflineGroup<OfflineDownload>> groups = OfflineGroup.group(OfflineDownloader.get().list());
            long size = OfflineDownloader.get().sizeBytes();
            App.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                adapter.setItems(groups);
                binding.empty.setVisibility(groups.isEmpty() ? View.VISIBLE : View.GONE);
                binding.size.setText(getString(R.string.offline_usage, Formatter.formatFileSize(this, size)));
            });
        });
    }

    /** Batch-fills the danmaku of every cached episode that still misses one. */
    private void onDanmaku() {
        Task.execute(() -> startDanmaku(items(OfflineDownloader.get().list())));
    }

    @Override
    public void onDanmaku(OfflineGroup<OfflineDownload> group) {
        Task.execute(() -> startDanmaku(items(group.getEntries())));
    }

    /**
     * Manual search for one show: the source the user picks replaces the danmaku sidecar of every
     * cached episode of that show, so a download that was filled with the wrong source can be
     * overridden without re-downloading the video.
     */
    @Override
    public void onDanmakuSearch(OfflineGroup<OfflineDownload> group) {
        List<OfflineItem> entries = items(group.getEntries());
        // The first episode's media URL lets the dialog also list the site extractors, exactly like a
        // playback search would; the catalogue sources answer without it.
        String url = entries.isEmpty() ? "" : entries.get(0).getUrl();
        DanmakuSearchDialog.create()
                .context(group.getTitle(), "", url, item -> startOverride(group.getTitle(), entries))
                .show(this);
    }

    private List<OfflineItem> items(List<OfflineDownload> downloads) {
        List<OfflineItem> items = new ArrayList<>();
        for (OfflineDownload download : downloads) items.add(download.getItem());
        return items;
    }

    private void startDanmaku(List<OfflineItem> items) {
        if (OfflineDanmakuBatch.start(OfflineCache.dir(), items, callback())) {
            App.post(this::updateDanmakuAction);
            return;
        }
        App.post(() -> Notify.show(getString(R.string.offline_danmaku_busy)));
    }

    /** Re-fetches every episode of the show from the source the search dialog just remembered. */
    private void startOverride(String title, List<OfflineItem> items) {
        if (OfflineDanmakuBatch.startOverride(OfflineCache.dir(), title, items, callback())) {
            updateDanmakuAction();
            return;
        }
        Notify.show(getString(R.string.offline_danmaku_busy));
    }

    private OfflineDanmakuBatch.Callback callback() {
        return new OfflineDanmakuBatch.Callback() {
            @Override
            public void onProgress(int done, int total) {
                if (isFinishing() || isDestroyed()) return;
                binding.danmaku.setText(getString(R.string.offline_danmaku_progress, done, total));
            }

            @Override
            public void onFinished(int saved, int total) {
                if (!isFinishing() && !isDestroyed()) updateDanmakuAction();
                Notify.show(total == 0 ? getString(R.string.offline_danmaku_none)
                        : getString(R.string.offline_danmaku_result, saved, total));
                refresh();
            }
        };
    }

    /** The header action mirrors the batch: a progress label while it runs, the entry point otherwise. */
    private void updateDanmakuAction() {
        boolean running = OfflineDanmakuBatch.isRunning();
        binding.danmaku.setEnabled(!running);
        binding.danmaku.setAlpha(running ? 0.4f : 1f);
        binding.danmaku.setText(running ? R.string.offline_danmaku_running : R.string.offline_danmaku_batch);
    }

    @Override
    public void onOpen(OfflineGroup<OfflineDownload> group) {
        OfflineEpisodesDialog.create().group(group).show(this);
    }

    /**
     * Plays what was last watched of this show straight from the cache: the show's watch history
     * picks the episode (and, through {@link com.fongmi.android.tv.offline.OfflineHistory}, the
     * position the player resumes at). A show that was only downloaded starts at its first
     * finished episode.
     */
    @Override
    public void onContinue(OfflineGroup<OfflineDownload> group) {
        Task.execute(() -> {
            History history = OfflineResume.history(items(group.getEntries()), group.getTitle());
            String url = history == null ? "" : history.getEpisodeUrl();
            String label = history == null ? "" : history.getVodRemarks();
            OfflineItem target = OfflineResume.pick(group.getEntries(), url, label);
            App.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (target == null) {
                    Notify.show(getString(R.string.offline_continue_empty));
                    return;
                }
                OfflineIntents.start(this, target);
            });
        });
    }

    @Override
    public void onPause(OfflineGroup<OfflineDownload> group) {
        for (OfflineDownload item : group.getEntries()) {
            if (item.isActive()) OfflineDownloader.get().pause(item.getItem().getId());
        }
        refresh();
    }

    @Override
    public void onResume(OfflineGroup<OfflineDownload> group) {
        for (OfflineDownload item : group.getEntries()) {
            if (item.isPaused()) OfflineDownloader.get().resume(item.getItem().getId());
        }
        refresh();
    }

    @Override
    public void onDelete(OfflineGroup<OfflineDownload> group) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.offline_delete_title)
                .setMessage(getString(R.string.offline_delete_message, group.getTitle()))
                .setNegativeButton(R.string.dialog_negative, null)
                .setPositiveButton(R.string.dialog_positive, (dialog, which) -> {
                    for (OfflineDownload item : group.getEntries()) {
                        OfflineDownloader.get().remove(item.getItem().getId());
                    }
                    refresh();
                })
                .show();
    }
}
