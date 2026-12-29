package com.fongmi.android.tv.ui.dialog;

import static android.view.View.GONE;
import static android.view.View.VISIBLE;

import android.net.Uri;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.media3.common.MediaMetadata;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.SubtitleApi;
import com.fongmi.android.tv.api.subtitle.SubtitleProvider;
import com.fongmi.android.tv.App;
import com.fongmi.android.tv.bean.Sub;
import com.fongmi.android.tv.bean.SubtitleSearchItem;
import com.fongmi.android.tv.bean.SubtitleSearchPage;
import com.fongmi.android.tv.databinding.DialogSubtitleSearchBinding;
import com.fongmi.android.tv.impl.SubtitleListener;
import com.fongmi.android.tv.player.PlayerHelper;
import com.fongmi.android.tv.player.PlayerManager;
import com.fongmi.android.tv.setting.SubtitleSetting;
import com.fongmi.android.tv.player.subtitle.LibassBridge;
import com.fongmi.android.tv.ui.activity.PlaybackActivity;
import com.fongmi.android.tv.ui.adapter.SubtitleAdapter;
import com.fongmi.android.tv.ui.custom.SpaceItemDecoration;
import com.fongmi.android.tv.utils.KeyUtil;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.ResUtil;
import com.fongmi.android.tv.utils.SubtitleArchive;
import com.fongmi.android.tv.utils.Task;
import com.fongmi.android.tv.utils.Util;
import com.google.android.material.chip.Chip;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

public final class SubtitleSearchDialog extends BaseBottomSheetDialog implements SubtitleAdapter.OnClickListener, SubtitleAdapter.OnLongClickListener, SubtitleListener {

    private final SubtitleAdapter adapter;
    private DialogSubtitleSearchBinding binding;
    private PlayerManager player;
    private String keyword = "";
    private int nextPos;
    private boolean loading;
    private boolean hasMore;
    private boolean pendingSecondary;

    public SubtitleSearchDialog() {
        this.adapter = new SubtitleAdapter(this).click(this::onItemLongClick);
    }

    public static SubtitleSearchDialog create() {
        return new SubtitleSearchDialog();
    }

    public SubtitleSearchDialog player(PlayerManager player) {
        this.player = player;
        return this;
    }

    public void show(FragmentActivity activity) {
        for (Fragment f : activity.getSupportFragmentManager().getFragments()) if (f instanceof SubtitleSearchDialog) return;
        show(activity.getSupportFragmentManager(), null);
    }

    @Override
    protected ViewBinding getBinding(@NonNull LayoutInflater inflater, @Nullable ViewGroup container) {
        return binding = DialogSubtitleSearchBinding.inflate(inflater, container, false);
    }

