package com.fongmi.android.tv.ui.dialog;

import android.content.Intent;
import android.net.Uri;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.media3.common.MediaMetadata;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.DanmakuApi;
import com.fongmi.android.tv.bean.Danmaku;
import com.fongmi.android.tv.databinding.DialogDanmakuBinding;
import com.fongmi.android.tv.player.PlayerManager;
import com.fongmi.android.tv.setting.DanmakuSetting;
import com.fongmi.android.tv.ui.adapter.DanmakuAdapter;
import com.fongmi.android.tv.ui.custom.SpaceItemDecoration;
import com.fongmi.android.tv.utils.FileChooser;
import com.fongmi.android.tv.utils.FileUtil;
import com.fongmi.android.tv.utils.Notify;

public final class DanmakuDialog extends BaseBottomSheetDialog implements DanmakuAdapter.OnClickListener {

    private final DanmakuAdapter adapter;
    private DialogDanmakuBinding binding;
    private PlayerManager player;
    private String offlineId;
    /** Guard for {@code setChecked} inside {@link #refreshAutoLoad()}, so it is not a user toggle. */
    private boolean updatingAutoLoad;

    public DanmakuDialog() {
        this.adapter = new DanmakuAdapter(this);
    }

    public static DanmakuDialog create() {
        return new DanmakuDialog();
    }

    public DanmakuDialog player(PlayerManager player) {
        this.player = player;
        return this;
    }

    /** The download being played, so a manual search can replace its offline danmaku sidecar. */
    public DanmakuDialog offlineId(String offlineId) {
        this.offlineId = offlineId;
        return this;
    }

    public void show(FragmentActivity activity) {
        for (Fragment f : activity.getSupportFragmentManager().getFragments()) if (f instanceof DanmakuDialog) return;
        show(activity.getSupportFragmentManager(), null);
    }

    @Override
    protected ViewBinding getBinding(@NonNull LayoutInflater inflater, @Nullable ViewGroup container) {
        return binding = DialogDanmakuBinding.inflate(inflater, container, false);
    }

    @Override
    protected void initView() {
        binding.recycler.setItemAnimator(null);
        binding.recycler.setHasFixedSize(true);
        binding.recycler.setAdapter(adapter.addAll(player.getDanmakus()));
        binding.recycler.addItemDecoration(new SpaceItemDecoration(1, 16));
        binding.recycler.post(() -> binding.recycler.scrollToPosition(adapter.getSelected()));
        binding.recycler.setVisibility(adapter.getItemCount() == 0 ? View.GONE : View.VISIBLE);
        binding.search.setVisibility(player.getMetadata() == null || DanmakuSetting.getEffectiveApiUrl().isEmpty() ? View.GONE : View.VISIBLE);
        binding.save.setVisibility(DanmakuApi.isLocal(player.getUrl()) ? View.VISIBLE : View.GONE);
        bindAutoLoad();
    }

    /**
     * 「自动加载弹幕」过去只有一个全局开关，为一部剧关掉就等于所有剧都关掉。这一行把开关落到当前
     * 这部剧上：状态按剧记忆（换集仍然有效），长按恢复跟随全局。拿不到片名时（例如本地文件没有
     * 任何剧集信息）整行隐藏，因为记不住是哪一部剧。
     */
    private void bindAutoLoad() {
        String show = getShow();
        binding.autoLoad.setVisibility(show.isEmpty() ? View.GONE : View.VISIBLE);
        if (show.isEmpty()) return;
        binding.autoLoad.setOnLongClickListener(view -> {
            DanmakuApi.clearAutoLoadOverride(show);
            refreshAutoLoad();
            Notify.show(R.string.danmaku_auto_load_show_reset);
            return true;
        });
        binding.autoLoadSwitch.setOnCheckedChangeListener((button, checked) -> {
            if (updatingAutoLoad) return;
            DanmakuApi.setAutoLoadOverride(show, checked);
            refreshAutoLoad();
            Notify.show(checked ? R.string.danmaku_auto_load_show_enabled : R.string.danmaku_auto_load_show_disabled);
            if (checked) autoSearchNow(show);
        });
        refreshAutoLoad();
    }

