package com.fongmi.android.tv.ui.adapter;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.databinding.AdapterOfflineGroupBinding;
import com.fongmi.android.tv.offline.OfflineDownload;
import com.fongmi.android.tv.offline.OfflineGroup;

import java.util.ArrayList;
import java.util.List;

/** Renders one show (all of its cached episodes) in the offline library. */
public class OfflineGroupAdapter extends RecyclerView.Adapter<OfflineGroupAdapter.Holder> {

    public interface Listener {
        void onOpen(OfflineGroup<OfflineDownload> group);

        /** Continues the show from the episode and position the user last watched. */
        void onContinue(OfflineGroup<OfflineDownload> group);

        void onPause(OfflineGroup<OfflineDownload> group);

        void onResume(OfflineGroup<OfflineDownload> group);

        /** Batch-downloads the danmaku of this show's cached episodes. */
        void onDanmaku(OfflineGroup<OfflineDownload> group);

        /** Long-press entry point: manual danmaku search that overrides this show's sidecars. */
        void onDanmakuSearch(OfflineGroup<OfflineDownload> group);

        void onDelete(OfflineGroup<OfflineDownload> group);
    }

    private final Listener listener;
    private final List<OfflineGroup<OfflineDownload>> items = new ArrayList<>();

    public OfflineGroupAdapter(Listener listener) {
        this.listener = listener;
    }

    public void setItems(List<OfflineGroup<OfflineDownload>> value) {
        items.clear();
        if (value != null) items.addAll(value);
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new Holder(AdapterOfflineGroupBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        holder.bind(items.get(position));
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    class Holder extends RecyclerView.ViewHolder {

        private final AdapterOfflineGroupBinding binding;

        Holder(AdapterOfflineGroupBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }

        void bind(OfflineGroup<OfflineDownload> group) {
            Context context = binding.getRoot().getContext();
            binding.name.setText(group.getTitle());
            binding.summary.setText(context.getString(R.string.offline_group_summary, group.getCount(), group.getCompletedCount()));
            binding.progress.setProgress(group.getProgress());
            binding.progress.setVisibility(group.isAllCompleted() ? View.GONE : View.VISIBLE);
            // Nothing finished yet means there is no cache to continue from.
            binding.continuePlay.setVisibility(group.getCompletedCount() > 0 ? View.VISIBLE : View.GONE);
            binding.pause.setVisibility(group.isActive() ? View.VISIBLE : View.GONE);
            binding.resume.setVisibility(group.isPaused() ? View.VISIBLE : View.GONE);
            binding.getRoot().setOnClickListener(view -> listener.onOpen(group));
            binding.continuePlay.setOnClickListener(view -> listener.onContinue(group));
            binding.pause.setOnClickListener(view -> listener.onPause(group));
            binding.resume.setOnClickListener(view -> listener.onResume(group));
            binding.danmaku.setOnClickListener(view -> listener.onDanmaku(group));
            // Long-press opens the manual search, which can override the episodes that already have
            // a sidecar (the plain click only fills the missing ones).
            binding.danmaku.setOnLongClickListener(view -> {
                listener.onDanmakuSearch(group);
                return true;
            });
            binding.delete.setOnClickListener(view -> listener.onDelete(group));
        }
    }
}
