package com.fongmi.android.tv.ui.fragment;

import android.content.Intent;
import android.provider.Settings;
import android.text.InputType;
import android.text.format.Formatter;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.media3.datasource.cache.SimpleCache;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.databinding.FragmentSettingPlayerBinding;
import com.fongmi.android.tv.impl.BufferListener;
import com.fongmi.android.tv.impl.SpeedListener;
import com.fongmi.android.tv.impl.UaListener;
import com.fongmi.android.tv.player.DetailCache;
import com.fongmi.android.tv.player.PreloadCache;
import com.fongmi.android.tv.player.exo.MediaSourceFactory;
import com.fongmi.android.tv.server.Server;
import com.fongmi.android.tv.setting.DecodeSetting;
import com.fongmi.android.tv.setting.PlayerSetting;
import com.fongmi.android.tv.setting.VideoSetting;
import com.fongmi.android.tv.setting.WindowsFetchSetting;
import com.fongmi.android.tv.setting.SpiderProxySetting;
import com.fongmi.android.tv.setting.ListPreloadSetting;
import com.fongmi.android.tv.setting.PreloadSetting;
import com.fongmi.android.tv.setting.MultiConnSetting;
import com.fongmi.android.tv.setting.StartupSetting;
import com.fongmi.android.tv.setting.Setting;
import com.fongmi.android.tv.ui.base.BaseFragment;
import com.fongmi.android.tv.ui.dialog.BufferDialog;
import com.fongmi.android.tv.ui.dialog.SpeedDialog;
import com.fongmi.android.tv.ui.dialog.UaDialog;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.ResUtil;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.text.DecimalFormat;
import java.util.ArrayList;

public class SettingPlayerFragment extends BaseFragment implements UaListener, BufferListener, SpeedListener {

    private FragmentSettingPlayerBinding mBinding;
    private DecimalFormat format;
    private String[] background;
    private String[] caption;
    private String[] render;
    private String[] scale;

    public static SettingPlayerFragment newInstance() {
        return new SettingPlayerFragment();
    }

    private String getSwitch(boolean value) {
        return getString(value ? R.string.setting_on : R.string.setting_off);
    }

    @Override
    protected ViewBinding getBinding(@NonNull LayoutInflater inflater, @Nullable ViewGroup container) {
        return mBinding = FragmentSettingPlayerBinding.inflate(inflater, container, false);
    }

    @Override
    protected void initView() {
        format = new DecimalFormat("0.#");
        mBinding.uaText.setText(Setting.getUa());
        mBinding.aacText.setText(getSwitch(PlayerSetting.isPreferAAC()));
        mBinding.tunnelText.setText(getSwitch(PlayerSetting.isTunnel()));
        mBinding.adblockText.setText(getSwitch(Setting.isAdblock()));
        mBinding.speedText.setText(format.format(PlayerSetting.getSpeed()));
        mBinding.bufferText.setText(String.valueOf(PlayerSetting.getBuffer()));
        mBinding.audioDecodeText.setText(getSwitch(PlayerSetting.isAudioPrefer()));
        mBinding.videoDecodeText.setText(getSwitch(PlayerSetting.isVideoPrefer()));
        mBinding.dolbyVisionOutputText.setText(ResUtil.getStringArray(R.array.select_dolby_vision_output)[DecodeSetting.getDolbyVisionOutputPolicy()]);
        mBinding.audioPassThroughText.setText(getSwitch(DecodeSetting.isAudioPassThrough()));
        mBinding.videoPresetText.setText(ResUtil.getStringArray(R.array.select_video_preset)[VideoSetting.getDisplayPreset()]);
        mBinding.windowsFetchText.setText(getSwitch(WindowsFetchSetting.isEnabled()));
        mBinding.windowsFetchHostText.setText(WindowsFetchSetting.getHost().isEmpty() ? getString(R.string.windows_fetch_host_empty) : WindowsFetchSetting.getHost());
        mBinding.windowsFetchProfileText.setText(ResUtil.getStringArray(R.array.select_windows_fetch_profile)[WindowsFetchSetting.getProfileIndex()]);
        mBinding.windowsFetchTranscodeOnlyText.setText(getSwitch(WindowsFetchSetting.isTranscodeOnly()));
        updateWindowsFetchProfileState();
        mBinding.spiderProxyText.setText(getSwitch(SpiderProxySetting.isEnabled()));
        Server.get().start();
        mBinding.spiderProxyAddressText.setText(Server.get().getAddress());
        mBinding.caption.setVisibility(PlayerSetting.hasCaption() ? View.VISIBLE : View.GONE);
        mBinding.scaleText.setText((scale = ResUtil.getStringArray(R.array.select_scale))[PlayerSetting.getScale()]);
        mBinding.renderText.setText((render = ResUtil.getStringArray(R.array.select_render))[PlayerSetting.getRender()]);
        mBinding.captionText.setText((caption = ResUtil.getStringArray(R.array.select_caption))[PlayerSetting.isCaption() ? 1 : 0]);
        mBinding.backgroundText.setText((background = ResUtil.getStringArray(R.array.select_background))[PlayerSetting.getBackground()]);
        mBinding.preloadText.setText(getSwitch(PreloadSetting.isEnabled()));
        mBinding.preloadProgressText.setText(PreloadSetting.getProgressPercent() + "%");
        mBinding.preloadCachePercentText.setText(PreloadSetting.getCachePercent() + "%");
        mBinding.startupRaceText.setText(getSwitch(StartupSetting.isEnabled()));
        mBinding.startupLinesText.setText(String.valueOf(StartupSetting.getMaxLines()));
        mBinding.multiConnText.setText(getSwitch(MultiConnSetting.isEnabled()));
        mBinding.multiConnCountText.setText(String.valueOf(MultiConnSetting.getConnections()));
        mBinding.listPreloadText.setText(getSwitch(ListPreloadSetting.isEnabled()));
        mBinding.listPreloadSitesText.setText(String.valueOf(ListPreloadSetting.getSearchSites()));
        mBinding.listPreloadHistoryText.setText(String.valueOf(ListPreloadSetting.getHistoryCount()));
        mBinding.listPreloadContentText.setText(getSwitch(ListPreloadSetting.isContentEnabled()));
        mBinding.listPreloadSecondsText.setText(ListPreloadSetting.getContentSeconds() + "s");
        mBinding.listPreloadAutoClearText.setText(getSwitch(ListPreloadSetting.isAutoClear()));
        refreshPreloadSize();
    }

