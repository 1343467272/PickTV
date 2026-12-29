package com.fongmi.android.tv.ui.activity;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.text.format.Formatter;
import android.view.View;
import android.widget.EditText;

import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.databinding.ActivitySettingPlayerBinding;
import com.fongmi.android.tv.impl.BufferListener;
import com.fongmi.android.tv.impl.SpeedListener;
import com.fongmi.android.tv.impl.UaListener;
import com.fongmi.android.tv.player.DetailCache;
import com.fongmi.android.tv.player.PreloadCache;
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
import com.fongmi.android.tv.ui.base.BaseActivity;
import com.fongmi.android.tv.ui.dialog.BufferDialog;
import com.fongmi.android.tv.ui.dialog.SpeedDialog;
import com.fongmi.android.tv.ui.dialog.UaDialog;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.ResUtil;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.text.DecimalFormat;

public class SettingPlayerActivity extends BaseActivity implements UaListener, BufferListener, SpeedListener {

    private ActivitySettingPlayerBinding mBinding;
    private DecimalFormat format;
    private String[] caption;
    private String[] render;
    private String[] scale;

    public static void start(Activity activity) {
        activity.startActivity(new Intent(activity, SettingPlayerActivity.class));
    }

    private String getSwitch(boolean value) {
        return getString(value ? R.string.setting_on : R.string.setting_off);
    }

    @Override
    protected ViewBinding getBinding() {
        return mBinding = ActivitySettingPlayerBinding.inflate(getLayoutInflater());
    }

    @Override
    protected void initView(Bundle savedInstanceState) {
        setVisible();
        format = new DecimalFormat("0.#");
        mBinding.render.requestFocus();
        mBinding.uaText.setText(Setting.getUa());
        mBinding.aacText.setText(getSwitch(PlayerSetting.isPreferAAC()));
        mBinding.tunnelText.setText(getSwitch(PlayerSetting.isTunnel()));
        mBinding.adblockText.setText(getSwitch(Setting.isAdblock()));
        mBinding.speedText.setText(format.format(PlayerSetting.getSpeed()));
        mBinding.bufferText.setText(String.valueOf(PlayerSetting.getBuffer()));
        mBinding.backgroundText.setText(getSwitch(PlayerSetting.isBackgroundOn()));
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
        mBinding.scaleText.setText((scale = ResUtil.getStringArray(R.array.select_scale))[PlayerSetting.getScale()]);
        mBinding.renderText.setText((render = ResUtil.getStringArray(R.array.select_render))[PlayerSetting.getRender()]);
        mBinding.captionText.setText((caption = ResUtil.getStringArray(R.array.select_caption))[PlayerSetting.isCaption() ? 1 : 0]);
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
        mBinding.scale.setOnClickListener(this::setScale);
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

    private void setVisible() {
        if (PlayerSetting.getBackground() == 2) PlayerSetting.putBackground(1);
        mBinding.caption.setVisibility(PlayerSetting.hasCaption() ? View.VISIBLE : View.GONE);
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

    private void setScale(View view) {
        int index = (PlayerSetting.getScale() + 1) % scale.length;
        mBinding.scaleText.setText(scale[index]);
        PlayerSetting.putScale(index);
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

    private void setAdblock(View view) {
        Setting.putAdblock(!Setting.isAdblock());
        mBinding.adblockText.setText(getSwitch(Setting.isAdblock()));
    }

    private boolean onCaption(View view) {
        if (PlayerSetting.isCaption()) startActivity(new Intent(Settings.ACTION_CAPTIONING_SETTINGS));
        return PlayerSetting.isCaption();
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
        int index = WindowsFetchSetting.nextProfileIndex();
        WindowsFetchSetting.putProfileIndex(index);
        mBinding.windowsFetchProfileText.setText(ResUtil.getStringArray(R.array.select_windows_fetch_profile)[index]);
    }

    /**
     * Transcode-only overrides the quality tier: the host re-encodes without any picture processing.
     * The tier row is dimmed and no longer focusable while it is on, and the chosen tier is kept for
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
        mBinding.windowsFetchProfile.setFocusable(!overridden);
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
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setText(WindowsFetchSetting.getHost());
        input.setHint(R.string.windows_fetch_host_hint);
        new MaterialAlertDialogBuilder(this)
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
        Notify.show(R.string.preload_cache_cleared);
        refreshPreloadSize();
    }

    private void refreshPreloadSize() {
        mBinding.clearPreloadText.setText(Formatter.formatFileSize(this, PreloadCache.get().getSizeBytes()));
    }

    /** TV 交互：点击循环切换选项，和倍速/渲染等一致。 */
    private void onPreloadProgress(View view) {
        int[] values = {50, 60, 70, 80, 90, 95};
        int index = (indexOf(values, PreloadSetting.getProgressPercent()) + 1) % values.length;
        PreloadSetting.putProgressPercent(values[index]);
        mBinding.preloadProgressText.setText(values[index] + "%");
    }

    private void onPreloadCachePercent(View view) {
        int[] values = {5, 10, 15, 20, 30, 50};
        int index = (indexOf(values, PreloadSetting.getCachePercent()) + 1) % values.length;
        PreloadSetting.putCachePercent(values[index]);
        mBinding.preloadCachePercentText.setText(values[index] + "%");
    }

    private int indexOf(int[] values, int value) {
        for (int i = 0; i < values.length; i++) if (values[i] == value) return i;
        return values.length / 2;
    }

    private void onBackground(View view) {
        PlayerSetting.putBackground(PlayerSetting.isBackgroundOn() ? 0 : 1);
        mBinding.backgroundText.setText(getSwitch(PlayerSetting.isBackgroundOn()));
    }
}
