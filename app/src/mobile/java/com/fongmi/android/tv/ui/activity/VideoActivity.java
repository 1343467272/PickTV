package com.fongmi.android.tv.ui.activity;

import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.Manifest;
import android.content.pm.PackageManager;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.core.content.ContextCompat;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.tabs.TabLayout;
import java.util.Date;
import java.util.HashSet;
import java.util.Set;
import android.provider.Settings;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.method.LinkMovementMethod;
import android.text.style.ClickableSpan;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.animation.DecelerateInterpolator;
import android.widget.RelativeLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.FragmentActivity;
import androidx.lifecycle.Observer;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.C;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.ui.PlayerView;
import androidx.recyclerview.widget.RecyclerView;
import androidx.transition.ChangeBounds;
import androidx.transition.TransitionManager;
import androidx.viewbinding.ViewBinding;

import com.bumptech.glide.request.transition.Transition;
import com.fongmi.android.tv.App;
import com.fongmi.android.tv.Constant;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.DanmakuApi;
import com.fongmi.android.tv.api.SiteApi;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.CastVideo;
import com.fongmi.android.tv.bean.Danmaku;
import com.fongmi.android.tv.bean.Episode;
import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.bean.Keep;
import com.fongmi.android.tv.bean.Parse;
import com.fongmi.android.tv.bean.PlaybackCommand;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.bean.Sub;
import com.fongmi.android.tv.bean.Track;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.databinding.ActivityVideoBinding;
import com.fongmi.android.tv.databinding.DialogPartyVolumeBinding;
import com.fongmi.android.tv.db.AppDatabase;
import com.fongmi.android.tv.event.CastEvent;
import com.fongmi.android.tv.event.RefreshEvent;
import com.fongmi.android.tv.impl.CustomTarget;
import com.fongmi.android.tv.model.ResultScore;
import com.fongmi.android.tv.model.SiteReorderGate;
import com.fongmi.android.tv.model.SiteViewModel;
import com.fongmi.android.tv.model.VodStreamProbe;
import com.fongmi.android.tv.player.ListPreloader;
import com.fongmi.android.tv.player.MediaPrecache;
import com.fongmi.android.tv.player.NextEpisodePreloader;
import com.fongmi.android.tv.player.PlayerHelper;
import com.fongmi.android.tv.player.PlaybackLog;
import com.fongmi.android.tv.player.PlaybackRefreshTransition;
import com.fongmi.android.tv.player.PlayerManager;
import com.fongmi.android.tv.player.PreloadCache;
import com.fongmi.android.tv.player.PreloadPlayedTime;
import com.fongmi.android.tv.player.Source;
import com.fongmi.android.tv.player.engine.PlaySpec;
import com.fongmi.android.tv.player.exo.ExoCommand;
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
import com.fongmi.android.tv.ui.adapter.EpisodeAdapter;
import com.fongmi.android.tv.ui.adapter.FlagAdapter;
import com.fongmi.android.tv.ui.adapter.ParseAdapter;
import com.fongmi.android.tv.ui.adapter.QualityAdapter;
import com.fongmi.android.tv.ui.adapter.QuickAdapter;
import com.fongmi.android.tv.ui.base.ViewType;
import com.fongmi.android.tv.ui.custom.CustomKeyDown;
import com.fongmi.android.tv.ui.custom.CustomMovement;
import com.fongmi.android.tv.ui.custom.CustomSeekView;
import com.fongmi.android.tv.ui.custom.SpaceItemDecoration;
import com.fongmi.android.tv.ui.dialog.CastDialog;
import com.fongmi.android.tv.ui.dialog.CommandDialog;
import com.fongmi.android.tv.ui.dialog.ControlDialog;
import com.fongmi.android.tv.ui.dialog.DanmakuDialog;
import com.fongmi.android.tv.ui.dialog.EpisodeGridDialog;
import com.fongmi.android.tv.ui.dialog.EpisodeListDialog;
import com.fongmi.android.tv.ui.dialog.InfoDialog;
import com.fongmi.android.tv.ui.dialog.PartyMixDialog;
import com.fongmi.android.tv.ui.dialog.ReceiveDialog;
import com.fongmi.android.tv.ui.dialog.SortModeDialog;
import com.fongmi.android.tv.ui.dialog.SubtitleSettingDialog;
import com.fongmi.android.tv.ui.dialog.TitleDialog;
import com.fongmi.android.tv.ui.dialog.TrackDialog;
import com.fongmi.android.tv.ui.dialog.WatchPartyDialog;
import com.fongmi.android.tv.utils.Clock;
import com.fongmi.android.tv.utils.FileChooser;
import com.fongmi.android.tv.utils.ImgUtil;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.PiP;
import com.fongmi.android.tv.utils.ResUtil;
import com.fongmi.android.tv.utils.Sniffer;
import com.fongmi.android.tv.utils.Task;
import com.fongmi.android.tv.utils.Timer;
import com.fongmi.android.tv.utils.Traffic;
import com.fongmi.android.tv.utils.Util;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import com.fongmi.android.tv.watchparty.WatchPartyModels;
import com.fongmi.android.tv.watchparty.WatchPartyManager;
import com.fongmi.android.tv.watchparty.WatchPartyMediaResolver;
import com.fongmi.android.tv.watchparty.WatchPartyRemoteVolume;

import com.github.catvod.net.OkHttp;