    @Override
    protected void initView() {
        binding.recycler.setAdapter(adapter);
        binding.recycler.setItemAnimator(null);
        binding.recycler.setHasFixedSize(false);
        binding.recycler.addItemDecoration(new SpaceItemDecoration(1, 16));
        binding.recycler.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                loadMoreIfNeeded(recyclerView);
            }
        });
        setupSources();
        Util.showKeyboard(binding.keyword);
        setKeyword(getTitle());
        if (!SubtitleApi.hasToken()) Notify.show(ResUtil.getString(R.string.subtitle_no_key, SubtitleApi.active().label()));
        else if (hasQuery()) search();
    }

    @Override
    protected void initEvent() {
        binding.setting.setOnClickListener(this::onSetting);
        binding.keyword.setOnEditorActionListener((textView, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH && hasQuery()) search();
            return true;
        });
        binding.keyword.setOnKeyListener((view, keyCode, event) -> {
            if (KeyUtil.isActionDown(event) && KeyUtil.isDownKey(event) && binding.recycler.getVisibility() == VISIBLE) return binding.recycler.requestFocus();
            return false;
        });
    }

    private CharSequence getTitle() {
        MediaMetadata metadata = player == null ? null : player.getMetadata();
        return metadata == null || TextUtils.isEmpty(metadata.title) ? "" : metadata.title;
    }

    private String getKeyword() {
        CharSequence text = binding.keyword == null ? null : binding.keyword.getText();
        return text == null ? "" : text.toString().trim();
    }

    private boolean hasQuery() {
        return !getKeyword().isEmpty();
    }

    private void setKeyword(CharSequence text) {
        String value = text == null ? "" : text.toString();
        binding.keyword.setText(value);
        binding.keyword.setSelection(value.length());
    }

    /** One chip per registered source; the checked one is the active provider. */
    private void setupSources() {
        binding.sources.setOnCheckedStateChangeListener(null);
        binding.sources.removeAllViews();
        SubtitleProvider active = SubtitleApi.active();
        for (SubtitleProvider provider : SubtitleApi.providers()) {
            Chip chip = (Chip) getLayoutInflater().inflate(R.layout.view_filter_chip, binding.sources, false);
            chip.setId(View.generateViewId());
            chip.setText(provider.label());
            chip.setTag(provider.id());
            chip.setChecked(provider.id().equals(active.id()));
            chip.setOnClickListener(view -> onSourceSelected(provider));
            binding.sources.addView(chip);
        }
    }

    private void onSourceSelected(SubtitleProvider provider) {
        if (!provider.id().equals(SubtitleApi.active().id())) SubtitleApi.setActive(provider.id());
        if (provider.needsKey() && !provider.isConfigured()) {
            Notify.show(ResUtil.getString(R.string.subtitle_no_key, provider.label()));
            SubtitleApiDialog.show(this);
            return;
        }
        if (hasQuery()) search();
        else Util.showKeyboard(binding.keyword);
    }

    private void onSetting(View view) {
        if (!SubtitleApi.active().needsKey()) {
            Notify.show(R.string.subtitle_source_no_key_needed);
            return;
        }
        SubtitleApiDialog.show(this);
    }

    @Override
    public void setSubtitleToken(String token) {
        if (hasQuery()) search();
    }

    private void showProgress() {
        loading = true;
        binding.progress.setVisibility(VISIBLE);
        binding.recycler.setVisibility(GONE);
        binding.keyword.setEnabled(false);
    }

    private void showResults(boolean empty) {
        loading = false;
        binding.keyword.setEnabled(true);
        binding.progress.setVisibility(GONE);
        binding.recycler.setVisibility(empty ? GONE : VISIBLE);
        if (!empty) binding.recycler.requestFocus();
    }

    private void search() {
        Util.hideKeyboard(binding.keyword);
        showProgress();
        adapter.clear();
        keyword = getKeyword();
        nextPos = 0;
        hasMore = true;
        requestSearch();
    }

    private void requestSearch() {
        SubtitleApi.search(keyword, nextPos, this::onSearch, this::onError);
    }

    private boolean loadMoreIfNeeded(RecyclerView recyclerView) {
        RecyclerView.LayoutManager manager = recyclerView.getLayoutManager();
        if (manager == null || loading || !hasMore) return false;
        int last = ((androidx.recyclerview.widget.LinearLayoutManager) manager).findLastVisibleItemPosition();
        if (last < adapter.getItemCount() - 1) return false;
        showProgress();
        requestSearch();
        return true;
    }

    private void onSearch(SubtitleSearchPage page) {
        int count = page.getResultCount();
        nextPos += count;
        hasMore = count >= SubtitleApi.pageSize();
        adapter.addAll(page.getItems());
        if (adapter.getItemCount() == 0) {
            showResults(true);
            Notify.show(R.string.error_empty);
        } else {
            showResults(false);
        }
    }

    private void onSearchError(Exception e) {
        hasMore = false;
        onError(e);
    }

    private void detail(SubtitleSearchItem item, boolean secondary) {
        showProgress();
        SubtitleApi.detail(item, items -> showItems(items, secondary), this::onError);
    }

    private void download(SubtitleSearchItem item, boolean secondary) {
        showProgress();
        SubtitleApi.loadSubtitle(item, items -> showDownloaded(items, secondary), this::onError);
    }

    private void showItems(List<SubtitleSearchItem> items, boolean secondary) {
        if (items.isEmpty()) {
            onEmpty();
            return;
        }
        nextPos = 0;
        hasMore = false;
        // A long press drills into the file list; the next tap then applies as secondary.
        pendingSecondary = secondary;
        adapter.setItems(items);
        showResults(false);
    }

    private void showDownloaded(List<SubtitleSearchItem> items, boolean secondary) {
        if (items.isEmpty()) onEmpty();
        else if (items.size() == 1) apply(items.get(0), secondary);
        else showItems(items, secondary);
    }

    /** Tap loads the primary subtitle; long press pins the same item as the secondary. */
    @Override
    public void onItemClick(SubtitleSearchItem item) {
        boolean secondary = pendingSecondary;
        pendingSecondary = false;
        resolve(item, secondary);
    }

    @Override
    public boolean onItemLongClick(SubtitleSearchItem item) {
        if (!canUseAsSecondary(item)) {
            Notify.show(R.string.subtitle_secondary_unsupported);
            return true;
        }
        resolve(item, true);
        return true;
    }

    private void resolve(SubtitleSearchItem item, boolean secondary) {
        if (item.isRemote()) download(item, secondary);
        else if (item.hasUrl()) apply(item, secondary);
        else detail(item, secondary);
    }

    private void apply(SubtitleSearchItem item, boolean secondary) {
        File file = new File(item.getUrl());
        if (!file.isFile()) {
            onError(new java.io.IOException(ResUtil.getString(R.string.subtitle_apply_failed)));
            return;
        }
        if (secondary) applySecondary(file);
        else applyPrimary(item, file);
    }

    private void applyPrimary(SubtitleSearchItem item, File file) {
        // The activity feeds the payload straight into the libass overlay, so playback is
        // not reloaded; it falls back to the Media3 track when that is not possible.
        if (requireActivity() instanceof PlaybackActivity activity) {
            activity.applyPrimarySubtitle(Uri.fromFile(file), file.getAbsolutePath(), item.getName(), item.getLang());
            dismiss();
            return;
        }
        if (player == null || player.isEmpty()) {
            Notify.show(R.string.subtitle_apply_start_first);
            return;
        }
        Sub sub = Sub.create(item.getName(), file.getAbsolutePath(), item.getLang(), PlayerHelper.getSubtitleMimeType(item.getName()));
        player.setSub(sub);
        dismiss();
    }

    private void applySecondary(File file) {
        if (!(requireActivity() instanceof PlaybackActivity activity)) return;
        activity.loadSecondaryAssSubtitle(Uri.fromFile(file));
        Notify.show(R.string.subtitle_secondary_applied);
        dismiss();
    }

    private boolean canUseAsSecondary(SubtitleSearchItem item) {
        if (!(requireActivity() instanceof PlaybackActivity)) return false;
        if (!LibassBridge.isAvailable()) return false;
        // SRT/WebVTT results are converted to ASS before the libass overlay sees them.
        return !PlayerHelper.getSubtitleMimeType(item.getName().isEmpty() ? item.getUrl() : item.getName()).isEmpty();
    }

    private void onEmpty() {
        showResults(adapter.getItemCount() == 0);
        Notify.show(R.string.error_empty);
    }

    private void onError(Exception e) {
        showResults(adapter.getItemCount() == 0);
        Notify.show(TextUtils.isEmpty(e.getMessage()) ? ResUtil.getString(R.string.error_empty) : e.getMessage());
    }

    @Override
    public void onDestroyView() {
        binding = null;
        SubtitleApi.cancel();
        super.onDestroyView();
    }
}