    @Override
    protected void initEvent() {
        mBinding.ua.setOnClickListener(this::onUa);
        mBinding.aac.setOnClickListener(this::setAAC);
        mBinding.scale.setOnClickListener(this::onScale);
        mBinding.speed.setOnClickListener(this::onSpeed);
        mBinding.buffer.setOnClickListener(this::onBuffer);
        mBinding.render.setOnClickListener(this::setRender);
        mBinding.tunnel.setOnClickListener(this::setTunnel);
        mBinding.caption.setOnClickListener(this::setCaption);
        mBinding.adblock.setOnClickListener(this::setAdblock);
        mBinding.caption.setOnLongClickListener(this::onCaption);
        mBinding.background.setOnClickListener(this::onBackground);
        mBinding.audioDecode.setOnClickListener(this::setAudioDecode);
        mBinding.videoDecode.setOnClickListener(this::setVideoDecode);
        mBinding.dolbyVisionOutput.setOnClickListener(this::setDolbyVisionOutput);
        mBinding.audioPassThrough.setOnClickListener(this::setAudioPassThrough);
        mBinding.videoPreset.setOnClickListener(this::setVideoPreset);
        mBinding.windowsFetch.setOnClickListener(this::setWindowsFetch);
        mBinding.windowsFetchHost.setOnClickListener(this::onWindowsFetchHost);
        mBinding.windowsFetchProfile.setOnClickListener(this::setWindowsFetchProfile);
        mBinding.windowsFetchTranscodeOnly.setOnClickListener(this::setWindowsFetchTranscodeOnly);
        mBinding.spiderProxy.setOnClickListener(this::setSpiderProxy);
        mBinding.preload.setOnClickListener(this::setPreload);
        mBinding.clearPreload.setOnClickListener(this::clearPreload);
        mBinding.preloadProgress.setOnClickListener(this::onPreloadProgress);
        mBinding.preloadCachePercent.setOnClickListener(this::onPreloadCachePercent);
        mBinding.startupRace.setOnClickListener(this::setStartupRace);
        mBinding.startupLines.setOnClickListener(this::onStartupLines);
        mBinding.multiConn.setOnClickListener(this::setMultiConn);
        mBinding.multiConnCount.setOnClickListener(this::onMultiConnCount);
        mBinding.listPreload.setOnClickListener(this::setListPreload);
        mBinding.listPreloadSites.setOnClickListener(this::onListPreloadSites);
        mBinding.listPreloadHistory.setOnClickListener(this::onListPreloadHistory);
        mBinding.listPreloadContent.setOnClickListener(this::setListPreloadContent);
        mBinding.listPreloadSeconds.setOnClickListener(this::onListPreloadSeconds);
        mBinding.listPreloadAutoClear.setOnClickListener(this::setListPreloadAutoClear);
    }

