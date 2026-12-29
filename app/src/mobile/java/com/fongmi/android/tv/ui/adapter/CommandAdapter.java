package com.fongmi.android.tv.ui.adapter;

import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.fongmi.android.tv.bean.PlaybackCommand;
import com.fongmi.android.tv.databinding.AdapterCommandBinding;

import java.util.ArrayList;
import java.util.List;

public class CommandAdapter extends RecyclerView.Adapter<CommandAdapter.ViewHolder> {

    private final OnClickListener listener;
    private final List<PlaybackCommand> items;

    public CommandAdapter(OnClickListener listener) {
        this.listener = listener;
        this.items = new ArrayList<>();
    }

    public interface OnClickListener {

        void onItemClick(PlaybackCommand item);

        void onItemLongClick(PlaybackCommand item);
    }

    public void addAll(List<PlaybackCommand> data) {
        items.clear();
        items.addAll(data);
        notifyDataSetChanged();
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new ViewHolder(AdapterCommandBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        holder.bind(items.get(position));
    }

    public class ViewHolder extends RecyclerView.ViewHolder {

        private final AdapterCommandBinding binding;

        public ViewHolder(@NonNull AdapterCommandBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
            binding.getRoot().setOnClickListener(view -> {
                PlaybackCommand item = item();
                if (item != null) listener.onItemClick(item);
            });
            binding.getRoot().setOnLongClickListener(view -> {
                PlaybackCommand item = item();
                if (item != null) listener.onItemLongClick(item);
                return true;
            });
        }

        private PlaybackCommand item() {
            int position = getBindingAdapterPosition();
            return position == RecyclerView.NO_POSITION ? null : items.get(position);
        }

        private void bind(PlaybackCommand item) {
            binding.text.setText(item.getTitle());
            binding.detail.setText(item.getCommand());
        }
    }
}
