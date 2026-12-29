package com.fongmi.android.tv.ui.activity;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.TextUtils;
import android.text.style.ClickableSpan;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.RelativeLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.FragmentActivity;
import androidx.leanback.widget.OnChildViewHolderSelectedListener;
import androidx.lifecycle.Observer;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.C;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.ui.PlayerView;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewbinding.ViewBinding;

import com.bumptech.glide.request.transition.Transition;
import com.fongmi.android.tv.App;
import com.fongmi.android.tv.Constant;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.DanmakuApi;
import com.fongmi.android.tv.api.SiteApi;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Danmaku;
import com.fongmi.android.tv.bean.Episode;
import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.bean.Keep;
import com.fongmi.android.tv.bean.Parse;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.bean.Sub;
import com.fongmi.android.tv.bean.Track;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.databinding.ActivityVideoBinding;
import com.fongmi.android.tv.db.AppDatabase;
import com.fongmi.android.tv.event.RefreshEvent;
import com.fongmi.android.tv.impl.CustomTarget;
import com.fongmi.android.tv.model.SiteReorderGate;
import com.fongmi.android.tv.model.SiteStreamProbe;
import com.fongmi.android.tv.model.SiteViewModel;
import com.fongmi.android.tv.player.ListPreloader;
import com.fongmi.android.tv.player.MediaPrecache;
import com.fongmi.android.tv.player.NextEpisodePreloader;
import com.fongmi.android.tv.player.PlayerHelper;
import com.fongmi.android.tv.player.PlaybackLog;
import com.fongmi.android.tv.player.PlayerManager;
import com.fongmi.android.tv.player.PreloadCache;
import com.fongmi.android.tv.player.StartupRace;
import com.fongmi.android.tv.player.DetailPreloader;
import com.fongmi.android.tv.player.StartupTrace;
import com.fongmi.android.tv.player.WindowsFetchClient;
import com.fongmi.android.tv.service.PlaybackService;
import com.fongmi.android.tv.setting.DanmakuSetting;
import com.fongmi.android.tv.setting.PlayerSetting;
import com.fongmi.android.tv.setting.PreloadPolicy;
import com.fongmi.android.tv.setting.PreloadSetting;
import com.fongmi.android.tv.setting.WindowsFetchSetting;
import com.fongmi.android.tv.setting.Setting;
import com.fongmi.android.tv.sync.ServerSync;
import com.fongmi.android.tv.ui.adapter.ArrayAdapter;
import com.fongmi.android.tv.ui.adapter.EpisodeAdapter;
import com.fongmi.android.tv.ui.adapter.FlagAdapter;
import com.fongmi.android.tv.ui.adapter.ParseAdapter;
import com.fongmi.android.tv.ui.adapter.PartAdapter;
import com.fongmi.android.tv.ui.adapter.QualityAdapter;
import com.fongmi.android.tv.ui.adapter.QuickAdapter;
import com.fongmi.android.tv.ui.custom.CustomKeyDownVod;
import com.fongmi.android.tv.ui.custom.CustomMovement;
import com.fongmi.android.tv.ui.custom.CustomSeekView;
import com.fongmi.android.tv.ui.dialog.ContentDialog;
import com.fongmi.android.tv.ui.dialog.DanmakuDialog;
import com.fongmi.android.tv.ui.dialog.SubtitleSettingDialog;
import com.fongmi.android.tv.ui.dialog.TitleDialog;
import com.fongmi.android.tv.ui.dialog.TrackDialog;
import com.fongmi.android.tv.ui.dialog.WatchPartyDialog;
import com.fongmi.android.tv.utils.Clock;
import com.fongmi.android.tv.utils.FileChooser;
import com.fongmi.android.tv.utils.ImgUtil;
import com.fongmi.android.tv.utils.KeyUtil;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.PartUtil;
import com.fongmi.android.tv.utils.ResUtil;
import com.fongmi.android.tv.utils.Sniffer;
import com.fongmi.android.tv.utils.Task;
import com.fongmi.android.tv.utils.Traffic;
import com.fongmi.android.tv.utils.Util;
import com.fongmi.android.tv.watchparty.WatchPartyModels;
import com.fongmi.android.tv.watchparty.WatchPartyManager;
import com.fongmi.android.tv.watchparty.WatchPartyMediaResolver;
import com.github.bassaer.library.MDColor;

import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

public class VideoActivity extends PlaybackActivity implements CustomKeyDownVod.Listener, TrackDialog.Listener, ArrayAdapter.OnClickListener, FlagAdapter.OnClickListener, EpisodeAdapter.OnClickListener, QualityAdapter.OnClickListener, QuickAdapter.OnClickListener, ParseAdapter.OnClickListener, Clock.Callback {

    private ActivityVideoBinding mBinding;
    private ViewGroup.LayoutParams mFrameParams;
    private Observer<Result> mObserveDetail;
    private Observer<Result> mObservePlayer;
    private Observer<Result> mObserveSearch;

    /** Receives a detail-screen preload that is still resolving, or falls back to a normal resolve. */
    private final DetailPreloader.Sink detailSink = new DetailPreloader.Sink() {
        @Override
        public void onPreloaded(Result result) {
            StartupTrace.resolved("detail", result.shouldUseParse());
            mViewModel.playerContentCached(result);
        }

        @Override
        public void onUnavailable() {
            resolvePlayer(getKey(), getFlag(), getEpisode());
        }
    };
    private EpisodeAdapter mEpisodeAdapter;
    private QualityAdapter mQualityAdapter;
    private ArrayAdapter mArrayAdapter;
    private ParseAdapter mParseAdapter;
    private QuickAdapter mQuickAdapter;
    private FlagAdapter mFlagAdapter;
    private PartAdapter mPartAdapter;
    private CustomKeyDownVod mKeyDown;
    /** Accumulated media-key seek, applied once the key stops repeating. */
    private long pendingSeekMs;
    private static final long MEDIA_SEEK_SETTLE_MS = 350;
    private SiteViewModel mViewModel;
    private List<String> mBroken;
    private History mHistory;
    /**
     * The credits check already fired for this pass: it must not repeat on every tick, and it
     * re-arms by itself as soon as playback runs before the mark again, so it never leaks into the
     * next episode however that episode was entered.
     */
    private boolean endingFired;
    private boolean fullscreen;
    private boolean initAuto;
    private boolean autoMode;
    private boolean useParse;
    private boolean mediaPrecacheStarted;
    private Runnable mR1;
    private Runnable mR2;
    private Runnable mR3;
    private Runnable mR4;
    private Clock mClock;
    private View mFocus1;
    private View mFocus2;
    private boolean partySwitching;
    private boolean partyIdleCleared;
    private String partyTarget = "";
    private String partySourceLoadingTarget = "";
    private String partySourceAttempt = "";
    private final WatchPartyMediaResolver partyMediaResolver = new WatchPartyMediaResolver();
    /** Anti-jump policy: a bounded reorder after the alternatives settle, never after a remote key press. */
    private final SiteReorderGate mQuickReorderGate = new SiteReorderGate(SystemClock::elapsedRealtime, SiteReorderGate.DEFAULT_QUIET_MS, SiteReorderGate.DEFAULT_INTERVAL_MS, SiteReorderGate.DEFAULT_MAX_REORDERS);
    private final Runnable mQuickReorderTask = this::reorderQuickSites;
    private Observer<SiteViewModel.SearchState> mObserveSearchState;

    public static void push(FragmentActivity activity, String text) {
        if (FileChooser.isValid(activity, Uri.parse(text))) file(activity, FileChooser.getPathFromUri(Uri.parse(text)));
        else start(activity, Sniffer.getUrl(text));
    }

    public static void file(FragmentActivity activity, String path) {
        if (TextUtils.isEmpty(path)) return;
        String name = new File(path).getName();
        start(activity, SiteApi.PUSH, "file://" + path, name);
    }

    public static void cast(Activity activity, History history) {
        start(activity, history.getSiteKey(), history.getVodId(), history.getVodName(), history.getVodPic(), null, false, true);
    }

    public static void collect(Activity activity, String key, String id, String name, String pic) {
        start(activity, key, id, name, pic, null, true, false);
    }

    public static void start(Activity activity, String url) {
        start(activity, SiteApi.PUSH, url, url);
    }

    public static void start(Activity activity, String key, String id, String name) {
        start(activity, key, id, name, null);
    }

    public static void start(Activity activity, String key, String id, String name, String pic) {
        start(activity, key, id, name, pic, null);
    }

    public static void start(Activity activity, String key, String id, String name, String pic, String mark) {
        start(activity, key, id, name, pic, mark, false, false);
    }

    public static void start(Activity activity, String key, String id, String name, String pic, String mark, boolean collect, boolean cast) {
        if (TextUtils.isEmpty(key) || TextUtils.isEmpty(id)) {
            Notify.show("历史记录缺少片源信息，请重新同步");
            return;
        }
        Intent intent = new Intent(activity, VideoActivity.class);
        intent.putExtra("collect", collect);
        intent.putExtra("cast", cast);
        intent.putExtra("mark", mark);
        intent.putExtra("name", name);
        intent.putExtra("pic", pic);
        intent.putExtra("key", key);
        intent.putExtra("id", id);
        DetailPreloader.preloadAtTap(key, id);
        activity.startActivity(intent);
    }

    private boolean isCast() {
        return getIntent().getBooleanExtra("cast", false);
    }

    private String getName() {
        return Objects.toString(getIntent().getStringExtra("name"), "");
    }

    private String getPic() {
        return Objects.toString(getIntent().getStringExtra("pic"), "");
    }

    private String getMark() {
        return Objects.toString(getIntent().getStringExtra("mark"), "");
    }

    private String getKey() {
        return Objects.toString(getIntent().getStringExtra("key"), "");
    }

    private String getId() {
        return Objects.toString(getIntent().getStringExtra("id"), "");
    }

    private String getHistoryKey() {
        return getKey().concat(AppDatabase.SYMBOL).concat(getId()).concat(AppDatabase.SYMBOL) + VodConfig.getCid();
    }

    private Site getSite() {
        return VodConfig.get().getSite(getKey());
    }

    private Flag getFlag() {
        return mFlagAdapter.getActivated();
    }

    private Episode getEpisode() {
        return mEpisodeAdapter.getActivated();
    }