    private void setListPreload(View view) {
        ListPreloadSetting.putEnabled(!ListPreloadSetting.isEnabled());
        mBinding.listPreloadText.setText(getSwitch(ListPreloadSetting.isEnabled()));
    }

    private void onListPreloadSites(View view) {
        int next = ListPreloadSetting.getSearchSites() + 1;
        if (next > ListPreloadSetting.MAX_SEARCH_SITES) next = ListPreloadSetting.MIN_SEARCH_SITES;
        ListPreloadSetting.putSearchSites(next);
        mBinding.listPreloadSitesText.setText(String.valueOf(ListPreloadSetting.getSearchSites()));
    }

    private void onListPreloadHistory(View view) {
        int next = ListPreloadSetting.getHistoryCount() + 1;
        if (next > ListPreloadSetting.MAX_HISTORY_COUNT) next = ListPreloadSetting.MIN_HISTORY_COUNT;
        ListPreloadSetting.putHistoryCount(next);
        mBinding.listPreloadHistoryText.setText(String.valueOf(ListPreloadSetting.getHistoryCount()));
    }

    private void setListPreloadContent(View view) {
        ListPreloadSetting.putContentEnabled(!ListPreloadSetting.isContentEnabled());
        mBinding.listPreloadContentText.setText(getSwitch(ListPreloadSetting.isContentEnabled()));
    }

    private void onListPreloadSeconds(View view) {
        int next = ListPreloadSetting.getContentSeconds() + 10;
        if (next > ListPreloadSetting.MAX_CONTENT_SECONDS) next = ListPreloadSetting.MIN_CONTENT_SECONDS;
        ListPreloadSetting.putContentSeconds(next);
        mBinding.listPreloadSecondsText.setText(ListPreloadSetting.getContentSeconds() + "s");
    }

    private void setListPreloadAutoClear(View view) {
        ListPreloadSetting.putAutoClear(!ListPreloadSetting.isAutoClear());
        mBinding.listPreloadAutoClearText.setText(getSwitch(ListPreloadSetting.isAutoClear()));
    }

    private void setStartupRace(View view) {
        StartupSetting.putEnabled(!StartupSetting.isEnabled());
        mBinding.startupRaceText.setText(getSwitch(StartupSetting.isEnabled()));
    }

    private void onStartupLines(View view) {
        int next = StartupSetting.getMaxLines() + 1;
        if (next > StartupSetting.MAX_MAX_LINES) next = StartupSetting.MIN_MAX_LINES;
        StartupSetting.putMaxLines(next);
        mBinding.startupLinesText.setText(String.valueOf(StartupSetting.getMaxLines()));
    }

    private void setMultiConn(View view) {
        MultiConnSetting.putEnabled(!MultiConnSetting.isEnabled());
        mBinding.multiConnText.setText(getSwitch(MultiConnSetting.isEnabled()));
    }

    private void onMultiConnCount(View view) {
        int next = MultiConnSetting.getConnections() + 1;
        if (next > MultiConnSetting.MAX_CONNECTIONS) next = MultiConnSetting.MIN_CONNECTIONS;
        MultiConnSetting.putConnections(next);
        mBinding.multiConnCountText.setText(String.valueOf(MultiConnSetting.getConnections()));
    }

    private void onUa(View view) {
        UaDialog.show(this);
    }

    @Override
    public void setUa(String ua) {
        mBinding.uaText.setText(ua);
        Setting.putUa(ua);
    }

    private void setAAC(View view) {
        PlayerSetting.putPreferAAC(!PlayerSetting.isPreferAAC());
        mBinding.aacText.setText(getSwitch(PlayerSetting.isPreferAAC()));
    }

    private void onScale(View view) {
        new MaterialAlertDialogBuilder(requireActivity()).setTitle(R.string.player_scale).setNegativeButton(R.string.dialog_negative, null).setSingleChoiceItems(scale, PlayerSetting.getScale(), (dialog, which) -> {
            mBinding.scaleText.setText(scale[which]);
            PlayerSetting.putScale(which);
            dialog.dismiss();
        }).show();
    }

    private void onSpeed(View view) {
        SpeedDialog.show(this);
    }

    @Override
    public void setSpeed(float speed) {
        mBinding.speedText.setText(format.format(speed));
        PlayerSetting.putSpeed(speed);
    }

    private void onBuffer(View view) {
        BufferDialog.show(this);
    }

    @Override
    public void setBuffer(int times) {
        mBinding.bufferText.setText(String.valueOf(times));
        PlayerSetting.putBuffer(times);
    }

