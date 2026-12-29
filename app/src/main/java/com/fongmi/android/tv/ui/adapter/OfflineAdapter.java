package com.fongmi.android.tv.ui.adapter;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.databinding.AdapterOfflineBinding;
import com.fongmi.android.tv.offline.OfflineDownload;

import java.util.ArrayList;
import java.util.List;

/** Renders one offline download with play/pause/resume/delete actions. */
public class OfflineAdapter extends RecyclerView.Adapter<OfflineAdapter.Holder> {

    public interface Listener {
        void onPlay(OfflineDownload item);

        void onPause(OfflineDownload item);

        void onResume(OfflineDownload item);

        void onDelete(OfflineDownload item);
    }

    private final Listener listener;
    private final List<OfflineDownload> items = new ArrayList<>();

    public OfflineAdapter(Listener listener) {
        this.listener = listener;
    }

    public void setItems(List<OfflineDownload> value) {
        items.clear();
        if (value != null) items.addAll(value);
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new Holder(AdapterOfflineBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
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

        private final AdapterOfflineBinding binding;

        Holder(AdapterOfflineBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }

        void bind(OfflineDownload item) {
            Context context = binding.getRoot().getContext();
            binding.name.setText(item.getItem().getDisplayName());
            binding.status.setText(statusText(context, item));
            binding.progress.setProgress(item.getProgress());
            binding.progress.setVisibility(item.isCompleted() || item.isFailed() ? View.GONE : View.VISIBLE);
            binding.play.setEnabled(item.isCompleted());
            binding.play.setAlpha(item.isCompleted() ? 1f : 0.4f);
            binding.pause.setVisibility(item.isActive() ? View.VISIBLE : View.GONE);
            binding.resume.setVisibility(item.isPaused() ? View.VISIBLE : View.GONE);
            binding.play.setOnClickListener(v -> listener.onPlay(item));
            binding.pause.setOnClickListener(v -> listener.onPause(item));
            binding.resume.setOnClickListener(v -> listener.onResume(item));
            binding.delete.setOnClickListener(v -> listener.onDelete(item));
        }

        private String statusText(Context context, OfflineDownload item) {
            if (item.isCompleted()) {
                return context.getString(R.string.offline_state_completed, item.getSizeBytes() / 1024 / 1024);
            }
            if (item.isFailed()) return context.getString(R.string.offline_state_failed);
            if (item.isPaused()) return context.getString(R.string.offline_state_paused, item.getProgress());
            if (item.isActive()) return context.getString(R.string.offline_state_downloading, item.getProgress());
            return context.getString(R.string.offline_state_waiting);
        }
    }
}