    /** Opens the offline-cache chooser for the current show. */
    private void onOffline() {
        Flag flag = getFlag();
        if (player() == null || player().isEmpty() || flag == null) return;
        com.fongmi.android.tv.offline.OfflineCacheRequest request = new com.fongmi.android.tv.offline.OfflineCacheRequest();
        request.title = mHistory == null ? "" : mHistory.getVodName();
        request.pic = mHistory == null ? "" : mHistory.getVodPic();
        request.siteKey = getKey();
        request.flag = flag.getFlag();
        com.fongmi.android.tv.offline.OfflineItem offlineItem = com.fongmi.android.tv.offline.OfflineIntents.item(getIntent());
        request.vodId = offlineItem != null ? offlineItem.getVodId() : getId();
        for (Episode episode : flag.getEpisodes()) {
            request.episodes.add(new com.fongmi.android.tv.offline.OfflineEpisode(episode.getName(), episode.getUrl(), episode.getNumber()));
        }
        Episode current = getEpisode();
        if (current == null) current = new Episode();
        com.fongmi.android.tv.bean.Danmaku selected = player().getSelectedDanmaku();
        request.currentDanmakuPath = selected == null ? null : selected.getUrl();
        request.current = com.fongmi.android.tv.offline.OfflineEnqueuer.buildCurrent(player(), request.title, request.pic, request.siteKey, request.flag,
                current.getName(), current.getNumber(), current.getUrl(), request.currentDanmakuPath);
        com.fongmi.android.tv.ui.dialog.OfflineCacheDialog.create().request(request).show(this);
    }

    private int getScale() {
        return mHistory != null && mHistory.getScale() != -1 ? mHistory.getScale() : PlayerSetting.getScale();
    }

    private boolean isReplay() {
        return Setting.getReset() == 1;
    }

    private boolean isFromCollect() {
        return getIntent().getBooleanExtra("collect", false);
    }

    @Override
    protected ViewBinding getBinding() {
        return mBinding = ActivityVideoBinding.inflate(getLayoutInflater());
    }

    @Override
    protected PlaybackService.NavigationCallback getNavigationCallback() {
        return mNavigationCallback;
    }

    @Override
    protected PlayerView getExoView() {
        return mBinding.exo;
    }

    @Override
    protected CustomSeekView getSeekView() {
        return mBinding.control.seek;
    }

    @Override
    protected void onServiceConnected() {
        player().setDanmakuController(mBinding.exo.getDanmakuController());
        int richId = getResources().getIdentifier("richDanmaku", "id", getPackageName());
        if (richId != 0) player().setRichDanmakuView(findViewById(richId));
        player().applyOutputSettings();
        checkId();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        String oldId = getId();
        super.onNewIntent(intent);
        if (showPartyInvite(intent)) return;
        String id = Objects.toString(intent.getStringExtra("id"), "");
        if (TextUtils.isEmpty(id) || id.equals(oldId)) return;
        setIntent(intent);
        getIntent().putExtras(intent);
        saveHistory();
        checkId();
    }

    @Override
    protected void initView(Bundle savedInstanceState) {
        super.initView(savedInstanceState);
        mFrameParams = mBinding.video.getLayoutParams();
        mClock = Clock.create(mBinding.widget.clock);
        mKeyDown = CustomKeyDownVod.create(this);
        mObserveDetail = this::setDetail;
        mObservePlayer = this::setPlayer;
        mObserveSearch = this::setSearch;
        mObserveSearchState = state -> {
            if (state == SiteViewModel.SearchState.HAS_RESULTS) scheduleQuickReorder();
        };
        mBroken = new ArrayList<>();
        mR1 = this::hideControl;
        mR2 = this::updateFocus;
        mR3 = this::setTraffic;
        mR4 = this::showEmpty;
        setRecyclerView();
        setVideoView();
        setViewModel();
        checkCast();
        showPartyInvite(getIntent());
    }

    @Override
    @SuppressLint("ClickableViewAccessibility")
    protected void initEvent() {
        mBinding.keep.setOnClickListener(view -> onKeep());
        mBinding.video.setOnClickListener(view -> onVideo());
        mBinding.change1.setOnClickListener(view -> onChange());
        mBinding.content.setOnClickListener(view -> onContent());
        mBinding.control.action.text.setOnClickListener(this::onTrack);
        mBinding.control.action.audio.setOnClickListener(this::onTrack);
        mBinding.control.action.video.setOnClickListener(this::onTrack);
        mBinding.control.action.speed.setUpListener(this::onSpeedAdd);
        mBinding.control.action.speed.setDownListener(this::onSpeedSub);
        mBinding.control.action.ending.setUpListener(this::onEndingAdd);
        mBinding.control.action.ending.setDownListener(this::onEndingSub);
        mBinding.control.action.opening.setUpListener(this::onOpeningAdd);
        mBinding.control.action.opening.setDownListener(this::onOpeningSub);
        mBinding.control.action.text.setUpListener(this::onSubtitleClick);
        mBinding.control.action.text.setDownListener(this::onSubtitleClick);
        mBinding.control.action.next.setOnClickListener(view -> checkNext());
        mBinding.control.action.prev.setOnClickListener(view -> checkPrev());
        mBinding.control.action.scale.setOnClickListener(view -> onScale());
        mBinding.control.action.speed.setOnClickListener(view -> onSpeed());
        mBinding.control.action.reset.setOnClickListener(view -> onReset());
        mBinding.control.action.title.setOnClickListener(view -> onTitle());
        mBinding.control.action.player.setOnClickListener(view -> onChoose());
        mBinding.control.action.party.setOnClickListener(view -> onParty());
        mBinding.control.action.decode.setOnClickListener(view -> onDecode());
        mBinding.control.action.ending.setOnClickListener(view -> onEnding());
        mBinding.control.action.repeat.setOnClickListener(view -> onRepeat());
        mBinding.control.action.change2.setOnClickListener(view -> onChange());
        mBinding.control.action.offline.setOnClickListener(view -> onOffline());
        mBinding.control.action.danmaku.setOnClickListener(view -> onDanmaku());
        mBinding.control.action.opening.setOnClickListener(view -> onOpening());
        mBinding.control.action.speed.setOnLongClickListener(view -> onSpeedLong());
        mBinding.control.action.reset.setOnLongClickListener(view -> onResetToggle());
        mBinding.control.action.ending.setOnLongClickListener(view -> onEndingReset());
        mBinding.control.action.opening.setOnLongClickListener(view -> onOpeningReset());
        mBinding.video.setOnTouchListener((view, event) -> mKeyDown.onTouchEvent(event));
        mBinding.flag.addOnChildViewHolderSelectedListener(new OnChildViewHolderSelectedListener() {
            @Override
            public void onChildViewHolderSelected(@NonNull RecyclerView parent, @Nullable RecyclerView.ViewHolder child, int position, int subposition) {
                if (mFlagAdapter.getItemCount() > 0) onItemClick(mFlagAdapter.get(position));
            }
        });
        mBinding.episode.addOnChildViewHolderSelectedListener(new OnChildViewHolderSelectedListener() {
            @Override
            public void onChildViewHolderSelected(@NonNull RecyclerView parent, @Nullable RecyclerView.ViewHolder child, int position, int subposition) {
                if (child != null && mBinding.video != mFocus1) mFocus1 = child.itemView;
            }
        });
        mBinding.array.addOnChildViewHolderSelectedListener(new OnChildViewHolderSelectedListener() {
            @Override
            public void onChildViewHolderSelected(@NonNull RecyclerView parent, @Nullable RecyclerView.ViewHolder child, int position, int subposition) {
                if (mEpisodeAdapter.getItemCount() > 20 && position > 1) mBinding.episode.setSelectedPosition((position - 2) * 20);
            }
        });
    }

    private void setRecyclerView() {
        mBinding.flag.setHorizontalSpacing(ResUtil.dp2px(8));
        mBinding.flag.setRowHeight(ViewGroup.LayoutParams.WRAP_CONTENT);
        mBinding.flag.setAdapter(mFlagAdapter = new FlagAdapter(this));
        mBinding.episode.setHorizontalSpacing(ResUtil.dp2px(8));
        mBinding.episode.setRowHeight(ViewGroup.LayoutParams.WRAP_CONTENT);
        mBinding.episode.setAdapter(mEpisodeAdapter = new EpisodeAdapter(this));
        mBinding.quality.setHorizontalSpacing(ResUtil.dp2px(8));
        mBinding.quality.setRowHeight(ViewGroup.LayoutParams.WRAP_CONTENT);
        mBinding.quality.setAdapter(mQualityAdapter = new QualityAdapter(this));
        mBinding.array.setHorizontalSpacing(ResUtil.dp2px(8));
        mBinding.array.setRowHeight(ViewGroup.LayoutParams.WRAP_CONTENT);
        mBinding.array.setAdapter(mArrayAdapter = new ArrayAdapter(this));
        mBinding.part.setHorizontalSpacing(ResUtil.dp2px(8));
        mBinding.part.setRowHeight(ViewGroup.LayoutParams.WRAP_CONTENT);
        mBinding.part.setAdapter(mPartAdapter = new PartAdapter(item -> initSearch(item, false)));
        mBinding.quick.setHorizontalSpacing(ResUtil.dp2px(8));
        mBinding.quick.setRowHeight(ViewGroup.LayoutParams.WRAP_CONTENT);
        mBinding.quick.setAdapter(mQuickAdapter = new QuickAdapter(this));
        // A remote key on the 站源 list freezes it so focus cannot land on a card that just moved.
        mBinding.quick.setOnKeyListener((view, keyCode, event) -> {
            if (event.getAction() == KeyEvent.ACTION_DOWN) freezeQuickReorder();
            return false;
        });
        mBinding.control.parse.setHorizontalSpacing(ResUtil.dp2px(8));
        mBinding.control.parse.setRowHeight(ViewGroup.LayoutParams.WRAP_CONTENT);
        mBinding.control.parse.setAdapter(mParseAdapter = new ParseAdapter(this));
        mParseAdapter.addAll(VodConfig.get().getParses());
    }

    private void setVideoView() {
        mBinding.control.action.danmaku.setVisibility(DanmakuSetting.isLoad() ? View.VISIBLE : View.GONE);
        mBinding.control.action.reset.setText(ResUtil.getStringArray(R.array.select_reset)[Setting.getReset()]);
    }

    private void setDecode() {
        mBinding.control.action.decode.setText(player().getDecodeText());
    }

    private void setScale(int scale) {
        mHistory.setScale(scale);
        mBinding.exo.setResizeMode(scale);
        mBinding.control.action.scale.setText(ResUtil.getStringArray(R.array.select_scale)[scale]);
    }

    private void setViewModel() {
        mViewModel = new ViewModelProvider(this).get(SiteViewModel.class);
        mViewModel.getResult().observeForever(mObserveDetail);
        mViewModel.getPlayer().observeForever(mObservePlayer);
        mViewModel.getSearch().observeForever(mObserveSearch);
        mViewModel.getSearchState().observeForever(mObserveSearchState);
    }

    private void checkCast() {
        if (isCast() && !isFullscreen()) enterFullscreen();
        else mBinding.progressLayout.showProgress();
    }

