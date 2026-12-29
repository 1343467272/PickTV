package com.fongmi.android.tv.ui.adapter;

import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.fongmi.android.tv.bean.Collect;
import com.fongmi.android.tv.databinding.AdapterTypeBinding;
import com.fongmi.android.tv.model.StreamSpeed;

import java.util.ArrayList;
import java.util.List;

public class CollectAdapter extends RecyclerView.Adapter<CollectAdapter.ViewHolder> {

    private final List<Collect> mItems;

    public CollectAdapter() {
        mItems = new ArrayList<>();
    }

    public void add(Collect item) {
        mItems.add(item);
        notifyItemInserted(mItems.size() - 1);
    }

    public void clear() {
        mItems.clear();
        notifyDataSetChanged();
    }

    /** Reorders the site tabs fastest-first; the all-sites tab is pinned at index 0. */
    public void sortBySpeed() {
        if (mItems.size() < 2) return;
        List<Collect> sorted = new ArrayList<>(mItems.subList(0, 1));
        List<Collect> sites = new ArrayList<>(mItems.subList(1, mItems.size()));
        sites.sort((left, right) -> StreamSpeed.compare(left.getSite().getKey(), right.getSite().getKey()));
        sorted.addAll(sites);
        mItems.clear();
        mItems.addAll(sorted);
        notifyDataSetChanged();
    }

    public Collect get(int position) {
        return mItems.get(position);
    }

    @Override
    public int getItemCount() {
        return mItems.size();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new ViewHolder(AdapterTypeBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        Collect item = mItems.get(position);
        holder.binding.getRoot().setOnClickListener(null);
        holder.binding.text.setText(item.getSite().getName());
    }

    public static class ViewHolder extends RecyclerView.ViewHolder {

        private final AdapterTypeBinding binding;

        ViewHolder(@NonNull AdapterTypeBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