    private void setRender(View view) {
        if (PlayerSetting.isTunnel() && PlayerSetting.getRender() == 0) setTunnel(view);
        int index = (PlayerSetting.getRender() + 1) % render.length;
        mBinding.renderText.setText(render[index]);
        PlayerSetting.putRender(index);
    }

    private void setTunnel(View view) {
        PlayerSetting.putTunnel(!PlayerSetting.isTunnel());
        mBinding.tunnelText.setText(getSwitch(PlayerSetting.isTunnel()));
        if (PlayerSetting.isTunnel() && PlayerSetting.getRender() == 1) setRender(view);
    }

    private void setCaption(View view) {
        PlayerSetting.putCaption(!PlayerSetting.isCaption());
        mBinding.captionText.setText(caption[PlayerSetting.isCaption() ? 1 : 0]);
    }

    private boolean onCaption(View view) {
        if (PlayerSetting.isCaption()) startActivity(new Intent(Settings.ACTION_CAPTIONING_SETTINGS));
        return PlayerSetting.isCaption();
    }

    private void setAdblock(View view) {
        Setting.putAdblock(!Setting.isAdblock());
        mBinding.adblockText.setText(getSwitch(Setting.isAdblock()));
    }

    private void onBackground(View view) {
        new MaterialAlertDialogBuilder(requireActivity()).setTitle(R.string.player_background).setNegativeButton(R.string.dialog_negative, null).setSingleChoiceItems(background, PlayerSetting.getBackground(), (dialog, which) -> {
            mBinding.backgroundText.setText(background[which]);
            PlayerSetting.putBackground(which);
            dialog.dismiss();
        }).show();
    }

    private void setAudioDecode(View view) {
        PlayerSetting.putAudioPrefer(!PlayerSetting.isAudioPrefer());
        mBinding.audioDecodeText.setText(getSwitch(PlayerSetting.isAudioPrefer()));
    }

    private void setVideoDecode(View view) {
        PlayerSetting.putVideoPrefer(!PlayerSetting.isVideoPrefer());
        mBinding.videoDecodeText.setText(getSwitch(PlayerSetting.isVideoPrefer()));
    }

    private void setDolbyVisionOutput(View view) {
        int mode = DecodeSetting.cycleDolbyVisionOutputPolicy(DecodeSetting.getDolbyVisionOutputPolicy());
        DecodeSetting.putDolbyVisionOutputPolicy(mode);
        mBinding.dolbyVisionOutputText.setText(ResUtil.getStringArray(R.array.select_dolby_vision_output)[mode]);
    }

    private void setAudioPassThrough(View view) {
        DecodeSetting.putAudioPassThrough(!DecodeSetting.isAudioPassThrough());
        mBinding.audioPassThroughText.setText(getSwitch(DecodeSetting.isAudioPassThrough()));
    }

    private void setVideoPreset(View view) {
        int preset = VideoSetting.cyclePreset(VideoSetting.getDisplayPreset());
        VideoSetting.putPreset(preset);
        mBinding.videoPresetText.setText(ResUtil.getStringArray(R.array.select_video_preset)[preset]);
    }

    private void setWindowsFetch(View view) {
        WindowsFetchSetting.putEnabled(!WindowsFetchSetting.isEnabled());
        mBinding.windowsFetchText.setText(getSwitch(WindowsFetchSetting.isEnabled()));
        if (WindowsFetchSetting.isEnabled() && WindowsFetchSetting.getHost().isEmpty()) onWindowsFetchHost(view);
    }

    private void setWindowsFetchProfile(View view) {
        String[] labels = ResUtil.getStringArray(R.array.select_windows_fetch_profile);
        new MaterialAlertDialogBuilder(requireActivity())
                .setTitle(R.string.player_windows_fetch_profile)
                .setNegativeButton(R.string.dialog_negative, null)
                .setSingleChoiceItems(labels, WindowsFetchSetting.getProfileIndex(), (dialog, which) -> {
                    WindowsFetchSetting.putProfileIndex(which);
                    mBinding.windowsFetchProfileText.setText(labels[WindowsFetchSetting.getProfileIndex()]);
                    dialog.dismiss();
                })
                .show();
    }

    /**
     * Transcode-only overrides the quality tier: the host re-encodes without any picture processing.
     * The tier row is dimmed and no longer clickable while it is on, and the chosen tier is kept for
     * when the switch is turned back off.
     */
    private void setWindowsFetchTranscodeOnly(View view) {
        WindowsFetchSetting.putTranscodeOnly(!WindowsFetchSetting.isTranscodeOnly());
        mBinding.windowsFetchTranscodeOnlyText.setText(getSwitch(WindowsFetchSetting.isTranscodeOnly()));
        updateWindowsFetchProfileState();
    }