    private void checkId() {
        com.fongmi.android.tv.offline.OfflineItem offline = com.fongmi.android.tv.offline.OfflineIntents.item(getIntent());
        if (offline != null) {
            playOffline(offline);
            return;
        }
        if (getId().startsWith("push://")) getIntent().putExtra("key", SiteApi.PUSH).putExtra("id", getId().substring(7));
        if (getId().isEmpty() || getId().startsWith("msearch:")) setEmpty(false);
        else getDetail();
    }

    /** Plays a downloaded episode straight from the cache, wiring up the full episode list first. */
    private void playOffline(com.fongmi.android.tv.offline.OfflineItem item) {
        mBinding.progressLayout.showProgress();
        mBinding.name.setText(item.getTitle());
        com.fongmi.android.tv.utils.Task.execute(() -> {
            com.fongmi.android.tv.offline.OfflineBuild build = buildOfflineFlag(item);
            Flag flag = build.flag;
            App.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                // Resume must read the row normal playback wrote under the real site/show id, not the
                // synthetic offline:<downloadId> key the player was launched with.
                loadOfflineHistory(item, build.vodId);
                mBinding.progressLayout.showContent();
                mFlagAdapter.addAll(java.util.Collections.singletonList(flag));
                mFlagAdapter.setSelected(flag);
                setEpisodeAdapter(flag.getEpisodes());
                Episode current = null;
                String target = com.fongmi.android.tv.offline.OfflineIntents.episodeUrl(item);
                for (Episode episode : flag.getEpisodes()) {
                    if (target.equals(episode.getUrl())) {
                        current = episode;
                        break;
                    }
                }
                if (current == null && !flag.getEpisodes().isEmpty()) current = flag.getEpisodes().get(0);
                if (current != null) flag.toggle(true, current);
                // Adopt the real show id/key without clobbering the loaded episode label: the
                // resume check in applyEpisode needs it to tell a different episode apart.
                com.fongmi.android.tv.offline.OfflineHistory.adopt(mHistory, item, build.vodId);
                getPlayer(flag, current);
            });
        });
    }

    /** Restores the resume position for an offline item from its real history row. */
    private void loadOfflineHistory(com.fongmi.android.tv.offline.OfflineItem item, String vodId) {
        String realKey = com.fongmi.android.tv.offline.OfflineHistory.key(item, vodId);
        // Resuming the same show keeps in-session progress; a different item (or a service rebind
        // after the key changed) falls back to the synthetic key the player was launched with.
        String targetKey = realKey.isEmpty() ? getHistoryKey() : realKey;
        if (mHistory != null && targetKey.equals(mHistory.getKey())) return;
        mHistory = com.fongmi.android.tv.offline.OfflineHistory.load(item, vodId, getHistoryKey());
        mHistory.setVodName(item.getTitle());
    }

    /**
     * Builds the episode list for an offline item: the show's complete list when the site is
     * reachable (so other episodes can be chosen or cached), cached episodes marked to play from
     * disk, plus any cached episode the site no longer lists. Falls back to cached episodes only
     * when offline.
     */
    private com.fongmi.android.tv.offline.OfflineBuild buildOfflineFlag(com.fongmi.android.tv.offline.OfflineItem item) {
        // A download can outlive the config it came from; recover its site so the full episode
        // list (and therefore "cache more episodes") stays reachable.
        com.fongmi.android.tv.offline.OfflineSourceResolver.ensure(item.getSite());
        String key = com.fongmi.android.tv.offline.OfflineGroup.key(item);
        java.util.Map<String, com.fongmi.android.tv.offline.OfflineItem> cached = new java.util.HashMap<>();
        for (com.fongmi.android.tv.offline.OfflineDownload download : com.fongmi.android.tv.offline.OfflineDownloader.get().list()) {
            com.fongmi.android.tv.offline.OfflineItem it = download.getItem();
            if (com.fongmi.android.tv.offline.OfflineGroup.key(it).equals(key)) cached.put(it.getEpisodeUrl(), it);
        }
        String vodId = item.getVodId();
        if (vodId.isEmpty()) vodId = searchVodId(item);
        Flag source = vodId.isEmpty() ? null : fetchOfflineFlag(item, vodId);
        if (source == null || source.getEpisodes().isEmpty()) {
            java.util.List<Episode> episodes = new java.util.ArrayList<>();
            for (com.fongmi.android.tv.offline.OfflineItem it : cached.values()) {
                episodes.add(Episode.create(it.getEpisode().isEmpty() ? it.getDisplayName() : it.getEpisode(), com.fongmi.android.tv.offline.OfflineIntents.episodeUrl(it)));
            }
            episodes.sort(java.util.Comparator.comparingInt(Episode::getNumber));
            Flag fallback = new Flag(com.fongmi.android.tv.offline.OfflineIntents.FLAG);
            fallback.getEpisodes().addAll(episodes);
            return new com.fongmi.android.tv.offline.OfflineBuild(fallback, vodId);
        }
        Flag flag = new Flag(source.getFlag());
        for (Episode episode : source.getEpisodes()) {
            com.fongmi.android.tv.offline.OfflineItem offline = cached.get(episode.getUrl());
            flag.getEpisodes().add(Episode.create(episode.getName(), offline != null
                    ? com.fongmi.android.tv.offline.OfflineIntents.episodeUrl(offline) : episode.getUrl()));
        }
        for (com.fongmi.android.tv.offline.OfflineItem it : cached.values()) {
            boolean present = false;
            for (Episode episode : flag.getEpisodes()) {
                if (episode.getUrl().equals(com.fongmi.android.tv.offline.OfflineIntents.episodeUrl(it))) {
                    present = true;
                    break;
                }
            }
            if (!present) flag.getEpisodes().add(Episode.create(it.getEpisode().isEmpty() ? it.getDisplayName() : it.getEpisode(), com.fongmi.android.tv.offline.OfflineIntents.episodeUrl(it)));
        }
        return new com.fongmi.android.tv.offline.OfflineBuild(flag, vodId);
    }

    /** The show's episode list from the site, or null when offline / unavailable. */
    private Flag fetchOfflineFlag(com.fongmi.android.tv.offline.OfflineItem item, String vodId) {
        try {
            com.fongmi.android.tv.bean.Result result = com.fongmi.android.tv.api.SiteApi.detailContent(item.getSite(), vodId);
            if (result == null) return null;
            com.fongmi.android.tv.bean.Vod vod = result.getVod();
            if (vod == null || vod.getFlags().isEmpty()) return null;
            for (Flag flag : vod.getFlags()) {
                if (flag.getFlag().equals(item.getFlag())) return flag;
            }
            return vod.getFlags().get(0);
        } catch (Throwable e) {
            return null;
        }
    }

    /** Best-effort show-id lookup for downloads cached before the id was stored. */
    private String searchVodId(com.fongmi.android.tv.offline.OfflineItem item) {
        if (item.getTitle().isEmpty()) return "";
        try {
            com.fongmi.android.tv.bean.Site site = com.fongmi.android.tv.api.config.VodConfig.get().getSite(item.getSite());
            if (site == null || site.isEmpty()) return "";
            com.fongmi.android.tv.bean.Result result = com.fongmi.android.tv.api.SiteApi.searchContent(site, item.getTitle(), true, "1");
            for (com.fongmi.android.tv.bean.Vod vod : result.getList()) {
                if (vod.getName().equals(item.getTitle())) return vod.getId();
            }
            for (com.fongmi.android.tv.bean.Vod vod : result.getList()) {
                if (vod.getName().contains(item.getTitle()) || item.getTitle().contains(vod.getName())) return vod.getId();
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private void getDetail() {
        mViewModel.detailContent(getKey(), getId());
    }

    private void getDetail(Vod item) {
        getIntent().putExtra("key", item.getSiteKey());
        getIntent().putExtra("pic", item.getPic());
        getIntent().putExtra("id", item.getId());
        mBinding.scroll.scrollTo(0, 0);
        mClock.setCallback(null);
        updateNavigationKey();
        player().reset();
        player().stop();
        saveHistory();
        getDetail();
    }

    private void setDetail(Result result) {
        if (result.getList().isEmpty()) setEmpty(result.hasMsg());
        else setDetail(result.getVod());
        Notify.show(result.getMsg());
    }

    private void setEmpty(boolean finish) {
        if (isFromCollect() || finish) {
            finish();
        } else if (getName().isEmpty()) {
            showEmpty();
        } else {
            mBinding.name.setText(getName());
            App.post(mR4, 10000);
            checkSearch(false);
        }
    }

    private void showEmpty() {
        mBinding.progressLayout.showEmpty();
    }

    private void setDetail(Vod item) {
        item.checkPic(getPic());
        item.checkName(getName());
        mBinding.progressLayout.showContent();
        mBinding.name.setText(item.getName());
        mFlagAdapter.addAll(item.getFlags());
        mBinding.video.requestFocus();
        App.removeCallbacks(mR4);
        checkHistory(item);
        seedPartyMediaTarget();
        if (!applyPendingPartyMedia(true)) checkFlag(item);
        checkKeepImg();
        setText(item);
        updateKeep();
    }

    private void setText(Vod item) {
        mBinding.content.setTag(item.getContent());
        setText(mBinding.year, R.string.detail_year, item.getYear());
        setText(mBinding.area, R.string.detail_area, item.getArea());
        setText(mBinding.type, R.string.detail_type, item.getTypeName());
        setText(mBinding.site, R.string.detail_site, getSite().getName());
        setText(mBinding.director, R.string.detail_director, item.getDirector());
        setText(mBinding.actor, R.string.detail_actor, item.getActor());
        setText(mBinding.remark, 0, item.getRemarks());
    }

    private void setText(TextView view, int resId, String text) {
        if (TextUtils.isEmpty(text) && !TextUtils.isEmpty(view.getText())) return;
        view.setText(Sniffer.buildClickable(resId > 0 ? getString(resId, text) : text, this::clickableSpan), TextView.BufferType.SPANNABLE);
        view.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
        view.setLinkTextColor(MDColor.YELLOW_500);
        CustomMovement.bind(view);
    }

    private ClickableSpan clickableSpan(Result result) {
        return new ClickableSpan() {
            @Override
            public void onClick(@NonNull View view) {
                VodActivity.start(getActivity(), getKey(), result);
                setRedirect(true);
            }
        };
    }

    private void getPlayer(Flag flag, Episode episode) {
        StartupTrace.begin(getKey(), flag.getFlag(), episode == null ? "" : episode.getName());
        com.fongmi.android.tv.offline.OfflineItem offline = episode == null ? null
                : com.fongmi.android.tv.offline.OfflineIntents.resolve(episode.getUrl());
        if (offline != null) {
            WindowsFetchClient.setExpectedEpisode("");
            playOfflineEpisode(episode, offline);
            return;
        }
        MediaPrecache.cancel();
        StartupRace.cancel();
        // Leaving a list screen keeps that Activity alive (only onStop), so a list preload may
        // still be pulling media through the same local proxy; stop it before playback starts.
        ListPreloader.cancel();
        mediaPrecacheStarted = false;
        mBinding.widget.title.setText(getString(R.string.detail_title, mBinding.name.getText(), episode.getName()));
        // Prefer the preloaded snapshot when available; the spider round trip is what preloading
        // saves, and it is skipped entirely on a hit. The entry is consumed so a possibly stale
        // signed URL is never replayed — a refresh re-resolves instead.
        String cacheKey = PreloadCache.key(getKey(), flag.getFlag(), episode.getUrl());
        // Tells the Windows client which episode this playback is, so it can adopt a session the host
        // pre-transcoded for it — the re-resolved stream URL alone would not match.
        WindowsFetchClient.setExpectedEpisode(WindowsFetchSetting.isConfigured() ? cacheKey : "");
        Result cached = PreloadCache.get().get(cacheKey);
        if (cached != null) {
            PreloadCache.get().remove(cacheKey);
            StartupTrace.resolved("cache", cached.shouldUseParse());
            mViewModel.playerContentCached(cached);
        } else if (DetailPreloader.consume(cacheKey, detailSink)) {
            android.util.Log.i("PickTVStartup", "getPlayer awaits detail preload flag=" + flag.getFlag());
        } else {
            resolvePlayer(getKey(), flag, episode);
        }
        mBinding.widget.title.setSelected(true);
        updateHistory(episode);
        showProgress();
        preloadNext(flag, episode);
    }

    /**
     * Resolves the episode for playback. When parallel-line startup applies, up to
     * {@code StartupSetting.getMaxLines()} lines are resolved at once and the first healthy one
     * starts playing; otherwise the ordinary single-line resolve runs. The winner only decides
     * which CDN serves the episode — the line shown in the UI stays the one the user picked.
     */
    private void resolvePlayer(String key, Flag flag, Episode episode) {
        if (StartupRace.start(key, getSite(), isUseParse(), flag, episode, mFlagAdapter.getItems(), new StartupRace.Callback() {
            @Override
            public void onResult(Flag winner, Result result, long elapsedMs) {
                result.setFlag(flag.getFlag());
                if (result.shouldUseParse() || result.needParse()) {
                    android.util.Log.i("PickTVStartup", "race winner needs parse, fallback selected=" + flag.getFlag());
                    mViewModel.playerContent(key, flag.getFlag(), episode.getUrl());
                    return;
                }
                android.util.Log.i("PickTVStartup", "race play winner=" + winner.getFlag() + " selected=" + flag.getFlag() + " probeMs=" + elapsedMs);
                StartupTrace.resolved("race", result.shouldUseParse());
                mViewModel.playerContentCached(result);
            }

            @Override
            public void onFailure() {
                android.util.Log.i("PickTVStartup", "race fallback to single line=" + flag.getFlag());
                mViewModel.playerContent(key, flag.getFlag(), episode.getUrl());
            }
        })) {
            android.util.Log.i("PickTVStartup", "race active episode=" + episode.getName());
            return;
        }
        mViewModel.playerContent(key, flag.getFlag(), episode.getUrl());
    }

    /** Plays one cached episode without any spider round trip. */
    private void playOfflineEpisode(Episode episode, com.fongmi.android.tv.offline.OfflineItem offline) {
        MediaPrecache.cancel();
        mediaPrecacheStarted = false;
        mBinding.widget.title.setText(getString(R.string.detail_title, mBinding.name.getText(), episode.getName()));
        mBinding.widget.title.setSelected(true);
        com.fongmi.android.tv.offline.OfflineHistory.applyEpisode(mHistory, offline, episode);
        StartupTrace.resolved("offline", false);
        // Neutral key: offline playback must not acquire the source's Node runtime.
        startPlayer(com.fongmi.android.tv.offline.OfflineIntents.FLAG, com.fongmi.android.tv.offline.OfflinePlayback.result(offline), false,
                com.fongmi.android.tv.Constant.TIMEOUT_PLAY, buildMetadata());
    }

    /** Kicks off a background resolve of the following episode while this one plays. */
    private void preloadNext(Flag flag, Episode current) {
        // A GPU-tier host puts a stream that shares nothing with the source on the screen and keeps its
        // encoder busy, so warming the direct URL there is wasted work. 「仅转码」 only re-encodes, so
        // the ordinary preload is kept — and it is what the app falls back to if the host cannot serve.
        if (WindowsFetchSetting.isLocalPreloadSuppressed()) return;
        if (mEpisodeAdapter == null || mEpisodeAdapter.getItemCount() == 0) return;
        Episode next = mEpisodeAdapter.getNext();
        if (next == null || next.isSelected()) return;
        if (com.fongmi.android.tv.offline.OfflineIntents.isOfflineUrl(next.getUrl())) return;
        NextEpisodePreloader.preload(getKey(), flag.getFlag(), current.getUrl(), next.getUrl());
    }

    /** Caches the beginning of the next episode once this one has played far enough. */
    private void maybePrecacheNext(long position, long duration) {
        if (WindowsFetchSetting.isLocalPreloadSuppressed()) return;
        if (mediaPrecacheStarted || duration <= 0) return;
        long opening = mHistory == null ? 0 : mHistory.getOpening();
        long ending = mHistory == null ? 0 : mHistory.getEnding();
        if (!PreloadPolicy.triggerReached(position, duration, opening, ending, PreloadSetting.getProgressPercent())) return;
        mediaPrecacheStarted = true;
        if (mEpisodeAdapter == null || mEpisodeAdapter.getItemCount() == 0) return;
        Episode next = mEpisodeAdapter.getNext();
        if (next == null || next.isSelected()) return;
        if (com.fongmi.android.tv.offline.OfflineIntents.isOfflineUrl(next.getUrl())) return;
        if (isUseParse()) return;
        String nextKey = PreloadCache.key(getKey(), getFlag().getFlag(), next.getUrl());
        Result cached = PreloadCache.get().get(nextKey);
        if (cached == null || cached.needParse()) return;
        String url = cached.getUrl() == null ? null : cached.getUrl().v();
        if (TextUtils.isEmpty(url)) return;
        if (WindowsFetchSetting.isConfigured() && WindowsFetchSetting.isTranscodeOnly()) {
            // 「仅转码」: have the host transcode the next episode ahead of time and reuse that session
            // when the user advances, instead of downloading the direct source onto the phone.
            WindowsFetchClient.preload(nextKey, url, cached.getHeader());
            return;
        }
        MediaPrecache.precache(url, cached.getHeader(), cached.getFormat(), PreloadSetting.getCachePercent(), next.getName(), duration, opening, ending);
    }

    private void setPlayer(Result result) {
        if (isFinishing() || isDestroyed()) return;
        mQualityAdapter.addAll(result);
        setUseParse(result.shouldUseParse());
        StartupTrace.resolved(isUseParse() ? "parse" : "single", isUseParse());
        setQualityVisible(result.getUrl().isMulti());
        result.getUrl().set(mQualityAdapter.getPosition());
        if (result.hasArtwork()) setArtwork(result.getArtwork());
        if (result.hasDesc()) mBinding.content.setTag(result.getDesc());
        if (result.hasPosition()) mHistory.setPosition(result.getPosition());
        mBinding.control.parse.setVisibility(isUseParse() ? View.VISIBLE : View.GONE);
        startPlayer(getHistoryKey(), result, isUseParse(), getSite().getTimeout(), buildMetadata());
        final String danmakuName = mHistory.getVodName();
        final String danmakuEpisode = getEpisode().getName();
        final String danmakuUrl = result.getUrl().v();
        // 起播后延迟发起匹配（auto_load_delay），让视频先完成启动；切集后旧请求自动作废。
        if (DanmakuApi.canAutoLoad(danmakuUrl, danmakuName)) mBinding.getRoot().postDelayed(() -> {
            if (!danmakuEpisode.equals(getEpisode().getName())) return;
            DanmakuApi.search(danmakuName, danmakuEpisode, danmakuUrl, danmaku -> {
                if (DanmakuSetting.isSpiderFirst() && !result.getDanmaku().isEmpty()) player().addDanmaku(danmaku);
                else player().setDanmaku(danmaku);
            });
        }, DanmakuSetting.getAutoLoadDelayMs());
    }

    @Override
    public void onItemClick(Flag item) {
        if (!partySwitching && !allowWatchPartyControl()) return;
        if (mFlagAdapter.getItemCount() == 0 || item.isSelected()) {
            DetailPreloader.preload(getKey(), mFlagAdapter.getItems(), item, mHistory.getVodRemarks(), mHistory.getOpening(), getMark().isEmpty());
            return;
        }
        mFlagAdapter.setSelected(item);
        mBinding.flag.setSelectedPosition(mFlagAdapter.indexOf(item));
        notifyItemChanged(mBinding.flag, mFlagAdapter);
        setEpisodeAdapter(item.getEpisodes());
        setQualityVisible(false);
        // Cloud-drive lines only fill their episode URLs once the line is selected, so this is the
        // first point where a preload has a real link to resolve.
        DetailPreloader.preload(getKey(), mFlagAdapter.getItems(), item, mHistory.getVodRemarks(), mHistory.getOpening(), getMark().isEmpty());
        seamless(item);
    }

    private void setEpisodeAdapter(List<Episode> items) {
        mBinding.episode.setVisibility(items.isEmpty() ? View.GONE : View.VISIBLE);
        mEpisodeAdapter.addAll(items);
        setArrayAdapter(items.size());
        setR2Callback();
    }

    private void seamless(Flag flag) {
        Episode episode = flag.find(mHistory.getVodRemarks(), getMark().isEmpty());
        setQualityVisible(episode != null && episode.isSelected() && mQualityAdapter.getItemCount() > 1);
        if (episode == null || episode.isSelected()) return;
        mHistory.setVodRemarks(episode.getName());
        onItemClick(episode);
    }

    @Override
    public void onItemClick(Episode item) {
        if (!partySwitching && !allowWatchPartyControl()) return;
        if (shouldEnterFullscreen(item)) return;
        mFlagAdapter.toggle(item);
        notifyItemChanged(mBinding.episode, mEpisodeAdapter);
        mBinding.episode.setSelectedPosition(mEpisodeAdapter.getPosition());
        if (isFullscreen()) Notify.show(getString(R.string.play_ready, item.getName()));
        onRefresh();
        if (!partySwitching) App.post(() -> publishWatchPartyMedia("CHANGE_EPISODE"), 500);
    }

    private void setQualityVisible(boolean visible) {
        mBinding.quality.setVisibility(visible ? View.VISIBLE : View.GONE);
        setR2Callback();
    }

    @Override
    public void onItemClick(Result result) {
        startPlayer(getHistoryKey(), result, isUseParse(), getSite().getTimeout(), buildMetadata());
    }

    private void reverseEpisode(boolean scroll) {
        mFlagAdapter.reverse();
        setEpisodeAdapter(getFlag().getEpisodes());
        if (scroll) mBinding.episode.setSelectedPosition(mEpisodeAdapter.getPosition());
    }

    @Override
    public void onItemClick(Parse item) {
        setParse(item);
        onRefresh();
    }

    private void setParse(Parse item) {
        VodConfig.get().setParse(item);
        notifyItemChanged(mBinding.control.parse, mParseAdapter);
    }

    private void setArrayAdapter(int size) {
        List<String> items = new ArrayList<>();
        items.add(getString(R.string.play_reverse));
        items.add(getString(mHistory.getRevPlayText()));
        mBinding.array.setVisibility(size > 1 ? View.VISIBLE : View.GONE);
        if (mHistory.isRevSort()) for (int i = size; i > 0; i -= 20) items.add(i + "-" + Math.max(i - 19, 1));
        else for (int i = 0; i < size; i += 20) items.add((i + 1) + "-" + Math.min(i + 20, size));
        mArrayAdapter.addAll(items);
    }

    private int findFocusDown(int index) {
        List<Integer> orders = Arrays.asList(R.id.flag, R.id.quality, R.id.episode, R.id.array, R.id.part, R.id.quick);
        for (int i = 0; i < orders.size(); i++) if (i > index) if (isVisible(findViewById(orders.get(i)))) return orders.get(i);
        return 0;
    }

    private int findFocusUp(int index) {
        List<Integer> orders = Arrays.asList(R.id.flag, R.id.quality, R.id.episode, R.id.array, R.id.part, R.id.quick);
        for (int i = orders.size() - 1; i >= 0; i--) if (i < index) if (isVisible(findViewById(orders.get(i)))) return orders.get(i);
        return 0;
    }

    private void updateFocus() {
        mPartAdapter.setNextFocusUp(findFocusUp(4));
        mEpisodeAdapter.setNextFocusUp(findFocusUp(2));
        mFlagAdapter.setNextFocusDown(findFocusDown(0));
        mEpisodeAdapter.setNextFocusDown(findFocusDown(2));
        notifyItemChanged(mBinding.episode, mEpisodeAdapter);
        notifyItemChanged(mBinding.part, mPartAdapter);
        notifyItemChanged(mBinding.flag, mFlagAdapter);
    }

    @Override
    public void onRevSort() {
        mHistory.setRevSort(!mHistory.isRevSort());
        reverseEpisode(false);
    }

    @Override
    public void onRevPlay(TextView view) {
        mHistory.setRevPlay(!mHistory.isRevPlay());
        view.setText(mHistory.getRevPlayText());
        Notify.show(mHistory.getRevPlayHint());
    }

    private boolean shouldEnterFullscreen(Episode item) {
        boolean enter = !isFullscreen() && item.isSelected();
        if (enter) enterFullscreen();
        return enter;
    }

    private void enterFullscreen() {
        mFocus1 = getCurrentFocus();
        mBinding.video.requestFocus();
        mBinding.video.setForeground(null);
        mBinding.video.setLayoutParams(new RelativeLayout.LayoutParams(RelativeLayout.LayoutParams.MATCH_PARENT, RelativeLayout.LayoutParams.MATCH_PARENT));
        mBinding.flag.setSelectedPosition(mFlagAdapter.getPosition());
        mKeyDown.setFull(true);
        setFullscreen(true);
        mFocus2 = null;
    }

    private void exitFullscreen() {
        mBinding.video.setForeground(ResUtil.getDrawable(R.drawable.selector_video));
        mBinding.video.setLayoutParams(mFrameParams);
        getFocus1().requestFocus();
        mKeyDown.setFull(false);
        setFullscreen(false);
        mFocus2 = null;
        hideInfo();
    }

    private void onContent() {
        if (mBinding.content.getTag() == null) return;
        ContentDialog.create().content(mBinding.content.getTag().toString()).show(this);
    }

    private void onKeep() {
        Keep keep = Keep.find(getHistoryKey());
        Notify.show(keep != null ? R.string.keep_del : R.string.keep_add);
        if (keep != null) keep.delete();
        else createKeep();
        checkKeepImg();
    }

    private void onVideo() {
        if (!isFullscreen()) enterFullscreen();
    }

    private void onChange() {
        checkSearch(true);
    }

    private void onRepeat() {
        player().setRepeatOne(!player().isRepeatOne());
        mBinding.control.action.repeat.setSelected(player().isRepeatOne());
    }

    @Override
    public void onRepeatModeChanged(int repeatMode) {
        mBinding.control.action.repeat.setSelected(player().isRepeatOne());
    }

    private void checkNext() {
        checkNext(true);
    }

    private void checkNext(boolean notify) {
        if (mHistory.isRevPlay()) onPrev(notify);
        else onNext(notify);
    }

    private void checkPrev() {
        if (mHistory.isRevPlay()) onNext(true);
        else onPrev(true);
    }

    private void onNext(boolean notify) {
        Episode item = mEpisodeAdapter.getNext();
        if (!item.isSelected()) onItemClick(item);
        else if (notify) Notify.show(mHistory.isRevPlay() ? R.string.error_play_prev : R.string.error_play_next);
    }

    private void onPrev(boolean notify) {
        Episode item = mEpisodeAdapter.getPrev();
        if (!item.isSelected()) onItemClick(item);
        else if (notify) Notify.show(mHistory.isRevPlay() ? R.string.error_play_next : R.string.error_play_prev);
    }

    private void onScale() {
        int index = getScale();
        String[] array = ResUtil.getStringArray(R.array.select_scale);
        setScale(index == array.length - 1 ? 0 : ++index);
    }

    private void onSpeed() {
        if (!allowWatchPartyControl()) return;
        mBinding.control.action.speed.setText(player().addSpeed());
        mHistory.setSpeed(player().getSpeed());
    }

    private void onSpeedAdd() {
        if (!allowWatchPartyControl()) return;
        mBinding.control.action.speed.setText(player().addSpeed(0.25f));
        mHistory.setSpeed(player().getSpeed());
    }

    private void onSpeedSub() {
        if (!allowWatchPartyControl()) return;
        mBinding.control.action.speed.setText(player().subSpeed(0.25f));
        mHistory.setSpeed(player().getSpeed());
    }

    private boolean onSpeedLong() {
        if (!allowWatchPartyControl()) return true;
        mBinding.control.action.speed.setText(player().toggleSpeed());
        mHistory.setSpeed(player().getSpeed());
        return true;
    }

    private void onReset() {
        if (isReplay()) onReplay();
        else onRefresh();
    }

    private void onReplay() {
        mHistory.setPosition(C.TIME_UNSET);
        if (player().isEmpty()) onRefresh();
        else player().setMediaItem();
    }

    private void onRefresh() {
        saveHistory();
        player().stop();
        player().clear();
        mClock.setCallback(null);
        if (mFlagAdapter.getItemCount() == 0) return;
        if (mEpisodeAdapter.getItemCount() == 0) return;
        getPlayer(getFlag(), getEpisode());
    }

    private boolean onResetToggle() {
        Setting.putReset(Math.abs(Setting.getReset() - 1));
        mBinding.control.action.reset.setText(ResUtil.getStringArray(R.array.select_reset)[Setting.getReset()]);
        return true;
    }

    private void onOpening() {
        long duration = markDuration();
        long position = player().getPosition();
        if (duration <= 0) {
            Notify.show(R.string.play_op_no_duration);
            return;
        }
        if (position <= 0) {
            Notify.show(R.string.play_op_no_position);
            return;
        }
        long limit = Constant.getOpEdLimit(duration);
        if (position > limit) {
            Notify.show(getString(R.string.play_op_too_late, Util.timeMs(limit)));
            return;
        }
        setOpening(position);
    }

    /** Duration the 片头/片尾 marks are measured against; see the mobile flavour for details. */
    private long markDuration() {
        long duration = player().getDuration();
        if (duration <= 0 && mHistory != null) duration = mHistory.getDuration();
        return Math.max(0, duration);
    }

    private void onOpeningAdd() {
        setOpening(Math.max(0, Math.max(0, mHistory.getOpening()) + 1000));
    }

    private void onOpeningSub() {
        setOpening(Math.max(0, Math.max(0, mHistory.getOpening()) - 1000));
    }

    private boolean onOpeningReset() {
        setOpening(0);
        return true;
    }

    private void setOpening(long opening) {
        mHistory.setOpening(opening);
        mBinding.control.action.opening.setText(opening <= 0 ? getString(R.string.play_op) : Util.timeMs(mHistory.getOpening()));
    }

    private void onEnding() {
        long duration = markDuration();
        long position = player().getPosition();
        if (duration <= 0) {
            Notify.show(R.string.play_ed_no_duration);
            return;
        }
        long remaining = duration - position;
        if (remaining <= 0) {
            Notify.show(R.string.play_ed_no_position);
            return;
        }
        // Any position is allowed: see the mobile flavour for why the tail window is not applied.
        setEnding(remaining);
        Notify.show(getString(R.string.play_ed_marked, Util.timeMs(remaining)));
    }

    private void onEndingAdd() {
        setEnding(Math.max(0, Math.max(0, mHistory.getEnding()) + 1000));
    }

    private void onEndingSub() {
        setEnding(Math.max(0, Math.max(0, mHistory.getEnding()) - 1000));
    }

    private boolean onEndingReset() {
        setEnding(0);
        endingFired = false;
        return true;
    }

    private void setEnding(long ending) {
        mHistory.setEnding(ending);
        mBinding.control.action.ending.setText(ending <= 0 ? getString(R.string.play_ed) : Util.timeMs(mHistory.getEnding()));
    }

    private void onChoose() {
        PlayerHelper.choose(this, player().getUrl(), player().getHeaders(), player().isVod(), player().getPosition(), mBinding.widget.title.getText());
        setRedirect(true);
    }

    private void onParty() {
        WatchPartyDialog.create(getWatchPartyMedia()).show(this);
        hideControl();
    }

    private boolean showPartyInvite(Intent source) {
        String routed = source.getStringExtra(PlaybackActivity.EXTRA_PARTY_INVITE);
        if (!TextUtils.isEmpty(routed)) source.removeExtra(PlaybackActivity.EXTRA_PARTY_INVITE);
        Uri data = TextUtils.isEmpty(routed) ? source.getData() : Uri.parse(routed);
        if (data == null || !"picktv".equalsIgnoreCase(data.getScheme()) || !"party".equalsIgnoreCase(data.getHost())) return false;
        if (source == getIntent()) source.setData(null);
        App.post(() -> WatchPartyDialog.fromInvite(data).show(this), 300);
        return true;
    }

    private void onDecode() {
        mClock.setCallback(null);
        player().toggleDecode();
        setDecode();
    }

    private void onTrack(View view) {
        TrackDialog.create().type(Integer.parseInt(view.getTag().toString())).player(player()).show(this);
        hideControl();
    }

    private void onTitle() {
        TitleDialog.create().player(player()).show(this);
        hideControl();
    }

    private void onDanmaku() {
        // A download played from the offline library carries its sidecar danmaku; passing the item
        // id lets a manual search replace that sidecar so the override survives the next play.
        com.fongmi.android.tv.offline.OfflineItem offline = com.fongmi.android.tv.offline.OfflineIntents.resolve(getEpisode().getUrl());
        DanmakuDialog.create().player(player()).offlineId(offline == null ? null : offline.getId()).show(this);
        hideControl();
    }

    private void onToggle() {
        if (isVisible(mBinding.control.getRoot())) hideControl();
        else showControl(getFocus2());
    }

    private void showProgress() {
        mBinding.progress.getRoot().setVisibility(View.VISIBLE);
        App.post(mR3, 0);
        hideCenter();
        hideError();
    }

    private void hideProgress() {
        mBinding.progress.getRoot().setVisibility(View.GONE);
        App.removeCallbacks(mR3);
        Traffic.reset();
    }

    private void showError(String text) {
        mBinding.widget.error.setVisibility(View.VISIBLE);
        mBinding.widget.text.setText(text);
        hideProgress();
    }

    private void hideError() {
        mBinding.widget.error.setVisibility(View.GONE);
        mBinding.widget.text.setText("");
    }

    private void showInfo() {
        mBinding.widget.top.setVisibility(View.VISIBLE);
        mBinding.widget.center.setVisibility(View.VISIBLE);
        mBinding.widget.duration.setText(player().getDurationTime());
        mBinding.widget.position.setText(player().getPositionTime(0));
    }

    private void hideInfo() {
        mBinding.widget.top.setVisibility(View.GONE);
        mBinding.widget.center.setVisibility(View.GONE);
    }

    private void showControl(View view) {
        mBinding.control.getRoot().setVisibility(View.VISIBLE);
        view.requestFocus();
        setR1Callback();
    }

    private void hideControl() {
        mBinding.control.getRoot().setVisibility(View.GONE);
        App.removeCallbacks(mR1);
    }

    private void hideCenter() {
        mBinding.widget.action.setImageResource(R.drawable.ic_widget_play);
        hideInfo();
    }

    private void setTraffic() {
        Traffic.setSpeed(mBinding.progress.traffic);
        App.post(mR3, 1000);
    }

    private void setR1Callback() {
        App.post(mR1, Constant.INTERVAL_HIDE);
    }

    private void setR2Callback() {
        App.post(mR2, 500);
    }

    private void setArtwork(String url) {
        mHistory.setVodPic(url);
        setArtwork();
    }

    private void setArtwork() {
        ImgUtil.load(this, mHistory.getVodPic(), new CustomTarget<>() {
            @Override
            public void onResourceReady(@NonNull Drawable resource, @Nullable Transition<? super Drawable> transition) {
                mBinding.exo.setDefaultArtwork(resource);
            }

            @Override
            public void onLoadFailed(@Nullable Drawable errorDrawable) {
                mBinding.exo.setDefaultArtwork(errorDrawable);
            }
        });
    }

    private void setPartAdapter() {
        mPartAdapter.addAll(PartUtil.split(mHistory.getVodName()));
        mBinding.part.setVisibility(View.VISIBLE);
        setR2Callback();
    }

    private void checkFlag(Vod item) {
        boolean empty = item.getFlags().isEmpty();
        mBinding.flag.setVisibility(empty ? View.GONE : View.VISIBLE);
        if (empty) {
            startFlow();
        } else {
            onItemClick(mHistory.getFlag());
            if (mHistory.isRevSort()) reverseEpisode(true);
        }
    }

    private void checkHistory(Vod item) {
        mHistory = History.find(getHistoryKey());
        mHistory = mHistory == null ? createHistory(item) : mHistory;
        if (!TextUtils.isEmpty(getMark())) mHistory.setVodRemarks(getMark());
        if (Setting.isIncognito() && mHistory.getKey().equals(getHistoryKey())) mHistory.delete();
        mBinding.control.action.opening.setText(mHistory.getOpening() <= 0 ? getString(R.string.play_op) : Util.timeMs(mHistory.getOpening()));
        mBinding.control.action.ending.setText(mHistory.getEnding() <= 0 ? getString(R.string.play_ed) : Util.timeMs(mHistory.getEnding()));
        mBinding.control.action.speed.setText(player().setSpeed(mHistory.getSpeed()));
        mHistory.setVodName(item.getName());
        setArtwork(item.getPic());
        setScale(getScale());
        setPartAdapter();
    }

    private History createHistory(Vod item) {
        History history = new History();
        history.setKey(getHistoryKey());
        history.setCid(VodConfig.getCid());
        history.setVodName(item.getName());
        history.findEpisode(item.getFlags());
        return history;
    }

    private void saveHistory() {
        saveHistory(false);
    }

    private void saveHistory(boolean exit) {
        if (mHistory != null && mHistory.canSave() && !Setting.isIncognito()) Task.execute(() -> {
            mHistory.merge().save();
            if (exit) RefreshEvent.history();
        });
    }

    private void syncHistory() {
        if (mHistory != null && !Setting.isIncognito()) Task.execute(() -> mHistory.save());
    }

    private void updateHistory(Episode item) {
        mHistory.setPosition(item.matchesName(mHistory.getEpisode()) ? mHistory.getPosition() : C.TIME_UNSET);
        mHistory.setVodFlag(getFlag().getFlag());
        mHistory.setVodRemarks(item.getName());
        mHistory.setEpisodeUrl(item.getUrl());
    }

    private void checkKeepImg() {
        mBinding.keep.setCompoundDrawablesWithIntrinsicBounds(Keep.find(getHistoryKey()) == null ? R.drawable.ic_detail_keep_off : R.drawable.ic_detail_keep_on, 0, 0, 0);
    }

    private void createKeep() {
        Keep keep = new Keep();
        keep.setKey(getHistoryKey());
        keep.setCid(VodConfig.getCid());
        keep.setVodPic(mHistory.getVodPic());
        keep.setVodName(mHistory.getVodName());
        keep.setSiteName(getSite().getName());
        keep.setCreateTime(System.currentTimeMillis());
        keep.save();
    }

    private void updateKeep() {
        Keep keep = Keep.find(getHistoryKey());
        if (keep != null) {
            keep.setVodName(mHistory.getVodName());
            keep.setVodPic(mHistory.getVodPic());
            keep.save();
        }
    }

    private void updateVod(Vod item) {
        boolean id = !item.getId().isEmpty();
        boolean pic = !item.getPic().isEmpty();
        boolean name = !item.getName().isEmpty();
        if (id) getIntent().putExtra("id", item.getId());
        if (id) mHistory.replace(getHistoryKey());
        if (name) mHistory.setVodName(item.getName());
        if (name) mBinding.name.setText(item.getName());
        if (name) mBinding.widget.title.setText(item.getName());
        updateFlag(getFlag(), item.getFlags());
        if (pic) setArtwork(item.getPic());
        if (pic || name) setMetadata();
        if (pic || name) syncHistory();
        if (pic || name) updateKeep();
        if (id) updateNavigationKey();
        if (name) setPartAdapter();
        setText(item);
    }

    private void updateFlag(Flag activated, List<Flag> items) {
        items.forEach(item -> mFlagAdapter.getItems().stream()
                .filter(item::equals).findFirst().ifPresentOrElse(target -> {
                    target.mergeEpisodes(item.getEpisodes(), mHistory.isRevSort());
                    if (target.equals(activated)) setEpisodeAdapter(target.getEpisodes());
                }, () -> mFlagAdapter.add(item)));
    }

    private final PlaybackService.NavigationCallback mNavigationCallback = new PlaybackService.NavigationCallback() {
        @Override
        public void onNext() {
            checkNext();
        }

        @Override
        public void onPrev() {
            checkPrev();
        }

        @Override
        public void onStop() {
            finish();
        }

        @Override
        public void onReplay() {
            VideoActivity.this.onReplay();
        }
    };

    @Override
    protected String getPlaybackKey() {
        // Offline playback uses a neutral player key; ownership checks must match it too.
        return com.fongmi.android.tv.offline.OfflineIntents.isOffline(getIntent())
                ? com.fongmi.android.tv.offline.OfflineIntents.FLAG : getHistoryKey();
    }

    @Override
    protected WatchPartyModels.MediaDescriptor getWatchPartyMedia() {
        if (SiteApi.PUSH.equals(getKey())) return null;
        if (mFlagAdapter == null || mEpisodeAdapter == null || mFlagAdapter.getItemCount() == 0 || mEpisodeAdapter.getItemCount() == 0) return null;
        return new WatchPartyModels.MediaDescriptor(getKey(), getId(), getName(), getPic(), getFlag().getFlag(), getEpisode().getName(), mEpisodeAdapter.getPosition());
    }

    @Override
    protected void onWatchPartyIdle() {
        partyIdleCleared = true;
        mFlagAdapter.addAll(new ArrayList<>());
        mEpisodeAdapter.addAll(new ArrayList<>());
        mBinding.name.setText(R.string.party_waiting);
    }

    @Override
    protected void onWatchPartyMediaChanged(WatchPartyModels.MediaDescriptor media) {
        if (partyIdleCleared) {
            partyIdleCleared = false;
            if (getKey().equals(media.siteKey) && getId().equals(media.vodId)) {
                getDetail();
                return;
            }
        }
        String target = partyTarget(media);
        if (target.equals(partyTarget) && !partyMediaResolver.hasPending()) return;
        partyMediaResolver.update(media);
        if (!getKey().equals(media.siteKey) || !getId().equals(media.vodId)) {
            if (VodConfig.get().getSite(media.siteKey).isEmpty()) {
                importPartySource(media, target);
                return;
            }
            partyTarget = target;
            partyMediaResolver.consume(media);
            start(this, media.siteKey, media.vodId, media.vodName, media.vodPic, media.episodeName);
            return;
        }
        applyPendingPartyMedia(false);
    }

    private void importPartySource(WatchPartyModels.MediaDescriptor media, String target) {
        WatchPartyModels.Snapshot snapshot = WatchPartyManager.get().getSnapshot();
        WatchPartyModels.SourceBundle bundle = snapshot == null || snapshot.room == null ? null : snapshot.room.sourceBundle;
        String attempt = target + "|" + (bundle == null ? "" : bundle.vodConfigUrl + "|" + bundle.liveConfigUrl);
        if (!partySourceLoadingTarget.isEmpty() || attempt.equals(partySourceAttempt)) return;
        partySourceLoadingTarget = target;
        partySourceAttempt = attempt;
        WatchPartyManager.get().ensureMediaSource(media, success -> {
            partySourceLoadingTarget = "";
            WatchPartyModels.MediaDescriptor pending = partyMediaResolver.pending();
            if (pending == null) return;
            if (!success) {
                showError(getString(R.string.party_source_import_failed));
                onWatchPartyMediaChanged(pending);
                return;
            }
            if (VodConfig.get().getSite(pending.siteKey).isEmpty()) {
                onWatchPartyMediaChanged(pending);
                return;
            }
            partySourceAttempt = "";
            partyTarget = partyTarget(pending);
            partyMediaResolver.consume(pending);
            start(this, pending.siteKey, pending.vodId, pending.vodName, pending.vodPic, pending.episodeName);
        });
    }

    private void seedPartyMediaTarget() {
        WatchPartyManager party = WatchPartyManager.get();
        // The active controller owns the media choice; only followers seed the room media here,
        // otherwise the room's previous title would override the title the host just opened.
        if (!party.isJoined() || party.isActiveController()) return;
        WatchPartyModels.Snapshot snapshot = party.getSnapshot();
        if (snapshot != null && snapshot.room != null && snapshot.room.playback != null) partyMediaResolver.update(snapshot.room.playback.media);
    }

    private boolean applyPendingPartyMedia(boolean detailsReady) {
        WatchPartyModels.MediaDescriptor media = partyMediaResolver.pending();
        if (media == null) return false;
        if (!getKey().equals(media.siteKey) || !getId().equals(media.vodId)) {
            onWatchPartyMediaChanged(media);
            return true;
        }
        if (!detailsReady && (mFlagAdapter == null || mFlagAdapter.getItemCount() == 0)) return true;

        List<WatchPartyMediaResolver.LocalLine> lines = mFlagAdapter.getItems().stream()
                .map(flag -> new WatchPartyMediaResolver.LocalLine(flag.getFlag(), flag.getEpisodes().stream().map(Episode::getName).toList()))
                .toList();
        WatchPartyMediaResolver.Match match = partyMediaResolver.resolve(getKey(), getId(), lines);
        if (!match.matched()) {
            partyTarget = partyTarget(media);
            partyMediaResolver.consume(media);
            showPartySourceMissing();
            return true;
        }

        Flag targetFlag = mFlagAdapter.get(match.lineIndex());
        Episode targetEpisode = targetFlag.getEpisodes().get(match.episodeIndex());
        partyTarget = partyTarget(media);
        partySwitching = true;
        try {
            mHistory.setVodRemarks(targetEpisode.getName());
            if (!targetFlag.isSelected()) onItemClick(targetFlag);
            else if (mEpisodeAdapter.getItemCount() == 0) setEpisodeAdapter(targetFlag.getEpisodes());
            if (!targetEpisode.isSelected()) onItemClick(targetEpisode);
        } finally {
            partySwitching = false;
            partyMediaResolver.consume(media);
        }
        retryWatchPartyState();
        return true;
    }

    private String partyTarget(WatchPartyModels.MediaDescriptor media) {
        return media.siteKey + "|" + media.vodId + "|" + media.flag + "|" + media.episodeName + "|" + media.episodeIndex;
    }

    private void showPartySourceMissing() {
        Notify.show(R.string.party_source_missing);
        showError(getString(R.string.party_source_missing));
    }

    @Override
    protected void onPrepare() {
        setDecode();
        setPosition();
    }

    @Override
    protected void onTracksChanged() {
        setTrackVisible();
        mClock.setCallback(this);
    }

    @Override
    protected void onTitlesChanged() {
        setTitleVisible();
    }

    @Override
    public void onError(String msg) {
        Track.delete(player().getKey());
        mClock.setCallback(null);
        player().resetTrack();
        player().reset();
        player().stop();
        showError(msg);
        startFlow();
    }

    @Override
    protected void onReclaim() {
        Result result = mViewModel.getPlayer().getValue();
        if (result != null) setPlayer(result);
    }

    @Override
    protected void onStateChanged(int state) {
        switch (state) {
            case Player.STATE_BUFFERING:
                showProgress();
                break;
            case Player.STATE_READY:
                hideProgress();
                player().reset();
                break;
            case Player.STATE_ENDED:
                checkEnded(true);
                break;
        }
    }

    @Override
    protected void onPlayingChanged(boolean isPlaying) {
        if (isPlaying) {
            hideCenter();
        } else if (isPaused()) {
            if (isFullscreen()) showInfo();
            else hideInfo();
        }
    }

    @Override
    protected void onSizeChanged(VideoSize size) {
        mBinding.widget.size.setText(player().getSizeText());
    }

    @Override
    public void onSubtitleClick() {
        SubtitleSettingDialog.create().view(mBinding.exo.getSubtitleView()).player(player()).show(this);
        App.post(this::hideControl, 100);
    }

    @Override
    public void onTimeChanged(long time) {
        if (!isOwner()) return;
        long position, duration;
        mHistory.setCreateTime(time);
        mHistory.setPosition(position = player().getPosition());
        long reported = player().getDuration();
        // Keep the last known duration when a tick reports none, or the credits mark becomes
        // unmeasurable for the rest of the episode.
        if (reported > 0) mHistory.setDuration(reported);
        duration = mHistory.getDuration();
        // A source-provided intro/credits segment wins over the manual opening/ending marks.
        if (skipSegment(position, duration)) return;
        if (mHistory.canSave() && mHistory.canSync()) syncHistory();
        // Credits first, preloading second: a preload fault must never cost the credits jump.
        if (checkEnding(position, duration)) return;
        try {
            maybePrecacheNext(position, duration);
        } catch (Throwable e) {
            PlaybackLog.add("tick-error", e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    /** Credits check; kept identical to the mobile flavour - see the comment there. */
    private boolean checkEnding(long position, long duration) {
        long ending = mHistory.getEnding();
        if (ending <= 0 || duration <= 0) return false;
        if (ending + position < duration) {
            endingFired = false;
            return false;
        }
        if (endingFired) return false;
        endingFired = true;
        checkEnded(false);
        return true;
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onRefreshEvent(RefreshEvent event) {
        if (isRedirect()) return;
        if (event.getType() == RefreshEvent.Type.DETAIL) getDetail();
        else if (event.getType() == RefreshEvent.Type.PLAYER) onRefresh();
        else if (event.getType() == RefreshEvent.Type.VOD) updateVod(event.getVod());
        else if (event.getType() == RefreshEvent.Type.SUBTITLE) player().setSub(Sub.from(event.getPath()));
        else if (event.getType() == RefreshEvent.Type.DANMAKU) player().setDanmaku(Danmaku.from(event.getPath()));
    }

    /**
     * Asks the site for the episode again, so the host transcodes an address whose signature is still
     * valid. {@code WindowsFetchClient} builds its request from this result, and the player falls back
     * to the same address, so a failed fetch does not send the app back to the stale one.
     */
    @Override
    protected Result refreshSource(String key, Result result) {
        History history = mHistory;
        if (history == null) return result;
        String episode = history.getEpisodeUrl();
        String flag = TextUtils.isEmpty(history.getVodFlag()) ? result.getFlag() : history.getVodFlag();
        if (TextUtils.isEmpty(episode) || TextUtils.isEmpty(flag)) return result;
        try {
            Result fresh = SiteApi.playerContent(key, flag, episode);
            if (fresh == null || fresh.getRealUrl().isEmpty() || fresh.needParse() || fresh.shouldUseParse()) return result;
            return fresh;
        } catch (Throwable e) {
            android.util.Log.w("PickTVStartup", "windows fetch: re-resolving the source failed: " + e.getMessage());
            return result;
        }
    }

    /** Restores the saved progress; a position at/after the end restarts the episode instead. */
    @Override
    protected void onTimelineSeeked(long positionMs) {
        if (mHistory != null) mHistory.setPosition(positionMs);
    }

    private void setPosition() {
        if (mHistory == null) return;
        long position = Math.max(mHistory.getOpening(), mHistory.getPosition());
        if (position <= 0) return;
        // While the host transcodes, this is the episode's real length and the seek is translated onto
        // the stream being played; otherwise both are exactly what they were.
        long duration = displayDuration();
        if (duration > 0 && position >= duration) position = 0;
        if (position > 0) seekOnTimeline(position);
    }

    private void checkEnded(boolean notify) {
        checkNext(notify);
    }

    private void setTrackVisible() {
        mBinding.control.action.text.setVisibility(View.VISIBLE);
        mBinding.control.action.audio.setVisibility(player().haveTrack(C.TRACK_TYPE_AUDIO) ? View.VISIBLE : View.GONE);
        mBinding.control.action.video.setVisibility(player().haveTrack(C.TRACK_TYPE_VIDEO) ? View.VISIBLE : View.GONE);
    }

    private void setTitleVisible() {
        mBinding.control.action.title.setVisibility(player().haveTitle() ? View.VISIBLE : View.GONE);
    }

    private MediaMetadata buildMetadata() {
        String title = mHistory.getVodName();
        String episode = getEpisode().getName();
        boolean empty = episode.isEmpty() || title.equals(episode);
        String artist = empty ? "" : episode;
        return PlayerManager.buildMetadata(title, artist, mHistory.getVodPic());
    }

    private void setMetadata() {
        player().setMetadata(buildMetadata());
    }

    private void startFlow() {
        if (!getSite().isChangeable()) return;
        if (isUseParse()) checkParse();
        else checkFlag();
    }

    private void checkParse() {
        int position = mParseAdapter.getPosition();
        boolean last = position == mParseAdapter.getItemCount() - 1;
        boolean pass = position == 0 || last;
        if (last) initParse();
        if (pass) checkFlag();
        else nextParse(position);
    }

    private void initParse() {
        if (mParseAdapter.getItemCount() == 0) return;
        setParse(mParseAdapter.first());
    }

    private void checkFlag() {
        int position = isGone(mBinding.flag) ? -1 : mFlagAdapter.getPosition();
        if (position == mFlagAdapter.getItemCount() - 1) checkSearch(false);
        else nextFlag(position);
    }

    private void checkSearch(boolean force) {
        if (mQuickAdapter.getItemCount() == 0) initSearch(mBinding.name.getText().toString(), true);
        else if (isAutoMode() || force) nextSite();
    }

    private void initSearch(String keyword, boolean auto) {
        setAutoMode(auto);
        setInitAuto(auto);
        startSearch(keyword);
        mBinding.part.setTag(keyword);
    }

    private boolean isPass(Site item) {
        if (isAutoMode() && !item.isChangeable()) return false;
        return item.isSearchable();
    }

    private void startSearch(String keyword) {
        mQuickAdapter.clear();
        mQuickReorderGate.reset();
        SiteStreamProbe.cancel();
        App.removeCallbacks(mQuickReorderTask);
        List<Site> sites = new ArrayList<>();
        for (Site site : VodConfig.get().getSites()) if (isPass(site)) sites.add(site);
        mViewModel.searchContent(sites, keyword, true);
    }

    private void setSearch(Result result) {
        List<Vod> items = result.getList();
        items.removeIf(this::mismatch);
        mQuickAdapter.addAll(items);
        mBinding.quick.setVisibility(View.VISIBLE);
        if (!items.isEmpty()) {
            mQuickReorderGate.onListChanged();
            scheduleQuickReorder();
            for (Vod item : items) SiteStreamProbe.probe(item, this::onStreamProbeSettled);
        }
        if (isInitAuto()) nextSite();
        if (items.isEmpty()) return;
        App.removeCallbacks(mR4);
    }

    /** Restarts the quiet timer; the 站源 list is only re-sorted once alternatives stop arriving. */
    private void scheduleQuickReorder() {
        App.removeCallbacks(mQuickReorderTask);
        App.post(mQuickReorderTask, SiteReorderGate.DEFAULT_QUIET_MS);
    }

    /** A CDN probe settled: try one more reorder (the gate still bounds it and a key press freezes it). */
    private void onStreamProbeSettled() {
        scheduleQuickReorder();
    }

    /** A remote key press freezes the 站源 order so focus cannot land on a card that just moved. */
    private void freezeQuickReorder() {
        mQuickReorderGate.freeze();
        App.removeCallbacks(mQuickReorderTask);
    }

    /** Sorts the 站源 alternatives fastest-first, so the first choice opens the quickest source. */
    private void reorderQuickSites() {
        if (mQuickReorderGate.isFrozen()) return;
        if (!mQuickReorderGate.canReorder()) {
            // A probe settled inside the anti-jump interval: wait it out instead of dropping the reorder.
            if (mQuickReorderGate.reorders() < SiteReorderGate.DEFAULT_MAX_REORDERS) scheduleQuickReorder();
            return;
        }
        mQuickReorderGate.onReordered();
        mQuickAdapter.sortBySpeed();
    }

    @Override
    public void onItemClick(Vod item) {
        freezeQuickReorder();
        setAutoMode(false);
        getDetail(item);
    }

    private boolean mismatch(Vod item) {
        if (getId().equals(item.getId())) return true;
        if (mBroken.contains(item.getId())) return true;
        String keyword = Objects.toString(mBinding.part.getTag(), "");
        if (isAutoMode()) return !item.getName().equals(keyword);
        else return !item.getName().contains(keyword);
    }

    private void nextParse(int position) {
        Parse parse = mParseAdapter.get(position + 1);
        Notify.show(getString(R.string.play_switch_parse, parse.getName()));
        onItemClick(parse);
    }

    private void nextFlag(int position) {
        Flag flag = mFlagAdapter.get(position + 1);
        Notify.show(getString(R.string.play_switch_flag, flag.getFlag()));
        onItemClick(flag);
    }

    private void nextSite() {
        if (mQuickAdapter.getItemCount() == 0) return;
        Vod item = mQuickAdapter.get(0);
        Notify.show(getString(R.string.play_switch_site, item.getSiteName()));
        mQuickAdapter.remove(0);
        mQuickReorderGate.onListChanged();
        mBroken.add(getId());
        setInitAuto(false);
        getDetail(item);
    }

    private void onPaused() {
        if (!allowWatchPartyControl()) return;
        controller().pause();
    }

    private void onPlay() {
        if (!allowWatchPartyControl()) return;
        if (mHistory != null && isEnded()) controller().seekTo(mHistory.getOpening());
        if (!player().isEmpty() && isIdle()) controller().prepare();
        controller().play();
    }

    /**
     * Remote-control rewind/fast-forward keys repeat while held; one seek per repeat makes the
     * player thrash between stale positions. Deltas are accumulated here and applied once after
     * the key settles, which also cancels seeks that a later press already superseded.
     */
    private boolean onSeekBack() {
        queueSeek(-Constant.INTERVAL_SEEK);
        return true;
    }

    private boolean onSeekForward() {
        queueSeek(Constant.INTERVAL_SEEK);
        return true;
    }

    private void queueSeek(long delta) {
        pendingSeekMs += delta;
        App.removeCallbacks(flushSeek);
        App.post(flushSeek, MEDIA_SEEK_SETTLE_MS);
    }

    private final Runnable flushSeek = () -> {
        long delta = pendingSeekMs;
        pendingSeekMs = 0;
        if (delta == 0 || player() == null) return;
        long duration = player().getDuration();
        long target = Math.max(0, player().getPosition() + delta);
        if (duration > 0) target = Math.min(target, duration);
        controller().seekTo(target);
    };

    private boolean isFullscreen() {
        return fullscreen;
    }

    private void setFullscreen(boolean fullscreen) {
        this.fullscreen = fullscreen;
    }

    private boolean isInitAuto() {
        return initAuto;
    }

    private void setInitAuto(boolean initAuto) {
        this.initAuto = initAuto;
    }

    private boolean isAutoMode() {
        return autoMode;
    }

    private void setAutoMode(boolean autoMode) {
        this.autoMode = autoMode;
    }

    public boolean isUseParse() {
        return useParse;
    }

    public void setUseParse(boolean useParse) {
        this.useParse = useParse;
    }

    private View getFocus1() {
        return mFocus1 == null || mFocus1.getVisibility() != View.VISIBLE ? mBinding.video : mFocus1;
    }

    private View getFocus2() {
        return mFocus2 == null || mFocus2.getVisibility() != View.VISIBLE || mFocus2 == mBinding.control.action.opening || mFocus2 == mBinding.control.action.ending ? mBinding.control.action.next : mFocus2;
    }

    @Override
    protected boolean onPlayPauseShortcut() {
        if (service() == null) return false;
        onKeyCenter();
        return true;
    }

    @Override
    protected boolean onFullscreenShortcut() {
        if (service() == null || player() == null) return false;
        if (isFullscreen()) exitFullscreen();
        else enterFullscreen();
        return true;
    }

    @Override
    protected boolean onPrevShortcut() {
        if (service() == null) return false;
        checkPrev();
        return true;
    }

    @Override
    protected boolean onNextShortcut() {
        if (service() == null) return false;
        checkNext();
        return true;
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (handleShortcutKey(event)) return true;
        if (isFullscreen() && KeyUtil.isMenuKey(event)) onToggle();
        if (isVisible(mBinding.control.getRoot())) setR1Callback();
        if (isVisible(mBinding.control.getRoot())) mFocus2 = getCurrentFocus();
        if (isFullscreen() && isGone(mBinding.control.getRoot()) && mKeyDown.hasEvent(event) && service() != null) return mKeyDown.onKeyDown(event);
        if (KeyUtil.isMediaFastForward(event)) return onSeekForward();
        if (KeyUtil.isMediaRewind(event)) return onSeekBack();
        return super.dispatchKeyEvent(event);
    }

    @Override
    public void onSeeking(long time) {
        mBinding.widget.center.setVisibility(View.VISIBLE);
        mBinding.widget.duration.setText(player().getDurationTime());
        mBinding.widget.position.setText(player().getPositionTime(time));
        mBinding.widget.action.setImageResource(time > 0 ? R.drawable.ic_widget_forward : R.drawable.ic_widget_rewind);
        hideProgress();
    }

    @Override
    public void onSeekEnd(long time) {
        if (!allowWatchPartyControl()) return;
        mKeyDown.reset();
        if (seekTo(time)) hideCenter();
    }

    @Override
    public void onSpeedUp() {
        if (!player().isPlaying()) return;
        mBinding.widget.speed.setVisibility(View.VISIBLE);
        mBinding.widget.speed.startAnimation(ResUtil.getAnim(R.anim.forward));
        mBinding.control.action.speed.setText(player().setSpeed(PlayerSetting.getSpeed()));
    }

    @Override
    public void onSpeedEnd() {
        mBinding.widget.speed.clearAnimation();
        mBinding.widget.speed.setVisibility(View.GONE);
        mBinding.control.action.speed.setText(player().setSpeed(mHistory.getSpeed()));
    }

    @Override
    public void onKeyUp() {
        long position = player().getPosition();
        long duration = player().getDuration();
        if (player().canSetOpening(position, duration)) {
            showControl(mBinding.control.action.opening);
        } else if (player().canSetEnding(position, duration)) {
            showControl(mBinding.control.action.ending);
        } else {
            showControl(getFocus2());
        }
    }

    @Override
    public void onKeyDown() {
        showControl(getFocus2());
    }

    @Override
    public void onKeyCenter() {
        if (player().isPlaying()) onPaused();
        else if (player().isEmpty()) onRefresh();
        else onPlay();
        hideControl();
    }

    @Override
    public void onSingleTap() {
        if (isFullscreen()) onToggle();
    }

    @Override
    public void onDoubleTap() {
        if (isFullscreen()) onKeyCenter();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode == RESULT_OK && requestCode == 1001) PlayerHelper.onExternalResult(data, service()::dispatchNext, controller()::seekTo);
    }

    @Override
    protected void onStart() {
        super.onStart();
        mClock.stop().start();
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (PlayerSetting.isBackgroundOff()) mClock.stop();
    }

    @Override
    protected void onBackInvoked() {
        if (isVisible(mBinding.control.getRoot())) {
            hideControl();
        } else if (isVisible(mBinding.widget.center)) {
            hideCenter();
        } else if (isFullscreen()) {
            exitFullscreen();
        } else {
            mViewModel.stopSearch();
            if (isTaskRoot()) startActivity(new Intent(this, HomeActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
            super.onBackInvoked();
        }
    }

    @Override
    protected void onDestroy() {
        mClock.release();
        saveHistory(true);
        // 退出播放是主流同步的关键上报节点：防抖推送本机历史到同步服务器
        ServerSync.scheduleAutoPush();
        NextEpisodePreloader.cancel();
        MediaPrecache.cancel();
        SiteStreamProbe.cancel();
        WindowsFetchClient.cancelPreload();
        StartupRace.cancel();
        StartupTrace.cancel();
        DanmakuApi.cancel();
        RefreshEvent.keep();
        App.removeCallbacks(mR1, mR2, mR3, mR4);
        App.removeCallbacks(mQuickReorderTask);
        mViewModel.getResult().removeObserver(mObserveDetail);
        mViewModel.getPlayer().removeObserver(mObservePlayer);
        mViewModel.getSearch().removeObserver(mObserveSearch);
        mViewModel.getSearchState().removeObserver(mObserveSearchState);
        super.onDestroy();
    }
}
