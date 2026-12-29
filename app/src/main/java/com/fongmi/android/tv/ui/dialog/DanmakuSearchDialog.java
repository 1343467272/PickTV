package com.fongmi.android.tv.ui.dialog;

import static android.view.View.GONE;
import static android.view.View.VISIBLE;

import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.media3.common.MediaMetadata;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.DanmakuApi;
import com.fongmi.android.tv.bean.Danmaku;
import com.fongmi.android.tv.databinding.DialogDanmakuSearchBinding;
import com.fongmi.android.tv.impl.DanmakuListener;
import com.fongmi.android.tv.impl.DanmakuStreamListener;
import com.fongmi.android.tv.offline.OfflineDanmakuFetcher;
import com.fongmi.android.tv.player.PlayerManager;
import com.fongmi.android.tv.setting.DanmakuSetting;
import com.fongmi.android.tv.ui.adapter.DanmakuAdapter;
import com.fongmi.android.tv.ui.adapter.DanmakuSourceAdapter;
import com.fongmi.android.tv.ui.custom.SpaceItemDecoration;
import com.fongmi.android.tv.utils.KeyUtil;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.ResUtil;
import com.fongmi.android.tv.utils.Util;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Manual danmaku search. Lists every source the configured catalogue / extractors answer with, and
 * loads the entry the user picks.
 *
 * <p>Three gestures shape the result:</p>
 * <ul>
 *   <li>A normal tap loads the entry now. While an offline download is playing, the loaded XML also
 *       replaces the download's sidecar, so the manual override survives the next offline play.</li>
 *   <li>A long press on a row uses that entry as the show's 集数修正 reference ("参照这条弹幕修正
 *       集数"): the later episodes of the same show are matched as {@code video episode + delta},
 *       and the entry is marked as the corrected match in every source list. While the correction
 *       is also remembered as the show's default source, it only affects this show.</li>
 *   <li>A long press on a source chip toggles that source as the show's default danmaku source
 *       ("长按设置默认来源，再次长按撤销"), so every later episode starts from it.</li>
 * </ul>
 *
 * <p>The dialog normally runs with a {@link PlayerManager}. The offline library runs it without one
 * through {@link #context(String, String, String, OnSelect)} and handles the pick itself.</p>
 */
public final class DanmakuSearchDialog extends BaseBottomSheetDialog
        implements DanmakuAdapter.OnClickListener, DanmakuSourceAdapter.OnClickListener, DanmakuListener {

    /** Receives the entry the user picked when the dialog runs without a player. */
    public interface OnSelect {
        void onSelect(Danmaku item);
    }

    private final DanmakuAdapter adapter;
    private final DanmakuSourceAdapter sourceAdapter;
    private final Map<String, List<Danmaku>> groups;
    private DialogDanmakuSearchBinding binding;
    private PlayerManager player;
    private OnSelect selectListener;
    private String title = "";
    private String episode = "";
    private String url = "";
    private String offlineId;
    private List<DanmakuSourceAdapter.Item> sources = new ArrayList<>();
    private String currentSource = "";
    private String defaultSource = "";

    public DanmakuSearchDialog() {
        this.adapter = new DanmakuAdapter(this);
        this.sourceAdapter = new DanmakuSourceAdapter(this);
        this.groups = new LinkedHashMap<>();
    }

    public static DanmakuSearchDialog create() {
        return new DanmakuSearchDialog();
    }

    public DanmakuSearchDialog player(PlayerManager player) {
        this.player = player;
        return this;
    }

    /**
     * Player-less mode: the offline library searches for a show it is not playing. The picked entry
     * is reported through {@code select} instead of being pushed onto a player.
     */
    public DanmakuSearchDialog context(String title, String episode, String url, OnSelect select) {
        this.title = title == null ? "" : title;
        this.episode = episode == null ? "" : episode;
        this.url = url == null ? "" : url;
        this.selectListener = select;
        return this;
    }

    /** Offline playback: the picked danmaku also replaces this download's sidecar. */
    public DanmakuSearchDialog offlineId(String id) {
        this.offlineId = id;
        return this;
    }

    public void show(FragmentActivity activity) {
        for (Fragment f : activity.getSupportFragmentManager().getFragments()) if (f instanceof DanmakuSearchDialog) return;
        show(activity.getSupportFragmentManager(), null);
    }

    @Override
    protected ViewBinding getBinding(@NonNull LayoutInflater inflater, @Nullable ViewGroup container) {
        return binding = DialogDanmakuSearchBinding.inflate(inflater, container, false);
    }

    @Override
    protected void initView() {
        binding.recycler.setAdapter(adapter);
        binding.recycler.setItemAnimator(null);
        binding.recycler.setHasFixedSize(false);
        binding.recycler.addItemDecoration(new SpaceItemDecoration(1, 16));
        binding.source.setAdapter(sourceAdapter);
        binding.source.setItemAnimator(null);
        binding.source.addItemDecoration(new SpaceItemDecoration(12));
        Util.showKeyboard(binding.keyword);
        setKeyword(getTitle());
    }

    @Override
    protected void initEvent() {
        binding.link.setOnClickListener(this::onLink);
        binding.keyword.setOnEditorActionListener((textView, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH && !getKeyword().isEmpty()) search();
            return true;
        });
        binding.keyword.setOnKeyListener((view, keyCode, event) -> {
            if (KeyUtil.isActionDown(event) && KeyUtil.isDownKey(event) && binding.source.getVisibility() == VISIBLE) return binding.source.requestFocus();
            return false;
        });
    }

    @Override
    public void onItemClick(Danmaku item) {
        // 记住用户选定的来源，后续同一影视剧（含换集）都优先加载该来源。
        String show = getTitle().toString();
        DanmakuApi.rememberManualSource(show, item);
        // 目录结果为了秒出「所有来源」没有预先下载；选中后再跑一遍
        // chConvert/屏蔽词/合并/智能配色管线，避免手动选择绕过这些设置。
        showProgress();
        DanmakuApi.materializeSelection(item, show, getEpisode(), this::onSelected, error -> onSelected(item));
    }

    /**
     * 长按弹幕行：以该条弹幕为参照修正本剧的集数匹配，同时把它所属来源设为本剧默认弹幕源。
     * 同一参照再次长按撤销。集数修正按影视剧（标题）保存，只影响同一部剧的后续集数。
     */
    @Override
    public void onItemLongClick(Danmaku item) {
        String show = getTitle().toString();
        if (show.isEmpty() || item == null || item.getSource().isEmpty()) return;
        Integer video = DanmakuApi.episodeNumber(getEpisode());
        Integer reference = item.getEpisodeNumber() == null
                ? DanmakuApi.episodeNumber(item.getEpisodeName()) : item.getEpisodeNumber();
        Integer delta = video == null || reference == null ? null : reference - video;
        boolean remembered = DanmakuApi.toggleManualReference(show, item, delta);
        Notify.show(referenceMessage(remembered, delta, video, reference));
        refreshDefault();
        refreshSelection();
    }

    /** 长按结果提示：说明默认来源与集数修正各自是否生效。 */
    private String referenceMessage(boolean remembered, Integer delta, Integer video, Integer reference) {
        if (!remembered) return ResUtil.getString(R.string.danmaku_reference_cleared);
        if (delta == null || video == null || reference == null) {
            return ResUtil.getString(R.string.danmaku_reference_unavailable);
        }
        if (delta == 0) return ResUtil.getString(R.string.danmaku_reference_same);
        return ResUtil.getString(R.string.danmaku_reference_set, video, reference);
    }

    /** 长按来源：同上，按来源切换。 */
    @Override
    public void onSourceLongClick(String source) {
        List<Danmaku> items = groups.get(source);
        if (items == null || items.isEmpty()) return;
        toggleDefault(items.get(0));
    }

    @Override
    public void onSourceClick(String source) {
        sourceAdapter.select(source);
        showSource(source);
        binding.recycler.requestFocus();
    }

    private void onSelected(Danmaku item) {
        persistOffline(item);
        if (player != null) player.setDanmaku(item);
        if (selectListener != null) selectListener.onSelect(item);
        dismiss();
    }

    /** Keeps a manual choice across offline playback by replacing the download's sidecar. */
    private void persistOffline(Danmaku item) {
        if (TextUtils.isEmpty(offlineId) || item == null || item.getUrl().isEmpty()) return;
        OfflineDanmakuFetcher.saveLocal(offlineId, item.getUrl());
    }

    /** 长按设置该弹幕源为同一影视剧的默认弹幕源；再次长按同一弹幕源撤销。 */
    private void toggleDefault(Danmaku item) {
        String show = getTitle().toString();
        if (show.isEmpty() || item == null || item.getSource().isEmpty()) return;
        boolean nowDefault = DanmakuApi.toggleDefaultSource(show, item);
        Notify.show(nowDefault ? R.string.danmaku_default_set : R.string.danmaku_default_cleared);
        refreshDefault();
        // 撤销默认来源会一并清掉该剧的集数修正，列表里的匹配标记要跟着回到自动匹配。
        refreshSelection();
    }

    /** Recomputes which listed source is the show's default and repaints the list markers. */
    private void refreshDefault() {
        computeDefault();
        sourceAdapter.setItems(withDefault(sources), currentSource);
        adapter.setDefaultSource(defaultSource);
    }

    private void computeDefault() {
        defaultSource = "";
        String show = getTitle().toString();
        if (show.isEmpty()) return;
        for (DanmakuSourceAdapter.Item entry : sources) {
            List<Danmaku> items = groups.get(entry.source());
            if (items == null || items.isEmpty()) continue;
            if (DanmakuApi.isDefaultSource(show, items.get(0))) {
                defaultSource = entry.source();
                return;
            }
        }
    }

    private List<DanmakuSourceAdapter.Item> withDefault(List<DanmakuSourceAdapter.Item> values) {
        List<DanmakuSourceAdapter.Item> result = new ArrayList<>(values.size());
        for (DanmakuSourceAdapter.Item entry : values) {
            result.add(new DanmakuSourceAdapter.Item(entry.source(), entry.count(),
                    !defaultSource.isEmpty() && defaultSource.equals(entry.source())));
        }
        return result;
    }

    private CharSequence getTitle() {
        if (player == null) return title;
        MediaMetadata metadata = player.getMetadata();
        return metadata == null || TextUtils.isEmpty(metadata.title) ? "" : metadata.title;
    }

    private String getEpisode() {
        if (player == null) return episode;
        MediaMetadata metadata = player.getMetadata();
        return metadata == null || TextUtils.isEmpty(metadata.artist) ? "" : metadata.artist.toString().trim();
    }

    private String getUrl() {
        if (player == null) return url;
        return player.getUrl() == null ? "" : player.getUrl();
    }

    private void setKeyword(CharSequence text) {
        if (text == null) text = "";
        binding.keyword.setText(text);
        binding.keyword.setSelection(text.length());
    }

    private String getKeyword() {
        CharSequence text = binding.keyword.getText();
        return text == null ? "" : text.toString().trim();
    }

    private void showProgress() {
        binding.keyword.setEnabled(false);
        binding.source.setVisibility(GONE);
        binding.recycler.setVisibility(GONE);
        binding.progress.setVisibility(VISIBLE);
    }

    private void showResults(boolean empty) {
        showResults(empty, true);
    }

    private void showResults(boolean empty, boolean focus) {
        binding.keyword.setEnabled(true);
        binding.progress.setVisibility(GONE);
        binding.source.setVisibility(empty ? GONE : VISIBLE);
        binding.recycler.setVisibility(empty ? GONE : VISIBLE);
        if (!empty && focus) binding.source.requestFocus();
    }

    private void search() {
        showProgress();
        adapter.clear();
        Util.hideKeyboard(binding.keyword);
        // Collect every yaozhi-mpv source (all site extractors, extcomment nodes and fallback
        // nodes) plus the catalogue endpoints and 360kan — streaming: every source runs as an
        // independent task and its results are appended as soon as they arrive, so a slow or
        // failing API can neither delay the others nor abort the search.
        DanmakuApi.searchAllStreaming(getKeyword(), getEpisode(), getUrl(), getTitle().toString(), new DanmakuStreamListener() {
            @Override
            public void onPartial(List<Danmaku> items) {
                // 注意：不能直接写 onPartial(...) —— 匿名类自己的同名方法会遮蔽外部方法，
                // 变成自我递归（5.5.28 的 StackOverflowError 就是这么来的）。
                if (binding != null) onSearchPartial(items);
            }

            @Override
            public void onComplete(boolean found, Exception error) {
                if (binding != null) onSearchComplete(found, error);
            }
        });
    }

    @Override
    public void setDanmakuApi(String url) {
        DanmakuSetting.putApiUrl(url);
        if (!getKeyword().isEmpty() && !TextUtils.isEmpty(DanmakuSetting.getEffectiveApiUrl())) search();
    }

    /**
     * 流式搜索：一个（或一组）来源的结果刚到达就并入分组并刷新来源条与列表，
     * 不等其它 API；后续到达的来源继续追加。
     */
    private void onSearchPartial(List<Danmaku> items) {
        if (items == null || items.isEmpty()) return;
        boolean first = groups.isEmpty();
        boolean touchedCurrent = false;
        for (Danmaku item : items) {
            if (item == null || item.isEmpty()) continue;
            groups.computeIfAbsent(item.getSource(), ignored -> new ArrayList<>()).add(item);
            if (item.getSource().equals(currentSource)) touchedCurrent = true;
        }
        String show = getTitle().toString();
        rebuildSources(show);
        if (first || currentSource.isEmpty()) currentSource = pickInitialSource(show);
        computeDefault();
        sourceAdapter.setItems(withDefault(sources), currentSource);
        if (first || touchedCurrent) showSource(currentSource);
        showResults(false, first);
    }

    /** 流式搜索收尾：全部来源结束。一个结果都没有时才提示空/错误。 */
    private void onSearchComplete(boolean found, Exception error) {
        boolean empty = groups.isEmpty();
        showResults(empty, true);
        if (empty) {
            Notify.show(error != null && !TextUtils.isEmpty(error.getMessage())
                    ? error.getMessage() : ResUtil.getString(R.string.error_empty));
        }
    }

    /** Recomputes the source chips and the per-source auto-match marks from the current groups. */
    private void rebuildSources(String show) {
        List<DanmakuSourceAdapter.Item> list = new ArrayList<>();
        for (Map.Entry<String, List<Danmaku>> entry : groups.entrySet()) {
            for (Danmaku item : entry.getValue()) item.setSelected(false);
            Danmaku match = DanmakuApi.matchEpisode(entry.getValue(), getKeyword(), getEpisode(), show);
            if (match != null) match.setSelected(true);
            list.add(new DanmakuSourceAdapter.Item(entry.getKey(), entry.getValue().size(), false));
        }
        sources = list;
    }

    /** The source to show first: the auto-matched one, else the first group that answered. */
    private String pickInitialSource(String show) {
        List<Danmaku> all = new ArrayList<>();
        for (List<Danmaku> items : groups.values()) all.addAll(items);
        Danmaku selected = DanmakuApi.matchEpisode(all, getKeyword(), getEpisode(), show);
        if (selected != null && groups.containsKey(selected.getSource())) return selected.getSource();
        for (DanmakuSourceAdapter.Item entry : sources) return entry.source();
        return "";
    }

    private void onSuccess(List<Danmaku> items) {
        groups.clear();
        for (Danmaku item : items) groups.computeIfAbsent(item.getSource(), ignored -> new ArrayList<>()).add(item);
        String show = getTitle().toString();
        Danmaku selected = DanmakuApi.matchEpisode(items, getKeyword(), getEpisode(), show);
        String selectedSource = selected == null ? "" : selected.getSource();
        List<DanmakuSourceAdapter.Item> list = new ArrayList<>();
        for (Map.Entry<String, List<Danmaku>> entry : groups.entrySet()) {
            Danmaku match = DanmakuApi.matchEpisode(entry.getValue(), getKeyword(), getEpisode(), show);
            if (match != null) match.setSelected(true);
            list.add(new DanmakuSourceAdapter.Item(entry.getKey(), entry.getValue().size(), false));
        }
        sources = list;
        currentSource = selectedSource;
        computeDefault();
        sourceAdapter.setItems(withDefault(sources), selectedSource);
        showSource(selectedSource);
        showResults(items.isEmpty());
        if (items.isEmpty()) Notify.show(R.string.error_empty);
    }

    private void showSource(String source) {
        currentSource = source;
        adapter.clear();
        List<Danmaku> items = groups.get(source);
        if (items != null) adapter.addAll(items);
        adapter.setDefaultSource(defaultSource);
    }

    /**
     * 按修正后的集数重新标记各来源匹配到的条目：长按某条弹幕后，它应立即成为本剧当前集数的
     * 参照（列表里被标记的那一条），而不是等到下一次搜索才生效。
     */
    private void refreshSelection() {
        String show = getTitle().toString();
        for (List<Danmaku> items : groups.values()) {
            for (Danmaku item : items) item.setSelected(false);
            Danmaku match = DanmakuApi.matchEpisode(items, getKeyword(), getEpisode(), show);
            if (match != null) match.setSelected(true);
        }
        adapter.notifyDataSetChanged();
    }

    private void onError(Exception e) {
        showResults(true);
        Notify.show(TextUtils.isEmpty(e.getMessage()) ? ResUtil.getString(R.string.error_empty) : e.getMessage());
    }

    /** 「输入链接关联」: runs the url chain on a pasted playback page and binds it to this media. */
    private void onLink(View view) {
        EditText input = new EditText(requireContext());
        input.setHint(R.string.danmaku_link_hint);
        input.setSingleLine(true);
        input.setText(getKeyword());
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.danmaku_link_associate)
                .setView(input)
                .setNegativeButton(R.string.dialog_negative, null)
                .setPositiveButton(R.string.dialog_positive, (dialog, which) -> associate(input.getText().toString().trim()))
                .show();
    }

    private void associate(String url) {
        if (TextUtils.isEmpty(url)) return;
        showProgress();
        adapter.clear();
        Util.hideKeyboard(binding.keyword);
        DanmakuApi.associateByUrl(url, getTitle().toString(), getEpisode(), this::onSuccess, this::onError);
    }

    @Override
    public void onDestroyView() {
        binding = null;
        DanmakuApi.cancel();
        super.onDestroyView();
    }
}