    private void updateWindowsFetchProfileState() {
        boolean overridden = WindowsFetchSetting.isTranscodeOnly();
        mBinding.windowsFetchProfile.setAlpha(overridden ? 0.38f : 1f);
        mBinding.windowsFetchProfile.setClickable(!overridden);
    }

    /** 把本机 dex 蜘蛛以 /spider 协议暴露给局域网内的电脑；默认关闭。 */
    private void setSpiderProxy(View view) {
        SpiderProxySetting.putEnabled(!SpiderProxySetting.isEnabled());
        mBinding.spiderProxyText.setText(getSwitch(SpiderProxySetting.isEnabled()));
        if (SpiderProxySetting.isEnabled()) Notify.show(R.string.player_spider_proxy_tip);
    }

    /** Host:port of the LAN transcode service; entered by hand because the phone cannot know it. */
    private void onWindowsFetchHost(View view) {
        EditText input = new EditText(requireContext());
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setText(WindowsFetchSetting.getHost());
        input.setHint(R.string.windows_fetch_host_hint);
        new MaterialAlertDialogBuilder(requireActivity())
                .setTitle(R.string.player_windows_fetch_host)
                .setView(input)
                .setPositiveButton(R.string.dialog_positive, (dialog, which) -> {
                    WindowsFetchSetting.putHost(input.getText().toString());
                    mBinding.windowsFetchHostText.setText(WindowsFetchSetting.getHost().isEmpty() ? getString(R.string.windows_fetch_host_empty) : WindowsFetchSetting.getHost());
                })
                .setNegativeButton(R.string.dialog_negative, null)
                .show();
    }

    private void setPreload(View view) {
        PreloadSetting.putEnabled(!PreloadSetting.isEnabled());
        mBinding.preloadText.setText(getSwitch(PreloadSetting.isEnabled()));
    }

    private void clearPreload(View view) {
        PreloadCache.get().clear();
        DetailCache.clear();
        clearMediaCache();
        Notify.show(R.string.preload_cache_cleared);
        refreshPreloadSize();
    }

    private void clearMediaCache() {
        try {
            SimpleCache cache = MediaSourceFactory.getCache();
            for (String key : new ArrayList<>(cache.getKeys())) cache.removeResource(key);
        } catch (Throwable e) {
            Log.w("PickTVPreload", "clear media cache failed: " + e.getMessage(), e);
        }
    }

    private void refreshPreloadSize() {
        long resolution = PreloadCache.get().getSizeBytes();
        long media = 0;
        try {
            media = MediaSourceFactory.getCache().getCacheSpace();
        } catch (Throwable ignored) {
        }
        Log.i("PickTVPreload", "settings sizes media=" + media + " resolution=" + resolution);
        mBinding.clearPreloadText.setText(Formatter.formatFileSize(requireContext(), media) + " (解析 " + Formatter.formatFileSize(requireContext(), resolution) + ")");
    }

    private void onPreloadProgress(View view) {
        int[] values = {50, 60, 70, 80, 90, 95};
        String[] labels = {"50%", "60%", "70%", "80%", "90%", "95%"};
        new MaterialAlertDialogBuilder(requireActivity()).setTitle(R.string.player_preload_progress).setNegativeButton(R.string.dialog_negative, null).setSingleChoiceItems(labels, indexOf(values, PreloadSetting.getProgressPercent()), (dialog, which) -> {
            mBinding.preloadProgressText.setText(labels[which]);
            PreloadSetting.putProgressPercent(values[which]);
            dialog.dismiss();
        }).show();
    }

    private void onPreloadCachePercent(View view) {
        int[] values = {5, 10, 15, 20, 30, 50};
        String[] labels = {"5%", "10%", "15%", "20%", "30%", "50%"};
        new MaterialAlertDialogBuilder(requireActivity()).setTitle(R.string.player_preload_cache_percent).setNegativeButton(R.string.dialog_negative, null).setSingleChoiceItems(labels, indexOf(values, PreloadSetting.getCachePercent()), (dialog, which) -> {
            mBinding.preloadCachePercentText.setText(labels[which]);
            PreloadSetting.putCachePercent(values[which]);
            dialog.dismiss();
        }).show();
    }

    private int indexOf(int[] values, int value) {
        for (int i = 0; i < values.length; i++) if (values[i] == value) return i;
        return values.length / 2;
    }

    @Override
    public void onHiddenChanged(boolean hidden) {
        if (!hidden) initView();
    }
}