    /** Repaints the row: switch = the effective value, label = 跟随全局 / 本剧已开启 / 本剧已关闭. */
    private void refreshAutoLoad() {
        String show = getShow();
        if (show.isEmpty()) return;
        boolean enabled = DanmakuApi.isAutoLoadEnabled(show);
        updatingAutoLoad = true;
        binding.autoLoadSwitch.setChecked(enabled);
        updatingAutoLoad = false;
        if (!DanmakuApi.hasAutoLoadOverride(show)) binding.autoLoadText.setText(R.string.danmaku_auto_load_show_follow);
        else binding.autoLoadText.setText(enabled ? R.string.danmaku_auto_load_show_on : R.string.danmaku_auto_load_show_off);
    }

    /** 刚打开本剧开关且还没有弹幕时立刻补一次自动搜索，免得要等下次播放才生效。 */
    private void autoSearchNow(String show) {
        if (player == null || player.isReleased()) return;
        if (player.getDanmakus() != null && !player.getDanmakus().isEmpty()) return;
        String url = player.getUrl();
        if (TextUtils.isEmpty(url)) return;
        MediaMetadata metadata = player.getMetadata();
        String episode = metadata == null || TextUtils.isEmpty(metadata.artist) ? "" : metadata.artist.toString().trim();
        DanmakuApi.search(show, episode, url, danmaku -> {
            if (!player.isReleased()) player.setDanmaku(danmaku);
        });
        dismiss();
    }

    /** 当前播放的影视剧名（history key / 弹幕记忆用的就是它）。 */
    private String getShow() {
        if (player == null || player.isReleased()) return "";
        MediaMetadata metadata = player.getMetadata();
        return metadata == null || TextUtils.isEmpty(metadata.title) ? "" : metadata.title.toString().trim();
    }

    @Override
    protected void initEvent() {
        binding.search.setOnClickListener(this::onSearch);
        binding.choose.setOnClickListener(this::onChoose);
        binding.setting.setOnClickListener(this::onSetting);
        binding.save.setOnClickListener(this::onSave);
    }

    private void onSearch(View view) {
        DanmakuSearchDialog.create().player(player).offlineId(offlineId).show(getActivity());
        dismiss();
    }

    private void onChoose(View view) {
        FileChooser.from(launcher).show(new String[]{"text/*"});
        player.pause();
    }

    private void onSetting(View view) {
        DanmakuSettingDialog.create().player(player).show(getActivity());
        dismiss();
    }

    private void onSave(View view) {
        Danmaku item = player.getSelectedDanmaku();
        if (item == null) {
            Notify.show(R.string.danmaku_save_local_failed);
            dismiss();
            return;
        }
        DanmakuApi.saveLocal(item, player.getUrl(),
                file -> Notify.show(file == null ? R.string.danmaku_save_local_failed : R.string.danmaku_save_local_done),
                error -> Notify.show(R.string.danmaku_save_local_failed));
        dismiss();
    }

    @Override
    public void onItemClick(Danmaku item) {
        player.toggleDanmaku(item);
        dismiss();
    }

    /**
     * The list here only holds the sources already loaded for this media (a local XML has no
     * catalogue identity), so a long press has nothing to remember; use the search dialog instead.
     */
    @Override
    public void onItemLongClick(Danmaku item) {
    }

    private final ActivityResultLauncher<Intent> launcher = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> FileChooser.getUri(result, this::setDanmaku));

    private void setDanmaku(Uri uri) {
        if (!isAdded()) return;
        player.setDanmaku(Danmaku.from(FileUtil.getDisplayName(uri), uri.toString()));
        dismiss();
    }
}