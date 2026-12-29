package com.fongmi.android.tv.ui.adapter;

import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.fongmi.android.tv.bean.Track;
import com.fongmi.android.tv.databinding.AdapterTrackBinding;

import java.util.ArrayList;
import java.util.List;

public class TrackAdapter extends RecyclerView.Adapter<TrackAdapter.ViewHolder> {

    private final OnClickListener listener;
    private final List<Track> mItems;
    private OnLongClickListener longClickListener;

    public TrackAdapter(OnClickListener listener) {
        this.listener = listener;
        this.mItems = new ArrayList<>();
    }

    public interface OnClickListener {

        void onItemClick(Track item);
    }

    public interface OnLongClickListener {

        boolean onItemLongClick(Track item);
    }

    public TrackAdapter click(OnLongClickListener listener) {
        this.longClickListener = listener;
        return this;
    }

    public TrackAdapter addAll(List<Track> items) {
        mItems.addAll(items);
        notifyDataSetChanged();
        return this;
    }

    public int getSelected() {
        for (int i = 0; i < mItems.size(); i++) if (mItems.get(i).isSelected()) return i;
        return 0;
    }

    @Override
    public int getItemCount() {
        return mItems.size();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new ViewHolder(AdapterTrackBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        Track item = mItems.get(position);
        holder.binding.text.setText(item.getName());
        holder.binding.text.setSelected(item.isSelected());
        holder.binding.getRoot().setSelected(item.isSelected());
        // Only video rows carry a description (resolution · codec · fps · HDR · bitrate).
        boolean detailed = !TextUtils.isEmpty(item.getDetail());
        holder.binding.detail.setText(detailed ? item.getDetail() : "");
        holder.binding.detail.setVisibility(detailed ? View.VISIBLE : View.GONE);
        boolean marked = !TextUtils.isEmpty(item.getMark());
        holder.binding.mark.setText(item.getMark());
        holder.binding.mark.setVisibility(marked ? View.VISIBLE : View.GONE);
    }

    public class ViewHolder extends RecyclerView.ViewHolder implements View.OnClickListener {

        private final AdapterTrackBinding binding;

        public ViewHolder(@NonNull AdapterTrackBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
            itemView.setOnClickListener(this);
            itemView.setOnLongClickListener(this::onLongClick);
        }

        @Override
        public void onClick(View view) {
            listener.onItemClick(mItems.get(getLayoutPosition()).toggle());
        }

        private boolean onLongClick(View view) {
            int position = getLayoutPosition();
            return longClickListener != null && position != RecyclerView.NO_POSITION
                    && longClickListener.onItemLongClick(mItems.get(position));
        }
    }
}
