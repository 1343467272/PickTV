package com.fongmi.android.tv.ui.dialog;

import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.databinding.DialogOfflineCacheBinding;
import com.fongmi.android.tv.offline.OfflineCacheRequest;
import com.fongmi.android.tv.offline.OfflineEnqueuer;
import com.fongmi.android.tv.offline.OfflineSelection;
import com.fongmi.android.tv.utils.Notify;

/** Chooses what to cache: the current episode, the whole show, or an episode range. */
public class OfflineCacheDialog extends BaseBottomSheetDialog {

    private DialogOfflineCacheBinding binding;
    private OfflineCacheRequest request;

    public static OfflineCacheDialog create() {
        return new OfflineCacheDialog();
    }

    public OfflineCacheDialog request(OfflineCacheRequest request) {
        this.request = request;
        return this;
    }

    public OfflineCacheDialog show(FragmentActivity activity) {
        for (Fragment fragment : activity.getSupportFragmentManager().getFragments()) {
            if (fragment instanceof OfflineCacheDialog) return this;
        }
        show(activity.getSupportFragmentManager(), null);
        return this;
    }

    @Override
    protected ViewBinding getBinding(@NonNull LayoutInflater inflater, @Nullable ViewGroup container) {
        binding = DialogOfflineCacheBinding.inflate(inflater, container, false);
        return binding;
    }

    @Override
    protected void initView() {
        int count = request == null ? 0 : request.count();
        binding.hint.setText(getString(R.string.offline_cache_hint, count));
        boolean hasCurrent = request != null && request.current != null;
        binding.current.setEnabled(hasCurrent);
        binding.current.setAlpha(hasCurrent ? 1f : 0.4f);
        binding.all.setEnabled(count > 0);
        binding.range.setEnabled(count > 1);
        binding.from.setText("1");
        binding.to.setText(String.valueOf(Math.max(count, 1)));
    }

    @Override
    protected void initEvent() {
        binding.current.setOnClickListener(view -> onCurrent());
        binding.all.setOnClickListener(view -> onRange(OfflineSelection.all(count())));
        binding.range.setOnClickListener(view -> onRange(OfflineSelection.range(count(), number(binding.from), number(binding.to))));
    }

    private void onCurrent() {
        if (request == null || request.current == null) return;
        OfflineEnqueuer.enqueueCurrent(request, request.currentDanmakuPath, result());
        dismiss();
    }

    private void onRange(int[] range) {
        if (request == null || range.length == 0) return;
        OfflineEnqueuer.enqueueRange(request, range, result());
        dismiss();
    }

    /**
     * Range resolution happens on a background thread after the sheet is dismissed, so the result
     * message must not touch the fragment's (now detached) context — build it from the application
     * context instead.
     */
    private OfflineEnqueuer.Callback result() {
        return (queued, skipped) -> Notify.show(App.get().getString(R.string.offline_cache_result, queued, skipped));
    }

    private int count() {
        return request == null ? 0 : request.count();
    }

    private int number(android.widget.EditText field) {
        CharSequence text = field.getText();
        if (TextUtils.isEmpty(text)) return 1;
        try {
            return Integer.parseInt(text.toString().trim());
        } catch (NumberFormatException e) {
            return 1;
        }
    }
}
