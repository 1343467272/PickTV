package com.fongmi.android.tv.ui.dialog;

import androidx.fragment.app.FragmentActivity;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.databinding.DialogDohBinding;
import com.fongmi.android.tv.setting.DnsSetting;
import com.fongmi.android.tv.ui.adapter.DohAdapter;
import com.fongmi.android.tv.ui.custom.SpaceItemDecoration;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.List;

public class DohDialog extends BaseAlertDialog implements DohAdapter.OnClickListener {

    private DialogDohBinding binding;
    private DohAdapter adapter;
    private List<DnsSetting.Entry> entries;

    public static DohDialog create() {
        return new DohDialog();
    }

    public void show(FragmentActivity activity) {
        show(activity.getSupportFragmentManager(), null);
    }

    @Override
    protected ViewBinding getBinding() {
        return binding = DialogDohBinding.inflate(getLayoutInflater());
    }

    @Override
    protected MaterialAlertDialogBuilder getBuilder() {
        return builder().setView(getBinding().getRoot());
    }

    @Override
    protected void initView() {
        entries = DnsSetting.entries(requireContext());
        adapter = new DohAdapter(entries, this);
        adapter.setSelect(DnsSetting.index(entries));
        binding.recycler.setAdapter(adapter);
        binding.recycler.setHasFixedSize(true);
        binding.recycler.addItemDecoration(new SpaceItemDecoration(1, 16));
        binding.recycler.post(() -> binding.recycler.scrollToPosition(adapter.getSelect()));
    }

    @Override
    public void onItemClick(DnsSetting.Entry item) {
        Listener listener = (Listener) requireActivity();
        FragmentActivity activity = requireActivity();
        if (item.kind() == DnsSetting.CUSTOM_DOH) {
            dismiss();
            DnsSetting.promptDoh(activity, listener::onDnsChanged);
        } else if (item.kind() == DnsSetting.CUSTOM_SERVER) {
            dismiss();
            DnsSetting.promptServer(activity, listener::onDnsChanged);
        } else {
            DnsSetting.applyDoh(item.doh());
            listener.onDnsChanged();
            dismiss();
        }
    }

    @Override
    public void onStart() {
        super.onStart();
        setWidth(0.4f);
    }

    public interface Listener {

        void onDnsChanged();
    }
}
