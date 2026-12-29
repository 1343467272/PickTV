package com.fongmi.android.tv.ui.adapter;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.fongmi.android.tv.bean.SubtitleSearchItem;
import com.fongmi.android.tv.databinding.AdapterSubtitleBinding;

import java.util.ArrayList;
import java.util.List;

public class SubtitleAdapter extends RecyclerView.Adapter<SubtitleAdapter.ViewHolder> {

    private final OnClickListener listener;
    private final List<SubtitleSearchItem> items;
    private OnLongClickListener longClickListener;

    public SubtitleAdapter(OnClickListener listener) {
        this.listener = listener;
        this.items = new ArrayList<>();
    }

    public interface OnClickListener {

        void onItemClick(SubtitleSearchItem item);
    }

    public interface OnLongClickListener {

        boolean onItemLongClick(SubtitleSearchItem item);
    }

    public SubtitleAdapter click(OnLongClickListener listener) {
        this.longClickListener = listener;
        return this;
    }

    public void clear() {
        int size = items.size();
        items.clear();
        notifyItemRangeRemoved(0, size);
    }

    public List<SubtitleSearchItem> getItems() {
        return new ArrayList<>(items);
    }

    public void setItems(List<SubtitleSearchItem> list) {
        clear();
        addAll(list);
    }

    public void addAll(List<SubtitleSearchItem> list) {
        if (list == null || list.isEmpty()) return;
        int start = items.size();
        items.addAll(list);
        notifyItemRangeInserted(start, list.size());
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new ViewHolder(AdapterSubtitleBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        SubtitleSearchItem item = items.get(position);
        holder.binding.text.setText(item.getText());
        holder.binding.text.setSelected(false);
    }

    public class ViewHolder extends RecyclerView.ViewHolder implements View.OnClickListener {

        private final AdapterSubtitleBinding binding;

        public ViewHolder(@NonNull AdapterSubtitleBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
            itemView.setOnClickListener(this);
            itemView.setOnLongClickListener(this::onLongClick);
        }

        @Override
        public void onClick(View view) {
            int position = getBindingAdapterPosition();
            if (position != RecyclerView.NO_POSITION && position < items.size()) listener.onItemClick(items.get(position));
        }

        private boolean onLongClick(View view) {
            int position = getBindingAdapterPosition();
            return longClickListener != null && position != RecyclerView.NO_POSITION && position < items.size()
                    && longClickListener.onItemLongClick(items.get(position));
        }
    }
}