import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public class VideoActivity extends PlaybackActivity implements Clock.Callback, CustomKeyDown.Listener, TrackDialog.Listener, ControlDialog.Listener, FlagAdapter.OnClickListener, EpisodeAdapter.OnClickListener, QualityAdapter.OnClickListener, QuickAdapter.OnClickListener, ParseAdapter.OnClickListener, CastDialog.Listener, InfoDialog.Listener {

    private static final String TAG = "PickTVPreload";
    /**
     * Played time before the next episode is prepared inside the running player. The upstream player
     * uses 15s: long enough for the site resolution to have landed and for the first seconds of this
     * episode to be buffered, short enough that tapping "next" at any later point is a seek.
     */
    private static final long PRELOAD_AFTER_PLAY_MS = 15_000;
    /** Retry cadence while the next episode's URL has not been resolved yet. */
    private static final long PRELOAD_RETRY_MS = 2_000;
    /** Back-off after a failed preload, so a dead stream is not retried in a tight loop. */
    private static final long PRELOAD_ERROR_RETRY_MS = 30_000;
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
    /** The 站源 (site-alternative) list must stay quiet this long before it is re-sorted. */
    private static final long QUICK_REORDER_QUIET_MS = 700;
    private static final long QUICK_REORDER_INTERVAL_MS = 2500;
    private static final int QUICK_REORDER_MAX = 2;

    private EpisodeAdapter mEpisodeAdapter;
    private QualityAdapter mQualityAdapter;
    private QuickAdapter mQuickAdapter;
    private ParseAdapter mParseAdapter;
    private SiteViewModel mViewModel;
    private FlagAdapter mFlagAdapter;
    private ValueAnimator mAnimator;
    private CustomKeyDown mKeyDown;
    private List<String> mBroken;
    /** Ordering of the 站源 alternatives, shared with the search screen. */
    private ResultScore.Mode mQuickMode = ResultScore.Mode.COMPOSITE;
    private History mHistory;
    private boolean fullscreen;
    private boolean initAuto;
    private boolean autoMode;
    private boolean useParse;
    private boolean rotate;
    private boolean mediaPrecacheStarted;
    /** Episode queued inside the player by {@link #startNextPreload}, or null. */
    private Episode preloadedEpisode;
    /** Line the queued episode belongs to; a line switch must not adopt another line's stream. */
    private String preloadedFlag;
    /** Position the queued episode starts at (after the intro); the switch seeks exactly here. */
    private long preloadedStartMs;
    /** Played time of the current episode, the base for the next-episode preload trigger. */
    private final PreloadPlayedTime preloadPlayed = new PreloadPlayedTime();
    /**
     * The credits check already fired for this pass: it must not repeat on every tick (that would
     * also keep the controls alive and re-publish the watch-party switch). It re-arms by itself as
     * soon as playback runs before the mark again, so it never leaks into the next episode however
     * that episode was entered - the seamless preload switch does not go through the episode list.
     */
    private boolean endingFired;
    /** How often the playback-log heartbeat is written while an episode plays (wall clock). */
    private static final long ENDING_PROBE_STEP_MS = 15000;
    private boolean tickProbed;
    private long tickProbeAt;
    private long tickErrorAt;
    /** Wall time before which the preload must not be attempted again. */
    private long preloadRetryAtMs;
    /** The engine cannot preload this episode (mpv / parse / extractor); fall back to pre-cache. */
    private boolean preloadUnsupported;
    /** Keeps the old stream's last frame while a refresh replaces the media item. */
    private PlaybackRefreshTransition refreshTransition;
    private Runnable mR1;
    private Runnable mR2;
    private Runnable mR3;
    private Runnable mR4;
    private Clock mClock;
    private PiP mPiP;
    private boolean partySwitching;
    private boolean partyIdleCleared;
    private String partyTarget = "";
    private String partySourceLoadingTarget = "";
    private String partySourceAttempt = "";
    private final WatchPartyMediaResolver partyMediaResolver = new WatchPartyMediaResolver();
    private ActivityResultLauncher<String> partyMicPermission;
    private final Set<String> partySpeakers = new HashSet<>();
    /** Anti-jump policy: a bounded reorder after the alternatives settle, never after a touch. */
    private final SiteReorderGate mQuickReorderGate = new SiteReorderGate(SystemClock::elapsedRealtime, QUICK_REORDER_QUIET_MS, QUICK_REORDER_INTERVAL_MS, QUICK_REORDER_MAX);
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
        start(activity, history.getSiteKey(), history.getVodId(), history.getVodName(), history.getVodPic());
    }

    public static void collect(Activity activity, String key, String id, String name, String pic) {
        start(activity, key, id, name, pic, null, true);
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
        start(activity, key, id, name, pic, mark, false);
    }

    public static void start(Activity activity, String key, String id, String name, String pic, String mark, boolean collect) {
        if (TextUtils.isEmpty(key) || TextUtils.isEmpty(id)) {
            Notify.show("历史记录缺少片源信息，请重新同步");
            return;
        }
        Intent intent = new Intent(activity, VideoActivity.class);
        intent.putExtra("collect", collect);
        intent.putExtra("mark", mark);
        intent.putExtra("name", name);
        intent.putExtra("pic", pic);
        intent.putExtra("key", key);
        intent.putExtra("id", id);
        DetailPreloader.preloadAtTap(key, id);
        activity.startActivity(intent);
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
        return mEpisodeAdapter.isEmpty() ? new Episode() : mEpisodeAdapter.getActivated();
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

    private boolean isAutoRotate() {
        return Settings.System.getInt(getContentResolver(), Settings.System.ACCELEROMETER_ROTATION, 0) == 1;
    }

    private boolean isLand() {
        return mBinding.getRoot().getTag().equals("land");
    }

    private boolean isPort() {
        return mBinding.getRoot().getTag().equals("port");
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
        player().setDanmakuEnabled(DanmakuSetting.isShow());
        player().applyOutputSettings();
        applyHistorySpeed();
        checkLand();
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
        mBinding.swipeLayout.setRefreshing(true);
        getIntent().putExtras(intent);
        saveHistory();
        setOrient();
        checkId();
    }

    @Override
    protected void initView(Bundle savedInstanceState) {
        super.initView(savedInstanceState);
        ViewCompat.setOnApplyWindowInsetsListener(mBinding.getRoot(), (v, insets) -> applyWindowInsets(insets));
        mKeyDown = CustomKeyDown.create(this, mBinding.exo);
        mFrameParams = mBinding.video.getLayoutParams();
        mBinding.progressLayout.showProgress();
        mBinding.swipeLayout.setEnabled(false);
        mObserveDetail = this::setDetail;
        mObservePlayer = this::setPlayer;
        mObserveSearch = this::setSearch;
        mObserveSearchState = state -> {
            if (state == SiteViewModel.SearchState.HAS_RESULTS) scheduleQuickReorder();
        };
        mBroken = new ArrayList<>();
        mClock = Clock.create(mBinding.control.clock).format("HH:mm");
        mR1 = this::hideControl;
        mR2 = this::setTraffic;
        mR3 = this::setOrient;
        mR4 = this::showEmpty;
        mPiP = new PiP();
        checkDanmakuImg();
        setRecyclerView();
        setVideoView();
        setViewModel();
        showProgress();
        setAnimator();
        initPartyPanel();
        showPartyInvite(getIntent());
    }

    @Override
    @SuppressLint("ClickableViewAccessibility")
    protected void initEvent() {
        mBinding.name.setOnClickListener(view -> onName());
        mBinding.more.setOnClickListener(view -> onMore());
        mBinding.actor.setOnClickListener(view -> onActor());
        mBinding.content.setOnClickListener(view -> onContent());
        mBinding.reverse.setOnClickListener(view -> onReverse());
        mBinding.director.setOnClickListener(view -> onDirector());
        mBinding.name.setOnLongClickListener(view -> onChange());
        mBinding.content.setOnLongClickListener(view -> onCopy());
        mBinding.control.back.setOnClickListener(view -> onBack());
        mBinding.control.cast.setOnClickListener(view -> onCast());
        mBinding.control.party.setOnClickListener(view -> onParty());
        mBinding.control.info.setOnClickListener(view -> onInfo());
        mBinding.control.keep.setOnClickListener(view -> onKeep());
        mBinding.control.play.setOnClickListener(view -> checkPlay());
        mBinding.control.next.setOnClickListener(view -> checkNext());
        mBinding.control.prev.setOnClickListener(view -> checkPrev());
        mBinding.control.setting.setOnClickListener(view -> onSetting());
        mBinding.control.title.setOnLongClickListener(view -> onChange());
        mBinding.control.right.lock.setOnClickListener(view -> onLock());
        mBinding.control.right.rotate.setOnClickListener(view -> onRotate());
        mBinding.control.danmaku.setOnClickListener(view -> onDanmakuShow());
        mBinding.control.action.text.setOnClickListener(this::onTrack);
        mBinding.control.action.audio.setOnClickListener(this::onTrack);
        mBinding.control.action.video.setOnClickListener(this::onTrack);
        mBinding.control.action.scale.setOnClickListener(view -> onScale());
        mBinding.control.action.speed.setOnClickListener(view -> onSpeed());
        mBinding.control.action.reset.setOnClickListener(view -> onReset());
        mBinding.control.action.title.setOnClickListener(view -> onTitle());
        mBinding.control.action.player.setOnClickListener(view -> onChoose());
        mBinding.control.action.decode.setOnClickListener(view -> onDecode());
        mBinding.control.action.ending.setOnClickListener(view -> onEnding());
        mBinding.control.action.repeat.setOnClickListener(view -> onRepeat());
        mBinding.control.action.opening.setOnClickListener(view -> onOpening());
        mBinding.control.action.danmaku.setOnClickListener(view -> onDanmaku());
        mBinding.control.action.offline.setOnClickListener(view -> onOffline());
        mBinding.control.action.episodes.setOnClickListener(view -> onEpisodes());
        mBinding.control.action.command.setOnClickListener(view -> onCommand());
        mBinding.control.action.text.setOnLongClickListener(view -> onTextLong());
        mBinding.control.action.speed.setOnLongClickListener(view -> onSpeedLong());
        mBinding.control.action.reset.setOnLongClickListener(view -> onResetToggle());
        mBinding.control.action.ending.setOnLongClickListener(view -> onEndingReset());
        mBinding.control.action.opening.setOnLongClickListener(view -> onOpeningReset());
        mBinding.video.setOnTouchListener((view, event) -> mKeyDown.onTouchEvent(event));
        mBinding.control.action.getRoot().setOnTouchListener(this::onActionTouch);
        mBinding.swipeLayout.setOnRefreshListener(this::onSwipeRefresh);
        setCommands();
    }

    /** Edge-to-edge insets: reserve the status bar and lift the panel above the soft keyboard. */
    private WindowInsetsCompat applyWindowInsets(WindowInsetsCompat insets) {
        int top = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top;
        ViewGroup.LayoutParams lp = mBinding.statusBar.getLayoutParams();
        if (lp.height != top) {
            lp.height = top;
            mBinding.statusBar.setLayoutParams(lp);
        }
        // The keyboard overlays the window in edge-to-edge mode, so shrink the panel to the IME
        // height and scroll the chat page down; otherwise the message input hides behind it.
        int ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom;
        if (mBinding.swipeLayout.getPaddingBottom() != ime) {
            mBinding.swipeLayout.setPadding(0, 0, 0, ime);
            if (ime > 0) revealPartyChatInput();
        }
        return insets;
    }

    /** Scrolls the chat page after the next layout so the message input stays above the keyboard. */
    private void revealPartyChatInput() {
        View input = mBinding.partyChatInput;
        if (input == null) return;
        input.getViewTreeObserver().addOnGlobalLayoutListener(new ViewTreeObserver.OnGlobalLayoutListener() {
            @Override
            public void onGlobalLayout() {
                ViewTreeObserver observer = input.getViewTreeObserver();
                if (observer.isAlive()) observer.removeOnGlobalLayoutListener(this);
                // scrollTo (not fullScroll) keeps the input focused: fullScroll would request
                // focus on the bottom-most focusable view and the soft keyboard would then be
                // writing into a view that cannot show the composition.
                if (input.hasFocus() && mBinding.chatScroll != null) mBinding.chatScroll.scrollTo(0, Integer.MAX_VALUE);
            }
        });
    }

    private void setRecyclerView() {
        mBinding.flag.setHasFixedSize(true);
        mBinding.flag.setItemAnimator(null);
        mBinding.flag.addItemDecoration(new SpaceItemDecoration(8));
        mBinding.flag.setAdapter(mFlagAdapter = new FlagAdapter(this));
        mBinding.quick.setAdapter(mQuickAdapter = new QuickAdapter(this));
        mQuickMode = Setting.getSearchSort();
        mBinding.quickSort.setOnClickListener(v -> showQuickSort());
        mBinding.quick.addOnItemTouchListener(new RecyclerView.SimpleOnItemTouchListener() {
            @Override
            public boolean onInterceptTouchEvent(@NonNull RecyclerView rv, @NonNull MotionEvent e) {
                if (e.getActionMasked() == MotionEvent.ACTION_DOWN) freezeQuickReorder();
                return false;
            }
        });
        mBinding.episode.setHasFixedSize(true);
        mBinding.episode.setItemAnimator(null);
        mBinding.episode.addItemDecoration(new SpaceItemDecoration(8));
        mBinding.episode.setAdapter(mEpisodeAdapter = new EpisodeAdapter(this, ViewType.HORI));
        mBinding.quality.setHasFixedSize(true);
        mBinding.quality.setItemAnimator(null);
        mBinding.quality.addItemDecoration(new SpaceItemDecoration(8));
        mBinding.quality.setAdapter(mQualityAdapter = new QualityAdapter(this));
        mBinding.control.parse.setHasFixedSize(true);
        mBinding.control.parse.setItemAnimator(null);
        mBinding.control.parse.addItemDecoration(new SpaceItemDecoration(8));
        mBinding.control.parse.setAdapter(mParseAdapter = new ParseAdapter(this, ViewType.DARK));
    }

    private void setVideoView() {
        mBinding.control.action.danmaku.setVisibility(DanmakuSetting.isLoad() ? View.VISIBLE : View.GONE);
        mBinding.control.action.reset.setText(ResUtil.getStringArray(R.array.select_reset)[Setting.getReset()]);
        mBinding.video.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> mPiP.update(this, view));
    }

    private void setVideoView(boolean isInPictureInPictureMode) {
        if (isInPictureInPictureMode) {
            mBinding.video.setLayoutParams(new RelativeLayout.LayoutParams(RelativeLayout.LayoutParams.MATCH_PARENT, RelativeLayout.LayoutParams.MATCH_PARENT));
        } else {
            mBinding.video.setLayoutParams(mFrameParams);
        }
    }

    private void setAnimator() {
        mAnimator = new ValueAnimator();
        mAnimator.setInterpolator(new DecelerateInterpolator());
        mAnimator.addUpdateListener(animation -> {
            if (isLand() || isFullscreen() || isInPictureInPictureMode()) return;
            mFrameParams.height = (int) animation.getAnimatedValue();
            mBinding.video.setLayoutParams(mFrameParams);
        });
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

    private void checkLand() {
        if (isPort() && ResUtil.isLand(this)) enterFullscreen();
    }

    private void getDetail() {
        mViewModel.detailContent(getKey(), getId());
    }

    private void getDetail(Vod item) {
        getIntent().putExtra("key", item.getSiteKey());
        getIntent().putExtra("pic", item.getPic());
        getIntent().putExtra("id", item.getId());
        mBinding.swipeLayout.setRefreshing(true);
        mBinding.swipeLayout.setEnabled(false);
        mBinding.scroll.scrollTo(0, 0);
        mClock.setCallback(null);
        updateNavigationKey();
        player().reset();
        player().stop();
        saveHistory();
        getDetail();
    }

    private void setDetail(Result result) {
        mBinding.swipeLayout.setRefreshing(false);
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
        showError(getString(R.string.error_detail));
        mBinding.swipeLayout.setEnabled(true);
        mBinding.progressLayout.showEmpty();
    }

    private void setDetail(Vod item) {
        item.checkPic(getPic());
        item.checkName(getName());
        mBinding.progressLayout.showContent();
        mBinding.name.setText(item.getName());
        mFlagAdapter.addAll(item.getFlags());
        App.removeCallbacks(mR4);
        checkHistory(item);
        seedPartyMediaTarget();
        if (!applyPendingPartyMedia(true)) checkFlag(item);
        checkKeepImg();
        setText(item);
        updateKeep();
    }

    private void setText(Vod item) {
        setText(mBinding.site, R.string.detail_site, getSite().getName());
        setText(mBinding.director, R.string.detail_director, item.getDirector());
        setText(mBinding.actor, R.string.detail_actor, item.getActor());
        setText(mBinding.content, 0, item.getContent());
        setText(mBinding.remark, 0, item.getRemarks());
        setOther(mBinding.other, item);
    }

    private void setText(TextView view, int resId, String text) {
        if (TextUtils.isEmpty(text) && !TextUtils.isEmpty(view.getText())) return;
        view.setText(Sniffer.buildClickable(resId > 0 ? getString(resId, text) : text, this::clickableSpan), TextView.BufferType.SPANNABLE);
        view.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
        if (view == mBinding.content) setContentVisible();
        view.setLinkTextColor(Color.WHITE);
        CustomMovement.bind(view);
    }

    private void setContentVisible() {
        mBinding.contentLayout.setVisibility(mBinding.content.getVisibility());
    }

    private ClickableSpan clickableSpan(Result result) {
        return new ClickableSpan() {
            @Override
            public void onClick(@NonNull View view) {
                FolderActivity.start(getActivity(), getKey(), result);
                ((TextView) view).setMaxLines(Integer.MAX_VALUE);
                setRedirect(true);
            }
        };
    }

    private void setOther(TextView view, Vod item) {
        StringBuilder sb = new StringBuilder();
        if (!item.getYear().isEmpty()) sb.append(getString(R.string.detail_year, item.getYear())).append("  ");
        if (!item.getArea().isEmpty()) sb.append(getString(R.string.detail_area, item.getArea())).append("  ");
        if (!item.getTypeName().isEmpty()) sb.append(getString(R.string.detail_type, item.getTypeName())).append("  ");
        view.setVisibility(sb.length() == 0 ? View.GONE : View.VISIBLE);
        view.setText(Util.substring(sb.toString(), 2));
    }

    private void getPlayer(Flag flag, Episode episode) {
        getPlayer(flag, episode, false);
    }

    /**
     * @param refresh ignore both resolver caches and ask the site again — used when a preloaded URL
     *                was found stale (signed links expire while the previous episode plays)
     */
    private void getPlayer(Flag flag, Episode episode, boolean refresh) {
        StartupTrace.begin(getKey(), flag.getFlag(), episode == null ? "" : episode.getName());
        // A fresh start replaces whatever was queued behind the previous media item.
        resetPreloadState();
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
        mBinding.control.title.setText(getString(R.string.detail_title, mBinding.name.getText(), episode.getName()));
        // Prefer the preloaded snapshot when available; the spider round trip is what preloading
        // saves, and it is skipped entirely on a hit. The entry is consumed so a possibly stale
        // signed URL is never replayed — a refresh re-resolves instead.
        String cacheKey = PreloadCache.key(getKey(), flag.getFlag(), episode.getUrl());
        // Tells the Windows client which episode this playback is, so it can adopt a session the host
        // pre-transcoded for it — the re-resolved stream URL alone would not match.
        WindowsFetchClient.setExpectedEpisode(WindowsFetchSetting.isConfigured() ? cacheKey : "");
        Result cached = refresh ? null : PreloadCache.get().get(cacheKey);
        if (refresh) PreloadCache.get().remove(cacheKey);
        Log.i(TAG, "getPlayer site=" + getKey() + " flag=" + flag.getFlag() + " episode=" + episode.getName() + " url=" + episode.getUrl() + " cachedResolution=" + (cached != null));
        if (cached != null) {
            PreloadCache.get().remove(cacheKey);
            StartupTrace.resolved("cache", cached.shouldUseParse());
            mViewModel.playerContentCached(cached);
        } else if (!refresh && DetailPreloader.consume(cacheKey, detailSink)) {
            Log.i(TAG, "getPlayer awaits detail preload flag=" + flag.getFlag());
        } else {
            resolvePlayer(getKey(), flag, episode);
        }
        mBinding.control.title.setSelected(true);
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
                    Log.i(TAG, "race winner needs parse, fallback selected=" + flag.getFlag());
                    mViewModel.playerContent(key, flag.getFlag(), episode.getUrl());
                    return;
                }
                Log.i(TAG, "race play winner=" + winner.getFlag() + " selected=" + flag.getFlag() + " probeMs=" + elapsedMs);
                StartupTrace.resolved("race", result.shouldUseParse());
                mViewModel.playerContentCached(result);
            }

            @Override
            public void onFailure() {
                Log.i(TAG, "race fallback to single line=" + flag.getFlag());
                mViewModel.playerContent(key, flag.getFlag(), episode.getUrl());
            }
        })) {
            Log.i(TAG, "race active episode=" + episode.getName());
            return;
        }
        mViewModel.playerContent(key, flag.getFlag(), episode.getUrl());
    }

    /** Plays one cached episode without any spider round trip. */
    private void playOfflineEpisode(Episode episode, com.fongmi.android.tv.offline.OfflineItem offline) {
        MediaPrecache.cancel();
        mediaPrecacheStarted = false;
        mBinding.control.title.setText(getString(R.string.detail_title, mBinding.name.getText(), episode.getName()));
        mBinding.control.title.setSelected(true);
        com.fongmi.android.tv.offline.OfflineHistory.applyEpisode(mHistory, offline, episode);
        mBinding.progressLayout.showContent();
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
        if (mEpisodeAdapter == null || mEpisodeAdapter.isEmpty()) {
            Log.i(TAG, "preloadNext skip: empty adapter");
            return;
        }
        Episode next = mEpisodeAdapter.getNext();
        if (next == null || next.isSelected()) {
            Log.i(TAG, "preloadNext skip: no next (current=" + current.getName() + ")");
            return;
        }
        if (com.fongmi.android.tv.offline.OfflineIntents.isOfflineUrl(next.getUrl())) return;
        Log.i(TAG, "preloadNext current=" + current.getName() + " next=" + next.getName());
        NextEpisodePreloader.preload(getKey(), flag.getFlag(), current.getUrl(), next.getUrl());
    }

    /** Caches the beginning of the next episode once this one has played far enough. */
    private void maybePrecacheNext(long position, long duration) {
        if (WindowsFetchSetting.isLocalPreloadSuppressed()) return;
        if (mediaPrecacheStarted || duration <= 0) return;
        // The seamless pipeline already prepared this episode's successor; do not pull the same
        // media a second time through the ordinary pre-cache.
        if (preloadedEpisode != null) return;
        long opening = mHistory == null ? 0 : mHistory.getOpening();
        long ending = mHistory == null ? 0 : mHistory.getEnding();
        if (!PreloadPolicy.triggerReached(position, duration, opening, ending, PreloadSetting.getProgressPercent())) return;
        mediaPrecacheStarted = true;
        Log.i(TAG, "threshold reached progress=" + position + "/" + duration + " opening=" + opening + " ending=" + ending + " useParse=" + isUseParse() + " progressPercent=" + PreloadSetting.getProgressPercent() + " cachePercent=" + PreloadSetting.getCachePercent());
        if (mEpisodeAdapter == null || mEpisodeAdapter.isEmpty()) return;
        Episode next = mEpisodeAdapter.getNext();
        if (next == null || next.isSelected()) {
            Log.i(TAG, "media precache skip: no next");
            return;
        }
        if (com.fongmi.android.tv.offline.OfflineIntents.isOfflineUrl(next.getUrl())) return;
        if (isUseParse()) {
            Log.i(TAG, "media precache skip: source needs parse");
            return;
        }
        String nextKey = PreloadCache.key(getKey(), getFlag().getFlag(), next.getUrl());
        Result cached = PreloadCache.get().get(nextKey);
        if (cached == null || cached.needParse()) {
            Log.i(TAG, "media precache skip: cachedResolution=" + (cached != null) + " needParse=" + (cached != null && cached.needParse()));
            return;
        }
        String url = cached.getUrl() == null ? null : cached.getUrl().v();
        if (TextUtils.isEmpty(url)) {
            Log.i(TAG, "media precache skip: empty url");
            return;
        }
        if (WindowsFetchSetting.isConfigured() && WindowsFetchSetting.isTranscodeOnly()) {
            // 「仅转码」: have the host transcode the next episode ahead of time and reuse that session
            // when the user advances, instead of downloading the direct source onto the phone.
            Log.i(TAG, "windows preload trigger episode=" + next.getName());
            WindowsFetchClient.preload(nextKey, url, cached.getHeader());
            return;
        }
        long startPosition = PreloadPolicy.contentStart(duration, opening);
        if (!preloadUnsupported && startNextPreload(next, cached, startPosition)) return;
        Log.i(TAG, "media precache trigger url=" + url);
        MediaPrecache.precache(url, cached.getHeader(), cached.getFormat(), PreloadSetting.getCachePercent(), next.getName(), duration, opening, ending);
    }

    /**
     * Prepares the next episode inside the running player once this one has really played for a
     * while — the upstream player starts this 15s in, so any later switch is a seek.
     *
     * <p>The site resolution usually lands within the first seconds; while it has not, this retries
     * on the next tick. Failing streams back off instead of hammering the host.</p>
     */
    private void maybePreloadNext() {
        // Seamless switching is off by default: see PreloadSetting#isSeamlessEnabled for the media3
        // assertion it used to trip. The pre-cache below still prepares the next episode's stream.
        if (!PreloadSetting.isSeamlessEnabled()) return;
        if (preloadedEpisode != null || preloadUnsupported) return;
        if (!PreloadSetting.isEnabled() || isUseParse() || WindowsFetchSetting.isConfigured()) return;
        if (mEpisodeAdapter == null || mEpisodeAdapter.isEmpty()) return;
        long now = SystemClock.elapsedRealtime();
        if (preloadPlayed.tick(now, player().isPlaying()) < PRELOAD_AFTER_PLAY_MS) return;
        if (now < preloadRetryAtMs) return;
        Episode next = mEpisodeAdapter.getNext();
        if (next == null || next.isSelected()) return;
        if (com.fongmi.android.tv.offline.OfflineIntents.isOfflineUrl(next.getUrl())) return;
        String cacheKey = PreloadCache.key(getKey(), getFlag().getFlag(), next.getUrl());
        Result cached = PreloadCache.get().get(cacheKey);
        if (cached == null || cached.needParse()) {
            // Resolution is still running; try again on the next tick.
            preloadRetryAtMs = now + PRELOAD_RETRY_MS;
            return;
        }
        long opening = mHistory == null ? 0 : mHistory.getOpening();
        // Opening marks can be stale; the policy falls back to 0 when they exceed the duration.
        long start = PreloadPolicy.contentStart(player().getDuration(), opening);
        if (startNextPreload(next, cached, start)) return;
        // The engine refused (mpv, parse-only or extractor stream): keep this episode out of the
        // seamless path and let the ordinary pre-cache run.
        preloadUnsupported = true;
        Log.i(TAG, "seamless preload unsupported episode=" + next.getName());
    }

    /** Forgets the queued next episode; called whenever the current media item is replaced. */
    private void resetPreloadState() {
        preloadedEpisode = null;
        preloadedFlag = null;
        preloadedStartMs = 0;
        preloadUnsupported = false;
        preloadRetryAtMs = 0;
        preloadPlayed.reset();
    }

    /**
     * Prepares the next episode inside the running player instead of only warming the cache.
     *
     * <p>The engine hands the item to media3's {@code DefaultPreloadManager}: the container is parsed,
     * tracks are selected and a few seconds are buffered off screen, after which the prepared source is
     * queued right behind the playing item. Switching is then a one item seek — no re-prepare, no
     * decoder restart, no black frame — which is how the upstream player does 无感切集.</p>
     *
     * <p>Skipped when the episode needs a parse round trip, when the Windows host serves the stream
     * (it pre-transcodes the next episode instead) or when the URL belongs to an extractor, since those
     * hold exclusive native state that must not be touched by a background prepare.</p>
     *
     * @param startPositionMs where the episode starts playing after the intro is skipped; the
     *                        prepared range starts there so the switch lands on buffered data
     */
    private boolean startNextPreload(Episode next, Result cached, long startPositionMs) {
        if (!PreloadSetting.isSeamlessEnabled()) return false;
        if (!PreloadSetting.isEnabled() || isUseParse() || cached == null) return false;
        if (WindowsFetchSetting.isConfigured()) return false;
        String realUrl = cached.getRealUrl();
        if (Source.get().isExtractorUrl(realUrl)) return false;
        // Multi-part sources are a ConcatenatingMediaSource; preloading them ahead of the switch is
        // not supported by the pipeline, so let the ordinary path resolve them on demand.
        if (realUrl != null && realUrl.contains("***") && realUrl.contains("|||")) return false;
        // DRM sources preload like any other: the media item carries the licence (see PlaySpec.from)
        // and both the player and the preload manager build their DRM session from it. Inline
        // ClearKey key sets are answered locally by LocalClearKey.
        if (cached.getDrm() != null) Log.i(TAG, "media preload drm type=" + cached.getDrm().getType() + " episode=" + next.getName());
        PlaySpec spec = PlaySpec.from(cached, getHistoryKey(), PlayerManager.buildMetadata(mHistory.getVodName(), next.getName(), mHistory.getVodPic()));
        long start = Math.max(0, startPositionMs);
        if (!player().preload(spec, next.getUrl(), start)) return false;
        preloadedEpisode = next;
        preloadedFlag = getFlag().getFlag();
        preloadedStartMs = start;
        Log.i(TAG, "media preload queued episode=" + next.getName() + " start=" + start + " url=" + realUrl);
        return true;
    }

    /**
     * Switches onto the preloaded episode when the user picked exactly the one queued behind the
     * current item. The player keeps its surface and decoders, so this is a seek, not a restart.
     */
    private boolean playPreloaded() {
        Episode item = preloadedEpisode;
        if (item == null) return false;
        Episode target = getEpisode();
        if (target == null || !item.getUrl().equals(target.getUrl())) return false;
        if (preloadedFlag != null && !preloadedFlag.equals(getFlag().getFlag())) return false;
        long start = preloadedStartMs;
        // The seek position must be the one the source was prepared from, otherwise media3 drops the
        // prepared period and the switch is an ordinary re-buffer.
        if (!player().seekToPreloaded(item.getUrl(), start)) {
            resetPreloadState();
            return false;
        }
        Log.i(TAG, "seamless switch episode=" + item.getName() + " start=" + start);
        mBinding.control.title.setText(getString(R.string.detail_title, mBinding.name.getText(), item.getName()));
        mBinding.control.title.setSelected(true);
        return true;
    }

    /**
     * The player moved onto the preloaded episode: on its own when the previous one ended, or through
     * {@link #playPreloaded} when the viewer picked it. Only the episode-derived UI has to catch up —
     * selection, title, history and danmaku — playback itself already runs.
     */
    @Override
    protected void onFirstFrame() {
        if (refreshTransition != null) refreshTransition.firstFrame();
    }

    @Override
    protected void onPreloadTransition(boolean autoAdvance) {
        Episode episode = preloadedEpisode;
        if (episode == null) return;
        long startPositionMs = preloadedStartMs;
        resetPreloadState();
        Log.i(TAG, "preload transition episode=" + episode.getName() + " auto=" + autoAdvance);
        mFlagAdapter.toggle(episode);
        notifyItemChanged(mBinding.episode, mEpisodeAdapter);
        scrollToPosition(mBinding.episode, mEpisodeAdapter.getPosition());
        mBinding.control.title.setText(getString(R.string.detail_title, mBinding.name.getText(), episode.getName()));
        mBinding.control.title.setSelected(true);
        updateHistory(episode);
        // Playback consumed this snapshot; replaying the episode later must resolve it again.
        PreloadCache.get().remove(PreloadCache.key(getKey(), getFlag().getFlag(), episode.getUrl()));
        mediaPrecacheStarted = false;
        // The manual switch already seeked there; the automatic one landed on the very beginning, so
        // apply the intro skip the ordinary start would have applied.
        if (startPositionMs > 0 && player().getPosition() < startPositionMs) player().seekTo(startPositionMs);
        final String name = mHistory.getVodName();
        final String url = player().getUrl();
        if (DanmakuApi.canAutoLoad(url, name)) App.post(() -> {
            if (!episode.getName().equals(getEpisode().getName())) return;
            DanmakuApi.search(name, episode.getName(), url, danmaku -> {
                if (!episode.getName().equals(getEpisode().getName())) return;
                player().setDanmaku(danmaku);
            });
        });
        // A viewer who was not the one tapping still has to follow the episode change.
        if (autoAdvance && !partySwitching) App.post(() -> publishWatchPartyMedia("CHANGE_EPISODE"), 500);
        preloadNext(getFlag(), episode);
    }

    /** The engine could not prepare the queued episode: drop it and retry later or fall back. */
    @Override
    protected void onPreloadFailed(Object tag) {
        if (preloadedEpisode == null || !preloadedEpisode.getUrl().equals(tag)) return;
        Log.w(TAG, "preload failed episode=" + preloadedEpisode.getName());
        preloadedEpisode = null;
        preloadedFlag = null;
        preloadedStartMs = 0;
        preloadRetryAtMs = SystemClock.elapsedRealtime() + PRELOAD_ERROR_RETRY_MS;
    }

    /**
     * The preloaded URL had already expired when the switch happened (403/404). Everything about this
     * episode has to be redone the ordinary way: drop the resolver snapshot that carries the dead URL,
     * stop the player and resolve the episode again from the site.
     */
    @Override
    protected void onPreloadExpired() {
        if (mEpisodeAdapter == null || mEpisodeAdapter.isEmpty()) return;
        Episode episode = getEpisode();
        if (episode == null) return;
        Log.w(TAG, "preloaded url expired, re-resolving episode=" + episode.getName());
        resetPreloadState();
        mediaPrecacheStarted = false;
        PreloadCache.get().remove(PreloadCache.key(getKey(), getFlag().getFlag(), episode.getUrl()));
        NextEpisodePreloader.cancel();
        // A pending detail snapshot would otherwise start the same dead URL again once it lands.
        DetailPreloader.cancel();
        player().stop();
        player().clear();
        getPlayer(getFlag(), episode, true);
    }

    private void setPlayer(Result result) {
        if (isFinishing() || isDestroyed()) return;
        mQualityAdapter.addAll(result);
        setUseParse(result.shouldUseParse());
        StartupTrace.resolved(isUseParse() ? "parse" : "single", isUseParse());
        mBinding.swipeLayout.setRefreshing(false);
        setQualityVisible(result.getUrl().isMulti());
        result.getUrl().set(mQualityAdapter.getPosition());
        if (result.hasArtwork()) setArtwork(result.getArtwork());
        if (result.hasPosition()) mHistory.setPosition(result.getPosition());
        if (result.hasDesc()) setText(mBinding.content, 0, result.getDesc());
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
        if (item.isSelected()) {
            DetailPreloader.preload(getKey(), mFlagAdapter.getItems(), item, mHistory.getVodRemarks(), mHistory.getOpening(), getMark().isEmpty());
            return;
        }
        mFlagAdapter.setSelected(item);
        scrollToPosition(mBinding.flag, mFlagAdapter.getPosition());
        setEpisodeAdapter(item.getEpisodes());
        setQualityVisible(false);
        // Cloud-drive lines only fill their episode URLs once the line is selected, so this is the
        // first point where a preload has a real link to resolve.
        DetailPreloader.preload(getKey(), mFlagAdapter.getItems(), item, mHistory.getVodRemarks(), mHistory.getOpening(), getMark().isEmpty());
        seamless(item);
    }

    @Override
    public void onItemClick(Episode item) {
        if (!partySwitching && !allowWatchPartyControl()) return;
        if (shouldEnterFullscreen(item)) return;
        mFlagAdapter.toggle(item);
        notifyItemChanged(mBinding.episode, mEpisodeAdapter);
        scrollToPosition(mBinding.episode, mEpisodeAdapter.getPosition());
        if (isFullscreen()) Notify.show(getString(R.string.play_ready, item.getName()));
        onRefresh();
        if (!partySwitching) App.post(() -> publishWatchPartyMedia("CHANGE_EPISODE"), 500);
    }

    @Override
    public void onItemClick(Result result) {
        startPlayer(getHistoryKey(), result, isUseParse(), getSite().getTimeout(), buildMetadata());
    }

    @Override
    public void onItemClick(Vod item) {
        freezeQuickReorder();
        setAutoMode(false);
        getDetail(item);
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

    private void setEpisodeAdapter(List<Episode> items) {
        mBinding.control.action.episodes.setVisibility(items.size() < 2 ? View.GONE : View.VISIBLE);
        mBinding.control.next.setVisibility(items.size() < 2 ? View.GONE : View.VISIBLE);
        mBinding.control.prev.setVisibility(items.size() < 2 ? View.GONE : View.VISIBLE);
        mBinding.reverse.setVisibility(items.size() < 2 ? View.GONE : View.VISIBLE);
        mBinding.episode.setVisibility(items.isEmpty() ? View.GONE : View.VISIBLE);
        mBinding.more.setVisibility(items.size() < 10 ? View.GONE : View.VISIBLE);
        mEpisodeAdapter.addAll(items);
    }

    private void seamless(Flag flag) {
        Episode episode = flag.find(mHistory.getVodRemarks(), getMark().isEmpty());
        setQualityVisible(episode != null && episode.isSelected() && mQualityAdapter.getItemCount() > 1);
        if (episode == null || episode.isSelected()) return;
        mHistory.setVodRemarks(episode.getName());
        onItemClick(episode);
    }

    private void setQualityVisible(boolean visible) {
        mBinding.qualityText.setVisibility(visible ? View.VISIBLE : View.GONE);
        mBinding.quality.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    private void reverseEpisode(boolean scroll) {
        mFlagAdapter.reverse();
        setEpisodeAdapter(getFlag().getEpisodes());
        if (scroll) scrollToPosition(mBinding.episode, mEpisodeAdapter.getPosition());
    }

    private void onName() {
        String name = mBinding.name.getText().toString();
        Notify.show(getString(R.string.detail_search, name));
        initSearch(name, false);
    }

    private void onMore() {
        EpisodeGridDialog.create().reverse(mHistory.isRevSort()).episodes(mEpisodeAdapter.getItems()).show(this);
    }

    private void onActor() {
        mBinding.actor.setMaxLines(mBinding.actor.getMaxLines() == 1 ? Integer.MAX_VALUE : 1);
    }

    private void onDirector() {
        mBinding.director.setMaxLines(mBinding.director.getMaxLines() == 1 ? Integer.MAX_VALUE : 1);
    }

    private void onContent() {
        mBinding.content.setMaxLines(mBinding.content.getMaxLines() == 3 ? Integer.MAX_VALUE : 3);
    }

    private void onReverse() {
        mHistory.setRevSort(!mHistory.isRevSort());
        reverseEpisode(false);
    }

    private boolean onChange() {
        checkSearch(true);
        return true;
    }

    private boolean onCopy() {
        Util.copy(mBinding.content.getText().toString());
        return true;
    }

    private void onBack() {
        if (isFullscreen()) exitFullscreen();
        else finish();
    }

    private void onCast() {
        CastDialog.create().history(mHistory).video(new CastVideo(mBinding.name.getText().toString(), player().getUrl(), player().getPosition(), player().getHeaders())).fm(true).show(this);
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

    private void onInfo() {
        InfoDialog.create().title(mBinding.control.title.getText()).headers(player().getHeaders()).url(player().getUrl()).show(this);
    }

    private void onKeep() {
        Keep keep = Keep.find(getHistoryKey());
        Notify.show(keep != null ? R.string.keep_del : R.string.keep_add);
        if (keep != null) keep.delete();
        else createKeep();
        checkKeepImg();
    }

    private void checkPlay() {
        setR1Callback();
        if (player().isPlaying()) onPaused();
        else if (player().isEmpty()) onRefresh();
        else onPlay();
    }

    private void checkNext() {
        checkNext(true);
    }

    private void checkNext(boolean notify) {
        setR1Callback();
        Episode item = mEpisodeAdapter.getNext();
        if (!item.isSelected()) onItemClick(item);
        else if (notify) Notify.show(R.string.error_play_next);
    }

    private void checkPrev() {
        setR1Callback();
        Episode item = mEpisodeAdapter.getPrev();
        if (!item.isSelected()) onItemClick(item);
        else Notify.show(R.string.error_play_prev);
    }

    private void onSetting() {
        ControlDialog.create().parent(mBinding).history(mHistory).parse(isUseParse()).player(player()).show(this);
    }

    private void onLock() {
        setLock(!isLock());
        setRequestedOrientation(getLockOrient());
        mKeyDown.setLock(isLock());
        checkLockImg();
        showControl();
    }

    private void onRotate() {
        setR1Callback();
        setRotate(!isRotate());
        setRequestedOrientation(ResUtil.isLand(this) ? ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT : ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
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

    private void onDanmakuShow() {
        DanmakuSetting.putShow(!DanmakuSetting.isShow());
        checkDanmakuImg();
        showDanmaku();
    }

    private void onRepeat() {
        player().setRepeatOne(!player().isRepeatOne());
        mBinding.control.action.repeat.setSelected(player().isRepeatOne());
    }

    @Override
    public void onRepeatModeChanged(int repeatMode) {
        mBinding.control.action.repeat.setSelected(player().isRepeatOne());
    }

    private void onScale() {
        int index = getScale();
        String[] array = ResUtil.getStringArray(R.array.select_scale);
        if (mKeyDown.getScale() != 1.0f) mKeyDown.resetScale();
        else setScale(index == array.length - 1 ? 0 : ++index);
        setR1Callback();
    }

    private void onSpeed() {
        if (!allowWatchPartyControl()) return;
        mBinding.control.action.speed.setText(player().addSpeed());
        mHistory.setSpeed(player().getSpeed());
        setR1Callback();
    }

    private boolean onSpeedLong() {
        if (!allowWatchPartyControl()) return true;
        mBinding.control.action.speed.setText(player().toggleSpeed());
        mHistory.setSpeed(player().getSpeed());
        setR1Callback();
        return true;
    }

    private void onCommand() {
        CommandDialog.create().player(player()).onDismiss(this::setCommands).show(this);
    }

    /** 把保存过的播放指令渲染成控制栏按钮，点一下直接执行。 */
    private void setCommands() {
        ViewGroup container = mBinding.control.action.commands;
        if (container == null) return;
        container.removeAllViews();
        for (PlaybackCommand item : PlaybackCommand.read()) {
            TextView view = (TextView) LayoutInflater.from(this).inflate(R.layout.view_command_button, container, false);
            view.setText(item.getTitle());
            view.setOnClickListener(v -> runCommand(item));
            view.setOnLongClickListener(v -> {
                confirmDeleteCommand(item);
                return true;
            });
            container.addView(view);
        }
        container.setVisibility(container.getChildCount() == 0 ? View.GONE : View.VISIBLE);
    }

    private void runCommand(PlaybackCommand item) {
        if (player() == null) {
            Notify.show(R.string.command_unavailable);
            return;
        }
        ExoCommand.Result result = ExoCommand.execute(player(), item.getCommand());
        if (result == ExoCommand.Result.UNSUPPORTED) Notify.show(R.string.command_unsupported);
        else if (result == ExoCommand.Result.UNAVAILABLE) Notify.show(R.string.command_unavailable);
    }

    private void confirmDeleteCommand(PlaybackCommand item) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.command_delete)
                .setMessage(item.getTitle())
                .setNegativeButton(R.string.dialog_negative, null)
                .setPositiveButton(R.string.dialog_positive, (dialog, which) -> {
                    PlaybackCommand.delete(item.getId());
                    setCommands();
                })
                .show();
    }

    private void onReset() {
        if (isReplay()) onReplay();
        else onRefresh();
    }

    private void onReplay() {
        mHistory.setPosition(C.TIME_UNSET);
        if (player().isEmpty()) onRefresh();
        else refreshTransition().capture(() -> player().setMediaItem());
    }

    private void onRefresh() {
        saveHistory();
        // Seamless path: the next episode is already prepared inside the running player, so there is
        // nothing to stop and nothing to resolve.
        if (playPreloaded()) return;
        refreshTransition().capture(this::startRefresh);
    }

    /**
     * Snapshot-based page transition: the old stream's last frame has to be copied while it is still
     * on screen, so the stop/clear/start sequence runs as the copy completes.
     */
    private PlaybackRefreshTransition refreshTransition() {
        if (refreshTransition == null) refreshTransition = new PlaybackRefreshTransition(this, mBinding.video, getExoView());
        return refreshTransition;
    }

    private void startRefresh() {
        player().stop();
        player().clear();
        mClock.setCallback(null);
        if (mFlagAdapter.isEmpty()) return;
        if (mEpisodeAdapter.isEmpty()) return;
        getPlayer(getFlag(), getEpisode());
    }

    private boolean onResetToggle() {
        Setting.putReset(Math.abs(Setting.getReset() - 1));
        mBinding.control.action.reset.setText(ResUtil.getStringArray(R.array.select_reset)[Setting.getReset()]);
        return true;
    }

    private void onDecode() {
        mClock.setCallback(null);
        player().toggleDecode();
        setR1Callback();
        setDecode();
    }

    private void onEnding() {
        setR1Callback();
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
        // The mark is stored as "time left" and shared by every episode of the show, so it can be
        // set from any position - the tail window only gated the click, never the mark itself.
        // Everything from this point on counts as credits, so the tick below ends this episode as
        // soon as the mark is behind the playhead - exactly like reaching a mark set earlier.
        setEnding(remaining);
        Notify.show(getString(R.string.play_ed_marked, Util.timeMs(remaining)));
    }

    /**
     * Duration the 片头/片尾 marks are measured against. Some sources report nothing (live, still
     * parsing, or a stream that ignores range requests), so fall back to the last duration the
     * playback tick recorded - without it the marks silently refused to be set.
     */
    private long markDuration() {
        long duration = player().getDuration();
        if (duration <= 0 && mHistory != null) duration = mHistory.getDuration();
        return Math.max(0, duration);
    }

    private boolean onEndingReset() {
        setR1Callback();
        setEnding(0);
        endingFired = false;
        return true;
    }

    private void setEnding(long ending) {
        mHistory.setEnding(ending);
        mBinding.control.action.ending.setText(ending <= 0 ? getString(R.string.play_ed) : Util.timeMs(mHistory.getEnding()));
        PlaybackLog.add("mark-ed", "ending=" + ending + " dur=" + mHistory.getDuration() + " pos=" + mHistory.getPosition());
    }

    private void onOpening() {
        setR1Callback();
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

    private boolean onOpeningReset() {
        setR1Callback();
        setOpening(0);
        return true;
    }

    private void setOpening(long opening) {
        mHistory.setOpening(opening);
        mBinding.control.action.opening.setText(opening <= 0 ? getString(R.string.play_op) : Util.timeMs(mHistory.getOpening()));
    }

    private void onEpisodes() {
        EpisodeListDialog.create().episodes(mEpisodeAdapter.getItems()).show(this);
    }

    private void onChoose() {
        PlayerHelper.choose(this, player().getUrl(), player().getHeaders(), player().isVod(), player().getPosition(), mBinding.control.title.getText());
        setRedirect(true);
    }

    private boolean onTextLong() {
        if (!player().haveTrack(C.TRACK_TYPE_TEXT)) return false;
        onSubtitleClick();
        return true;
    }

    private boolean onActionTouch(View v, MotionEvent e) {
        setR1Callback();
        return false;
    }

    private void onSwipeRefresh() {
        if (mBinding.progressLayout.isEmpty()) getDetail();
        else onRefresh();
    }

    private boolean shouldEnterFullscreen(Episode item) {
        boolean enter = !isFullscreen() && item.isSelected();
        if (enter) enterFullscreen();
        return enter;
    }

    private void enterFullscreen() {
        if (isFullscreen()) return;
        setFullscreen(true);
        if (isLand() && !player().isPortrait()) setTransition();
        mBinding.video.setLayoutParams(new RelativeLayout.LayoutParams(RelativeLayout.LayoutParams.MATCH_PARENT, RelativeLayout.LayoutParams.MATCH_PARENT));
        setRequestedOrientation(player().isPortrait() ? ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT : ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        mBinding.control.title.setVisibility(View.VISIBLE);
        setRotate(player().isPortrait());
        mKeyDown.resetScale();
        App.post(mR3, 2000);
        hideControl();
    }

    private void exitFullscreen() {
        if (!isFullscreen()) return;
        setFullscreen(false);
        if (isLand() && !player().isPortrait()) setTransition();
        setRequestedOrientation(isPort() ? ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT : ActivityInfo.SCREEN_ORIENTATION_FULL_USER);
        mBinding.episode.postDelayed(() -> mBinding.episode.scrollToPosition(mEpisodeAdapter.getPosition()), 100);
        mBinding.control.title.setVisibility(View.INVISIBLE);
        mBinding.video.setLayoutParams(mFrameParams);
        mKeyDown.resetScale();
        App.post(mR3, 2000);
        setRotate(false);
        hideControl();
    }

    private void setTransition() {
        ChangeBounds transition = new ChangeBounds();
        transition.setDuration(150);
        ViewGroup parent = (ViewGroup) mBinding.video.getParent();
        TransitionManager.beginDelayedTransition(parent, transition);
    }

    private int getLockOrient() {
        if (isLock()) {
            return ResUtil.getScreenOrientation(this);
        } else if (isRotate()) {
            return ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT;
        } else if (isPort() && isAutoRotate()) {
            return ActivityInfo.SCREEN_ORIENTATION_FULL_USER;
        } else {
            return ResUtil.isLand(this) ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE : ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT;
        }
    }

    private void showProgress() {
        mBinding.progress.getRoot().setVisibility(View.VISIBLE);
        App.post(mR2, 0);
        hideError();
    }

    private void hideProgress() {
        mBinding.progress.getRoot().setVisibility(View.GONE);
        App.removeCallbacks(mR2);
        Traffic.reset();
    }

    private void showError(String text) {
        mBinding.widget.error.setVisibility(View.VISIBLE);
        mBinding.widget.error.setText(text);
        hideProgress();
    }

    private void hideError() {
        mBinding.widget.error.setVisibility(View.GONE);
        mBinding.widget.error.setText("");
    }

    private void showDanmaku() {
        player().setDanmakuEnabled(DanmakuSetting.isShow());
    }

    private void hideDanmaku() {
        player().setDanmakuEnabled(false);
    }

    private void showControl() {
        if (service() == null || isInPictureInPictureMode()) return;
        mBinding.control.danmaku.setVisibility(isLock() || !player().haveDanmaku() ? View.GONE : View.VISIBLE);
        mBinding.control.setting.setVisibility(mHistory == null || isFullscreen() ? View.GONE : View.VISIBLE);
        mBinding.control.right.rotate.setVisibility(isFullscreen() && !isLock() ? View.VISIBLE : View.GONE);
        mBinding.control.keep.setVisibility(mHistory == null || isFullscreen() ? View.GONE : View.VISIBLE);
        mBinding.control.parse.setVisibility(isFullscreen() && isUseParse() ? View.VISIBLE : View.GONE);
        mBinding.control.action.getRoot().setVisibility(isFullscreen() ? View.VISIBLE : View.GONE);
        mBinding.control.right.lock.setVisibility(isFullscreen() ? View.VISIBLE : View.GONE);
        mBinding.control.info.setVisibility(player().isEmpty() ? View.GONE : View.VISIBLE);
        mBinding.control.cast.setVisibility(player().isEmpty() ? View.GONE : View.VISIBLE);
        mBinding.control.center.setVisibility(isLock() ? View.GONE : View.VISIBLE);
        mBinding.control.bottom.setVisibility(isLock() ? View.GONE : View.VISIBLE);
        mBinding.control.back.setVisibility(isLock() ? View.GONE : View.VISIBLE);
        mBinding.control.top.setVisibility(isLock() ? View.GONE : View.VISIBLE);
        mBinding.control.getRoot().setVisibility(View.VISIBLE);
        setR1Callback();
    }

    private void hideControl() {
        mBinding.control.getRoot().setVisibility(View.GONE);
        App.removeCallbacks(mR1);
    }

    private void hideSheet() {
        getSupportFragmentManager().getFragments().stream().filter(fragment -> fragment instanceof BottomSheetDialogFragment).map(fragment -> (BottomSheetDialogFragment) fragment).forEach(BottomSheetDialogFragment::dismiss);
    }

    private void setTraffic() {
        Traffic.setSpeed(mBinding.progress.traffic);
        App.post(mR2, 1000);
    }

    private void setOrient() {
        if (isPort() && isAutoRotate()) setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_FULL_USER);
        if (isLand() && isAutoRotate()) setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE);
    }

    private void setR1Callback() {
        App.post(mR1, Constant.INTERVAL_HIDE);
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
        applyHistorySpeed();
        mHistory.setVodName(item.getName());
        setArtwork(item.getPic());
        setScale(getScale());
    }

    /**
     * Applies the saved playback speed once the player is available. A configuration-change
     * relaunch rebuilds the detail page before the playback service is bound again, so the speed
     * has to be retried from {@link #onServiceConnected()} instead of assuming a live player here.
     */
    private void applyHistorySpeed() {
        if (mHistory == null) return;
        PlayerManager player = player();
        if (player == null) return;
        mBinding.control.action.speed.setText(player.setSpeed(mHistory.getSpeed()));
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

    private void checkControl() {
        if (isVisible(mBinding.control.getRoot())) showControl();
    }

    private void checkKeepImg() {
        mBinding.control.keep.setImageResource(Keep.find(getHistoryKey()) == null ? R.drawable.ic_control_keep_off : R.drawable.ic_control_keep_on);
    }

    private void checkLockImg() {
        mBinding.control.right.lock.setImageResource(isLock() ? R.drawable.ic_control_lock_on : R.drawable.ic_control_lock_off);
    }

    private void checkDanmakuImg() {
        mBinding.control.danmaku.setImageResource(DanmakuSetting.isShow() ? R.drawable.ic_control_danmaku_on : R.drawable.ic_control_danmaku_off);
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
        if (name) mBinding.control.title.setText(item.getName());
        updateFlag(getFlag(), item.getFlags());
        if (pic) setArtwork(item.getPic());
        if (pic || name) setMetadata();
        if (pic || name) syncHistory();
        if (pic || name) updateKeep();
        if (id) updateNavigationKey();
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

        @Override
        public void onAudio() {
            moveTaskToBack(true);
            setAudioOnly(true);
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
        if (mFlagAdapter == null || mEpisodeAdapter == null || mFlagAdapter.isEmpty() || mEpisodeAdapter.isEmpty()) return null;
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

    /**
     * The watch-party panel only exists in the layouts that carry the tab strip. A layout variant
     * without it (an older tablet/wide-screen file, for example) must degrade to "no party UI"
     * instead of crashing the whole player with a null view from ViewBinding.
     */
    private boolean hasPartyPanel() {
        return mBinding.partyTabs != null && mBinding.partyPagerHost != null;
    }

    private void initPartyPanel() {
        if (!hasPartyPanel()) return;
        partyMicPermission = registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
            if (granted) WatchPartyManager.get().setMicrophoneEnabled(true);
            renderPartyPanel();
        });
        mBinding.partyTabs.addTab(mBinding.partyTabs.newTab().setText(R.string.party_tab_detail));
        mBinding.partyTabs.addTab(mBinding.partyTabs.newTab().setText(R.string.party_tab_chat));
        mBinding.partyTabs.addOnTabSelectedListener(new TabLayout.OnTabSelectedListener() {
            @Override public void onTabSelected(TabLayout.Tab tab) { showPartyTab(tab.getPosition() == 1); }
            @Override public void onTabUnselected(TabLayout.Tab tab) { }
            @Override public void onTabReselected(TabLayout.Tab tab) { if (tab.getPosition() == 1) renderPartyPanel(); }
        });
        mBinding.partySend.setOnClickListener(view -> sendPartyMessage());
        mBinding.partyChatInput.setOnEditorActionListener((view, actionId, event) -> {
            sendPartyMessage();
            return true;
        });
        // Focusing the input opens the keyboard; keep the field visible above it.
        mBinding.partyChatInput.setOnFocusChangeListener((view, focused) -> {
            if (focused) revealPartyChatInput();
        });
        mBinding.partyMic.setOnClickListener(view -> togglePartyMicrophone());
        mBinding.partyManage.setOnClickListener(view -> managePartyMembers());
        mBinding.partyMix.setOnClickListener(view -> PartyMixDialog.show(this));
        mBinding.partyRequestControl.setOnClickListener(view -> WatchPartyManager.get().requestControl());
        mBinding.partyMessages.setOnClickListener(view -> WatchPartyManager.get().markChatRead());
        showPartyTab(false);
    }

    private void showPartyTab(boolean chat) {
        if (mBinding.partyPagerHost == null) return;
        mBinding.partyPagerHost.setCurrentPage(chat ? 1 : 0, true);
        WatchPartyManager.get().setChatPanelVisible(chat);
        if (chat) {
            WatchPartyManager.get().markChatRead();
            renderPartyPanel();
        }
    }

    private void renderPartyPanel() {
        if (!hasPartyPanel()) return;
        WatchPartyManager party = WatchPartyManager.get();
        WatchPartyModels.Snapshot snapshot = party.getSnapshot();
        boolean joined = snapshot != null;
        mBinding.partyMic.setVisibility(joined ? View.VISIBLE : View.GONE);
        mBinding.partyManage.setVisibility(joined && party.isHost() ? View.VISIBLE : View.GONE);
        mBinding.partyMix.setVisibility(joined ? View.VISIBLE : View.GONE);
        mBinding.partyRequestControl.setVisibility(joined && !party.canControl() ? View.VISIBLE : View.GONE);
        mBinding.partyChatInput.setEnabled(joined);
        mBinding.partySend.setEnabled(joined);
        if (!joined) {
            mBinding.partyStatus.setText(R.string.party_not_joined);
            mBinding.partyMembers.setText("");
            mBinding.partyMessages.setText("");
            return;
        }
        String controller = participantName(snapshot.room.controllerId);
        mBinding.partyStatus.setText(party.isActiveController()
                ? getString(R.string.party_controller)
                : party.canControl() ? getString(R.string.party_can_control, controller) : getString(R.string.party_following, controller));
        boolean micOn = party.isMicrophoneEnabled();
        mBinding.partyMic.setImageResource(micOn ? R.drawable.ic_action_mic : R.drawable.ic_action_mic_off);
        mBinding.partyMic.setContentDescription(getString(micOn ? R.string.party_mute : R.string.party_unmute));
        mBinding.partyMic.setAlpha(micOn ? 1f : 0.5f);
        SpannableStringBuilder members = new SpannableStringBuilder(getString(R.string.party_members)).append(" (").append(String.valueOf(snapshot.participants.size())).append(")  ·  ").append(getString(R.string.party_members_hint)).append('\n');
        String self = party.getParticipantId();
        for (WatchPartyModels.Participant participant : snapshot.participants) {
            members.append(partySpeakers.contains(participant.id) ? "> " : "- ");
            int start = members.length();
            members.append(participant.nickname);
            int end = members.length();
            // The local user has no remote voice track, so only other members are clickable.
            if (!participant.id.equals(self)) members.setSpan(clickablePartyParticipant(participant), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            if (participant.id.equals(snapshot.room.hostId)) members.append(' ').append(getString(R.string.party_badge_host));
            if (participant.canControl && !participant.id.equals(snapshot.room.hostId)) members.append(' ').append(getString(R.string.party_badge_control));
            if (participant.id.equals(snapshot.room.controllerId)) members.append(' ').append(getString(R.string.party_badge_syncing));
            if (participant.micBlocked) members.append(' ').append(getString(R.string.party_badge_muted));
            members.append('\n');
        }
        mBinding.partyMembers.setText(members);
        mBinding.partyMembers.setMovementMethod(LinkMovementMethod.getInstance());
        mBinding.partyMembers.setHighlightColor(Color.TRANSPARENT);
        renderPartyMessages(snapshot.messages);
    }

    private void renderPartyMessages(List<WatchPartyModels.ChatMessage> messages) {
        StringBuilder text = new StringBuilder();
        if (messages == null) messages = List.of();
        // Keep every retained message in the pane; the pane itself scrolls so older lines stay reachable.
        boolean atBottom = partyMessagesAtBottom();
        java.text.DateFormat format = android.text.format.DateFormat.getTimeFormat(this);
        for (WatchPartyModels.ChatMessage message : messages) {
            text.append(format.format(new Date(message.createdAt))).append(' ').append(message.nickname).append(": ").append(message.text).append('\n');
        }
        mBinding.partyMessages.setText(text.toString().trim());
        if (atBottom) scrollPartyMessagesToBottom();
    }

    /** True when the chat pane is scrolled to (or near) the newest message. */
    private boolean partyMessagesAtBottom() {
        View child = mBinding.partyMessagesScroll.getChildAt(0);
        if (child == null) return true;
        int slack = (int) (getResources().getDisplayMetrics().density * 4f);
        return child.getBottom() - mBinding.partyMessagesScroll.getHeight() - mBinding.partyMessagesScroll.getScrollY() <= slack;
    }

    private void scrollPartyMessagesToBottom() {
        // Avoid fullScroll here as well: the selectable message TextView is focusable, and
        // fullScroll would move focus to it (and away from the chat input) on every render.
        mBinding.partyMessagesScroll.post(() -> mBinding.partyMessagesScroll.scrollTo(0, Integer.MAX_VALUE));
    }

    private String participantName(String id) {
        for (WatchPartyModels.Participant participant : WatchPartyManager.get().participants()) {
            if (participant.id.equals(id)) return participant.nickname;
        }
        return id;
    }

    private void sendPartyMessage() {
        String message = mBinding.partyChatInput.getText() == null ? "" : mBinding.partyChatInput.getText().toString().trim();
        if (message.isEmpty()) return;
        mBinding.partySend.setEnabled(false);
        WatchPartyManager.get().sendChat(message, success -> {
            mBinding.partySend.setEnabled(true);
            if (success) {
                mBinding.partyChatInput.setText("");
                renderPartyPanel();
            }
        });
    }

    private void togglePartyMicrophone() {
        WatchPartyManager party = WatchPartyManager.get();
        if (party.isMicrophoneEnabled()) {
            party.setMicrophoneEnabled(false);
            renderPartyPanel();
            return;
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            party.setMicrophoneEnabled(true);
            renderPartyPanel();
        } else {
            partyMicPermission.launch(Manifest.permission.RECORD_AUDIO);
        }
    }

    private void managePartyMembers() {
        WatchPartyManager party = WatchPartyManager.get();
        if (!party.isHost()) return;
        List<WatchPartyModels.Participant> participants = new ArrayList<>();
        for (WatchPartyModels.Participant participant : party.participants()) {
            if (!participant.id.equals(party.getParticipantId())) participants.add(participant);
        }
        if (participants.isEmpty()) return;
        String[] names = participants.stream().map(participant -> participant.nickname).toArray(String[]::new);
        new MaterialAlertDialogBuilder(this).setTitle(R.string.party_members).setItems(names, (dialog, which) -> managePartyMember(participants.get(which))).show();
    }

    private void managePartyMember(WatchPartyModels.Participant participant) {
        String[] actions = {
                getString(participant.canControl ? R.string.party_revoke_control : R.string.party_grant_control),
                getString(participant.micBlocked ? R.string.party_allow_mic : R.string.party_block_mic),
                getString(R.string.party_kick)
        };
        new MaterialAlertDialogBuilder(this).setTitle(participant.nickname).setItems(actions, (dialog, which) -> {
            WatchPartyManager party = WatchPartyManager.get();
            if (which == 0) party.setPlaybackControl(participant.id, !participant.canControl);
            else if (which == 1) party.moderate(participant.id, participant.micBlocked ? "allow_mic" : "block_mic");
            else party.moderate(participant.id, "kick");
        }).show();
    }

    private ClickableSpan clickablePartyParticipant(WatchPartyModels.Participant participant) {
        return new ClickableSpan() {
            @Override
            public void onClick(@NonNull View widget) {
                showPartyRemoteVolume(participant);
            }

            @Override
            public void updateDrawState(@NonNull TextPaint ds) {
                super.updateDrawState(ds);
                ds.setColor(ds.linkColor);
                ds.setUnderlineText(true);
            }
        };
    }

    /** Opens the per-participant remote voice volume slider (0-200%) from the member list. */
    private void showPartyRemoteVolume(WatchPartyModels.Participant participant) {
        DialogPartyVolumeBinding volume = DialogPartyVolumeBinding.inflate(getLayoutInflater());
        int percent = Math.round(WatchPartyManager.get().getRemoteVolume(participant.id) * 100f);
        volume.volume.setValue(percent);
        volume.volumeValue.setText(getString(R.string.party_remote_volume_value, percent));
        volume.volume.addOnChangeListener((slider, value, fromUser) -> {
            int current = Math.round(value);
            volume.volumeValue.setText(getString(R.string.party_remote_volume_value, current));
            if (fromUser) WatchPartyManager.get().setRemoteVolume(participant.id, value / 100f);
        });
        new MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.party_remote_volume, participant.nickname))
                .setView(volume.getRoot())
                .setNegativeButton(R.string.party_remote_volume_reset, (dialog, which) -> WatchPartyManager.get().setRemoteVolume(participant.id, WatchPartyRemoteVolume.DEFAULT))
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    @Override
    public void onSessionChanged(WatchPartyModels.Snapshot snapshot) {
        super.onSessionChanged(snapshot);
        renderPartyPanel();
    }

    @Override
    public void onChat(WatchPartyModels.ChatMessage message) {
        super.onChat(message);
        renderPartyPanel();
    }

    @Override
    public void onMicrophoneChanged(boolean enabled) {
        renderPartyPanel();
    }

    @Override
    public void onActiveSpeakers(List<String> participantIds) {
        super.onActiveSpeakers(participantIds);
        partySpeakers.clear();
        partySpeakers.addAll(participantIds);
        renderPartyPanel();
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
        if (!detailsReady && (mFlagAdapter == null || mFlagAdapter.isEmpty())) return true;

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
            else if (mEpisodeAdapter.isEmpty()) setEpisodeAdapter(targetFlag.getEpisodes());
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
        // A new media item replaces whatever was queued behind the previous one.
        resetPreloadState();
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
        resetPreloadState();
        mBinding.swipeLayout.setEnabled(true);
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
                checkControl();
                player().reset();
                break;
            case Player.STATE_ENDED:
                checkEnded(true);
                updatePlayControl(false);
                break;
        }
    }

    @Override
    protected void onPlayingChanged(boolean isPlaying) {
        // At STATE_ENDED playback is neither playing nor paused, so the caller passes the state in.
        if (isPlaying || isPaused()) updatePlayControl(isPlaying);
    }

    private void updatePlayControl(boolean isPlaying) {
        mPiP.update(this, isPlaying);
        mBinding.control.play.setImageResource(isPlaying ? androidx.media3.ui.R.drawable.exo_icon_pause : androidx.media3.ui.R.drawable.exo_icon_play);
    }

    @Override
    protected void onSizeChanged(VideoSize size) {
        changeHeight();
        checkOrientation();
    }

    @Override
    public void onSubtitleClick() {
        SubtitleSettingDialog.create().view(mBinding.exo.getSubtitleView()).player(player()).show(this);
        hideControl();
    }

    @Override
    public void onTimeChanged(long time) {
        // Clock swallows every exception from this callback, so a fault in one tick silently kills
        // the credits check for the rest of the episode. Surface it in the playback log instead.
        try {
            tick(time);
        } catch (Throwable e) {
            reportTickError(e);
        }
    }

    private void tick(long time) {
        if (!isOwner()) {
            probeTick(-1, -1, "not-owner");
            return;
        }
        mHistory.setCreateTime(time);
        long position = player().getPosition();
        mHistory.setPosition(position);
        // A stream that reports nothing for a tick must not erase the duration the credits mark is
        // measured against: once it reads 0 the jump silently stops working for the rest of the
        // episode, which is exactly how an intermittent "credits skip sometimes misses" looks.
        long reported = player().getDuration();
        if (reported > 0) mHistory.setDuration(reported);
        long duration = mHistory.getDuration();
        probeTick(position, duration, "");
        // A source-provided intro/credits segment wins over the manual opening/ending marks.
        if (skipSegment(position, duration)) return;
        if (mHistory.canSave() && mHistory.canSync()) syncHistory();
        // The credits decision runs before the preload pipeline and must not depend on it: a fault
        // in preloading used to abort the whole tick before the check, which disabled 自动跳片尾 for
        // the rest of the episode without a trace.
        if (checkEnding(position, duration)) return;
        try {
            maybePreloadNext();
            maybePrecacheNext(position, duration);
        } catch (Throwable e) {
            reportTickError(e);
        }
    }

    /** Throttled heartbeat: release builds strip Log.*, so the playback log carries the evidence. */
    private void probeTick(long position, long duration, String note) {
        long now = SystemClock.elapsedRealtime();
        if (tickProbed && now - tickProbeAt < ENDING_PROBE_STEP_MS) return;
        tickProbed = true;
        tickProbeAt = now;
        PlaybackLog.add("tick", "pos=" + position + " dur=" + duration + " mark=" + mHistory.getEnding() + (note.isEmpty() ? "" : " " + note));
    }

    private void reportTickError(Throwable e) {
        long now = SystemClock.elapsedRealtime();
        if (now - tickErrorAt < 5000) return;
        tickErrorAt = now;
        PlaybackLog.add("tick-error", e.getClass().getSimpleName() + ": " + e.getMessage());
    }

    /**
     * Ends the episode when playback reaches the credits mark - once per pass, then re-arms as soon
     * as playback is behind the mark again. The guard is position based on purpose: the seamless
     * preload switch moves to the next episode inside the player without going through the episode
     * list, so anything keyed on the episode number would leak into every following episode and the
     * credits would only ever be skipped in an episode the viewer picked by hand.
     */
    private boolean checkEnding(long position, long duration) {
        long ending = mHistory.getEnding();
        if (ending <= 0 || duration <= 0) return false;
        if (ending + position < duration) {
            endingFired = false;
            return false;
        }
        if (endingFired) return false;
        endingFired = true;
        Episode next = mEpisodeAdapter.getNext();
        String detail = "pos=" + position + " dur=" + duration + " mark=" + ending + " next=" + next.getName() + " sel=" + next.isSelected() + " current=" + getEpisode().getName();
        Log.i(TAG, "credits reached " + detail);
        PlaybackLog.add("credits-hit", detail);
        checkEnded(false);
        return true;
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onCastEvent(CastEvent event) {
        if (isRedirect()) return;
        ReceiveDialog.create().event(event).show(this);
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

    /** Restores the saved progress; a position at/after the end restarts the episode instead. */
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
            Log.w(TAG, "windows fetch: re-resolving the source failed: " + e.getMessage());
            return result;
        }
    }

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

    private void checkOrientation() {
        if (isFullscreen() && !isRotate() && player().isPortrait()) {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT);
            setRotate(true);
        } else if (isFullscreen() && isRotate() && player().isLandscape()) {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE);
            setRotate(false);
        }
    }

    private void changeHeight() {
        if (isLand() || isFullscreen() || isInPictureInPictureMode()) return;
        int videoWidth = player().getVideoWidth();
        int videoHeight = player().getVideoHeight();
        if (videoWidth == 0 || videoHeight == 0) return;
        int viewWidth = ResUtil.getScreenWidth();
        int minHeight = ResUtil.dp2px(150);
        int maxHeight = ResUtil.getScreenHeight() / 2;
        int calculated = (int) (viewWidth * ((float) videoHeight / videoWidth));
        int finalHeight = Math.max(minHeight, Math.min(maxHeight, calculated));
        if (finalHeight == mBinding.video.getHeight()) return;
        if (mAnimator.isRunning()) mAnimator.cancel();
        mAnimator.setIntValues(mBinding.video.getHeight(), finalHeight);
        mAnimator.setDuration(300);
        mAnimator.start();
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
        if (mParseAdapter.isEmpty()) return;
        setParse(mParseAdapter.first());
    }

    private void checkFlag() {
        int position = isGone(mBinding.flag) ? -1 : mFlagAdapter.getPosition();
        if (position == mFlagAdapter.getItemCount() - 1) checkSearch(false);
        else nextFlag(position);
    }

    private void checkSearch(boolean force) {
        if (mQuickAdapter.isEmpty()) initSearch(mBinding.name.getText().toString(), true);
        else if (isAutoMode() || force) nextSite();
    }

    private void initSearch(String keyword, boolean auto) {
        setAutoMode(auto);
        setInitAuto(auto);
        startSearch(keyword);
    }

    private boolean isPass(Site item) {
        if (isAutoMode() && !item.isChangeable()) return false;
        return item.isSearchable();
    }

    private void startSearch(String keyword) {
        mQuickAdapter.clear();
        mQuickReorderGate.reset();
        VodStreamProbe.cancel();
        App.removeCallbacks(mQuickReorderTask);
        List<Site> sites = new ArrayList<>();
        for (Site item : VodConfig.get().getSites()) if (isPass(item)) sites.add(item);
        mViewModel.searchContent(sites, keyword, true);
    }

    private void setSearch(Result result) {
        List<Vod> items = result.getList();
        items.removeIf(this::mismatch);
        mBinding.quick.setVisibility(View.VISIBLE);
        mBinding.quickSort.setVisibility(View.VISIBLE);
        updateQuickSortText();
        mQuickAdapter.addAll(items);
        if (!items.isEmpty()) {
            mQuickReorderGate.onListChanged();
            scheduleQuickReorder();
            // Measures quality and speed per alternative; the list is re-sorted once they land.
            VodStreamProbe.probe(items, this::onStreamProbeSettled);
        }
        if (isInitAuto()) nextSite();
        if (items.isEmpty()) return;
        App.removeCallbacks(mR4);
    }

    /** Restarts the quiet timer; the 站源 list is only re-sorted once alternatives stop arriving. */
    private void scheduleQuickReorder() {
        App.removeCallbacks(mQuickReorderTask);
        App.post(mQuickReorderTask, QUICK_REORDER_QUIET_MS);
    }

    /** A CDN probe settled: try one more reorder (the gate still bounds it and a touch freezes it). */
    private void onStreamProbeSettled() {
        scheduleQuickReorder();
    }

    /** A touch on the 站源 list freezes its order so a tap can never land on a card that just moved. */
    private void freezeQuickReorder() {
        mQuickReorderGate.freeze();
        App.removeCallbacks(mQuickReorderTask);
    }

    /** Sorts the 站源 alternatives by the chosen mode, so the first card is the best pick. */
    private void reorderQuickSites() {
        if (mQuickReorderGate.isFrozen()) return;
        if (!mQuickReorderGate.canReorder()) {
            // A probe settled inside the anti-jump interval: wait it out instead of dropping the reorder.
            if (mQuickReorderGate.reorders() < QUICK_REORDER_MAX) scheduleQuickReorder();
            return;
        }
        mQuickReorderGate.onReordered();
        mQuickAdapter.sort(mQuickMode);
    }

    /** Quality, speed or the blend of both — the same choice the search screen offers. */
    private void showQuickSort() {
        SortModeDialog.show(this, mQuickMode, mode -> {
            if (mQuickMode == mode) return;
            mQuickMode = mode;
            Setting.putSearchSort(mode);
            updateQuickSortText();
            // An explicit choice outranks the anti-jump budget: the user asked for this order now.
            mQuickReorderGate.reset();
            mQuickAdapter.sort(mode);
        });
    }

    private void updateQuickSortText() {
        mBinding.quickSort.setText(getString(R.string.search_sort_button, SortModeDialog.label(mQuickMode)));
    }

    private boolean mismatch(Vod item) {
        if (getId().equals(item.getId())) return true;
        if (mBroken.contains(item.getId())) return true;
        String keyword = mBinding.name.getText().toString();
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
        if (mQuickAdapter.isEmpty()) return;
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

    @Override
    protected boolean onPlayPauseShortcut() {
        if (service() == null) return false;
        checkPlay();
        return true;
    }

    @Override
    protected boolean onFullscreenShortcut() {
        if (service() == null || player() == null) return false;
        // Locked playback is meant to ignore input, and the double tap honours that too.
        if (isLock()) return true;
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

    private boolean isFullscreen() {
        return fullscreen;
    }

    private void setFullscreen(boolean fullscreen) {
        Util.toggleFullscreen(this, this.fullscreen = fullscreen);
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

    public boolean isRotate() {
        return rotate;
    }

    public void setRotate(boolean rotate) {
        this.rotate = rotate;
        if (fullscreen && !rotate) setPadding(mBinding.control.getRoot());
        else noPadding(mBinding.control.getRoot());
    }

    private void notifyItemChanged(RecyclerView view, RecyclerView.Adapter<?> adapter) {
        view.post(() -> adapter.notifyItemRangeChanged(0, adapter.getItemCount()));
    }

    private void scrollToPosition(RecyclerView view, int position) {
        view.post(() -> view.scrollToPosition(position));
    }

    @Override
    public void onCasted() {
        player().stop();
    }

    @Override
    public void onScale(int tag) {
        mKeyDown.resetScale();
        setScale(tag);
    }

    @Override
    public void onParse(Parse item) {
        onItemClick(item);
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
        mBinding.control.action.speed.setText(player().setSpeed(mHistory.getSpeed()));
    }

    @Override
    public void onBright(int progress) {
        mBinding.widget.bright.setVisibility(View.VISIBLE);
        mBinding.widget.brightProgress.setProgress(progress);
        if (progress < 35) mBinding.widget.brightIcon.setImageResource(R.drawable.ic_widget_bright_low);
        else if (progress < 70) mBinding.widget.brightIcon.setImageResource(R.drawable.ic_widget_bright_medium);
        else mBinding.widget.brightIcon.setImageResource(R.drawable.ic_widget_bright_high);
    }

    @Override
    public void onVolume(int progress) {
        mBinding.widget.volume.setVisibility(View.VISIBLE);
        mBinding.widget.volumeProgress.setProgress(progress);
        if (progress < 35) mBinding.widget.volumeIcon.setImageResource(R.drawable.ic_widget_volume_low);
        else if (progress < 70) mBinding.widget.volumeIcon.setImageResource(R.drawable.ic_widget_volume_medium);
        else mBinding.widget.volumeIcon.setImageResource(R.drawable.ic_widget_volume_high);
    }

    @Override
    public void onFlingUp() {
        if (mEpisodeAdapter.getItemCount() == 1) onRefresh();
        else checkNext();
    }

    @Override
    public void onFlingDown() {
        if (mEpisodeAdapter.getItemCount() == 1) onRefresh();
        else checkPrev();
    }

    @Override
    public void onSeeking(long time) {
        mBinding.widget.action.setImageResource(time > 0 ? R.drawable.ic_widget_forward : R.drawable.ic_widget_rewind);
        mBinding.widget.time.setText(player().getPositionTime(time));
        mBinding.widget.seek.setVisibility(View.VISIBLE);
        hideProgress();
    }

    @Override
    public void onSeekEnd(long time) {
        if (!allowWatchPartyControl()) return;
        seekTo(time);
    }

    @Override
    public void onSingleTap() {
        if (isVisible(mBinding.control.getRoot())) hideControl();
        else showControl();
    }

    @Override
    public void onDoubleTap() {
        if (isLock()) return;
        if (!isFullscreen()) {
            enterFullscreen();
        } else if (player().isPlaying()) {
            showControl();
            onPaused();
        } else {
            hideControl();
            onPlay();
        }
    }

    @Override
    public void onTouchEnd() {
        mBinding.widget.seek.setVisibility(View.GONE);
        mBinding.widget.speed.setVisibility(View.GONE);
        mBinding.widget.bright.setVisibility(View.GONE);
        mBinding.widget.volume.setVisibility(View.GONE);
    }

    @Override
    public void onShare(CharSequence title) {
        PlayerHelper.share(this, player().getUrl(), player().getHeaders(), title);
        setRedirect(true);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode == RESULT_OK && requestCode == 1001) PlayerHelper.onExternalResult(data, service()::dispatchNext, controller()::seekTo);
    }

    @Override
    protected boolean enterPictureInPictureOnExit() {
        if (isFinishing() || isDestroyed() || isStop() || isInPictureInPictureMode()) return false;
        if (service() == null || !player().haveTrack(C.TRACK_TYPE_VIDEO) || PiP.noPiP()) return false;
        return mPiP.enter(this, player().getVideoWidth(), player().getVideoHeight(), getScale());
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (isRedirect()) return;
        if (isLock()) App.post(this::onLock, 500);
        if (service() != null && player().haveTrack(C.TRACK_TYPE_VIDEO)) mPiP.enter(this, player().getVideoWidth(), player().getVideoHeight(), getScale());
    }

    @Override
    public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode, @NonNull Configuration newConfig) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig);
        if (!isFullscreen()) setVideoView(isInPictureInPictureMode);
        if (isInPictureInPictureMode) {
            // Re-apply the remote actions when the window appears: playback may have started
            // before the media controller connected, so onPlayingChanged could have been missed.
            if (service() != null && player() != null) mPiP.update(this, player().getPlayer().isPlaying());
            hideControl();
            hideDanmaku();
            hideSheet();
        } else {
            showDanmaku();
            if (isStop()) finish();
        }
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (isAutoRotate() && isPort() && newConfig.orientation == Configuration.ORIENTATION_PORTRAIT && !isRotate() && !isLock()) exitFullscreen();
        if (isAutoRotate() && isPort() && newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE) enterFullscreen();
        if (isFullscreen()) Util.hideSystemUI(this);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (isFullscreen() && hasFocus) Util.hideSystemUI(this);
    }

    @Override
    protected void onStart() {
        super.onStart();
        mClock.stop().start();
        setAudioOnly(false);
        setStop(false);
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (PlayerSetting.isBackgroundOff()) mClock.stop();
        if (!isAudioOnly()) setStop(true);
    }

    @Override
    protected void onBackInvoked() {
        if (isVisible(mBinding.control.getRoot())) {
            hideControl();
        } else if (isFullscreen() && !isLock()) {
            exitFullscreen();
        } else if (!isLock()) {
            mViewModel.stopSearch();
            if (isTaskRoot()) startActivity(new Intent(this, HomeActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
            super.onBackInvoked();
        }
    }

    @Override
    protected void onDestroy() {
        if (refreshTransition != null) refreshTransition.cancel();
        mClock.release();
        saveHistory(true);
        // 退出播放是主流同步的关键上报节点：防抖推送本机历史到同步服务器
        ServerSync.scheduleAutoPush();
        Timer.get().reset();
        NextEpisodePreloader.cancel();
        MediaPrecache.cancel();
        VodStreamProbe.cancel();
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
