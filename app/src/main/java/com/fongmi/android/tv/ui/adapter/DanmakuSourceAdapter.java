package com.fongmi.android.tv.ui.adapter;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.fongmi.android.tv.databinding.AdapterDanmakuSourceBinding;

import java.util.ArrayList;
import java.util.List;

public final class DanmakuSourceAdapter extends RecyclerView.Adapter<DanmakuSourceAdapter.ViewHolder> {

    /** {@code isDefault}: this source is the show's remembered default (long-press to toggle). */
    public record Item(String source, int count, boolean isDefault) {}

    public interface OnClickListener {
        void onSourceClick(String source);

        /** Long-press toggles the source as this show's default danmaku source. */
        void onSourceLongClick(String source);
    }

    private final List<Item> items = new ArrayList<>();
    private final OnClickListener listener;
    private String selected = "";

    public DanmakuSourceAdapter(OnClickListener listener) { this.listener = listener; }

    public void setItems(List<Item> values, String selected) {
        items.clear();
        if (values != null) items.addAll(values);
        this.selected = selected == null ? "" : selected;
        notifyDataSetChanged();
    }

    public void select(String source) {
        selected = source;
        notifyDataSetChanged();
    }

    @NonNull
    @Override public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new ViewHolder(AdapterDanmakuSourceBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        Item item = items.get(position);
        holder.binding.text.setText((item.isDefault() ? "★ " : "") + item.source() + " (" + item.count() + ")");
        holder.binding.text.setSelected(item.source().equals(selected));
    }

    @Override public int getItemCount() { return items.size(); }

    public final class ViewHolder extends RecyclerView.ViewHolder implements View.OnClickListener, View.OnLongClickListener {
        private final AdapterDanmakuSourceBinding binding;
        ViewHolder(AdapterDanmakuSourceBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
            itemView.setOnClickListener(this);
            itemView.setOnLongClickListener(this);
        }
        @Override public void onClick(View view) {
            int position = getBindingAdapterPosition();
            if (position != RecyclerView.NO_POSITION) listener.onSourceClick(items.get(position).source());
        }
        @Override public boolean onLongClick(View view) {
            int position = getBindingAdapterPosition();
            if (position == RecyclerView.NO_POSITION) return false;
            listener.onSourceLongClick(items.get(position).source());
            return true;
        }
    }
}
