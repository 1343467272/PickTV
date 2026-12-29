package com.fongmi.android.tv.player;

import android.net.Uri;
import android.text.TextUtils;

import androidx.annotation.NonNull;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.MediaEdition;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.Tracks;
import androidx.media3.common.VideoSize;
import androidx.media3.ui.danmaku.DanmakuConfig;
import androidx.media3.ui.danmaku.DanmakuController;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.Constant;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.bean.Danmaku;
import com.fongmi.android.tv.bean.Drm;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Sub;
import com.fongmi.android.tv.bean.Track;
import com.fongmi.android.tv.impl.ParseCallback;
import com.fongmi.android.tv.node.AndroidNodeSourceManager;
import com.fongmi.android.tv.player.engine.ExoPlayerEngine;
import com.fongmi.android.tv.player.engine.PlaySpec;
import com.fongmi.android.tv.player.engine.PlayerEngine;
import com.fongmi.android.tv.setting.DanmakuSetting;
import com.fongmi.android.tv.setting.PlayerSetting;
import com.fongmi.android.tv.setting.PreloadSetting;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.ResUtil;
import com.fongmi.android.tv.utils.Util;
import com.fongmi.android.tv.utils.Task;
import com.fongmi.android.tv.ui.custom.RichDanmakuView;
import com.fongmi.android.tv.ui.custom.RichDanmakuParser;
import com.github.catvod.net.OkHttp;
import okhttp3.Response;
import com.google.common.net.HttpHeaders;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Map;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

public class PlayerManager implements ParseCallback {

    private final Runnable runnable;
    private final Callback callback;
    private DanmakuController danmakuController;
    private PlayerEngine engine;
    private VideoSize videoSize;
    private ParseJob parseJob;
    private PlaySpec spec;
    private Player player;
    private RichDanmakuView richDanmakuView;
    private final AtomicInteger richGeneration = new AtomicInteger();
    private Uri richDanmakuUri;
    private int richLoadedGeneration = -1;
    private boolean danmakuEnabled = true;
    private boolean richDanmakuActive;

    private boolean initTrack;
    private boolean nodePlayback;
    private int retry;
    private PendingPreload pendingPreload;
    private PendingPreload queuedPreload;
    /** Source-provided intro/recap/credits jumps; reset whenever a new episode is submitted. */
    private final SkipPolicy skipPolicy = new SkipPolicy();
    /** Last spec announced to {@link PlaybackLog}, so a sub/format change does not restart it. */
    private PlaySpec loggedSpec;
    /** Live rewind state for the current stream, null when the source offers no window. */
    private TimeshiftPlayback timeshift;
    /** True while the playing media came from the preload pipeline, so a 403 can be re-resolved. */
    private boolean preloadAdopted;

    public PlayerManager(Callback callback) {
        this.runnable = () -> callback.onError(ResUtil.getString(R.string.error_play_timeout));
        this.engine = new ExoPlayerEngine(PlayerEngine.HARD, listener);
        this.player = engine.getPlayer();
        this.callback = callback;
    }

    public void release() {
        OkHttp.cancel("rich-danmaku");
        releaseNodePlayback();
        player.removeListener(listener);
        App.removeCallbacks(runnable);
        clearPreload();
        releaseDanmakuController();
        if (richDanmakuView != null) richDanmakuView.setItems(null);
        richDanmakuView = null;
        richDanmakuUri = null;
        richLoadedGeneration = -1;
        richGeneration.incrementAndGet();
        if (engine == null) return;
        engine.release();
        engine = null;
        player = null;
    }

    public Player getPlayer() {
        return player;
    }

    public Tracks getCurrentTracks() {
        return engine.getCurrentTracks();
    }

    public List<MediaEdition> getCurrentMediaTitles() {
        return engine.getCurrentMediaTitles();
    }

    public MediaItem getCurrentMediaItem() {
        return player.getCurrentMediaItem();
    }

    public int getPlaybackState() {
        return player.getPlaybackState();
    }

    public boolean isPlaying() {
        return player.isPlaying();
    }

    public boolean isReleased() {
        return player == null;
    }

    public String getUrl() {
        return spec != null ? spec.getUrl() : null;
    }

    public String getKey() {
        return spec != null ? spec.getKey() : null;
    }

    public List<Danmaku> getDanmakus() {
        return spec != null ? spec.getDanmakus() : null;
    }

    /** Danmaku entry currently selected for this media (used by the save/search dialog). */
    public Danmaku getSelectedDanmaku() {
        return spec == null ? null : spec.getSelectedDanmaku();
    }

    public MediaMetadata getMetadata() {
        return spec != null ? spec.getMetadata() : null;
    }

    public Map<String, String> getHeaders() {
        return spec == null || spec.getHeaders() == null ? new HashMap<>() : spec.getHeaders();
    }

    /** Container hint of the current media item (e.g. HLS), or null when unknown. */
    public String getFormat() {
        return spec == null ? null : spec.getFormat();
    }

    /** DRM scheme of the current item, or null when the stream is unencrypted. */
    public Drm getDrm() {
        return spec == null ? null : spec.getDrm();
    }

    public float getSpeed() {
        return player.getPlaybackParameters().speed;
    }

    public boolean isEmpty() {
        return spec == null || TextUtils.isEmpty(spec.getUrl());
    }

    public boolean isPortrait() {
        return getVideoHeight() > getVideoWidth();
    }

    public boolean isLandscape() {
        return getVideoWidth() > getVideoHeight();
    }

    public boolean isLive() {
        return engine.isLive();
    }

    public boolean isVod() {
        return engine.isVod();
    }

    public boolean haveTrack(int type) {
        return engine.haveTrack(type);
    }

    public boolean haveTitle() {
        return engine.haveTitle();
    }

    public boolean haveDanmaku() {
        return spec != null && spec.getSelectedDanmaku() != null;
    }

    public boolean canSetOpening(long position, long duration) {
        return position > 0 && duration > 0 && position <= Constant.getOpEdLimit(duration);
    }

    public boolean canSetEnding(long position, long duration) {
        return position > 0 && duration > 0 && duration - position <= Constant.getOpEdLimit(duration);
    }

    /**
     * Source-provided skip intervals (opening / recap / ending) take precedence over the manual
     * opening/ending marks the user sets per series: they are per episode and already exact.
     *
     * @param position current playback position in milliseconds
     * @param duration episode duration in milliseconds, {@code <= 0} while unknown
     * @return the position to jump to when playback just entered such a segment, or {@code -1}
     */
    public long consumeSkipTarget(long position, long duration) {
        if (spec == null || !PlayerSetting.isSkipSegmentsEnabled()) return -1;
        return skipPolicy.target(spec.getSkips(), position, duration);
    }

    public int getVideoWidth() {
        return videoSize == null ? 0 : videoSize.width;
    }

    public int getVideoHeight() {
        return videoSize == null ? 0 : videoSize.height;
    }

    public long getPosition() {
        return player.getCurrentPosition();
    }

    public String getSizeText() {
        return (getVideoWidth() == 0 && getVideoHeight() == 0) ? "" : getVideoWidth() + " x " + getVideoHeight();
    }

    public String getSpeedText() {
        return String.format(Locale.getDefault(), "%.2f", getSpeed());
    }

    public String getDecodeText() {
        return engine.getDecodeText();
    }

    public String getPositionTime(long delta) {
        long time = Math.max(0, Math.min(getPosition() + delta, Math.max(0, getDuration())));
        return Util.timeMs(time);
    }

    public long getDuration() {
        return player.getDuration();
    }

    public String getDurationTime() {
        return Util.timeMs(Math.max(0, getDuration()));
    }

    public void setSub(Sub sub) {
        if (spec != null) spec.setSub(sub);
        setMediaItem();
    }

    public void setFormat(String format) {
        if (spec != null) spec.setFormat(format);
        setMediaItem();
    }

    public void setTitle(MediaEdition title) {
        player.selectEdition(title);
    }

    public static MediaMetadata buildMetadata(String title, String artist, String artUri) {
        Uri artwork = TextUtils.isEmpty(artUri) ? null : Uri.parse(artUri);
        return new MediaMetadata.Builder().setTitle(title).setArtist(artist).setArtworkUri(artwork).build();
    }

    public void setMetadata(MediaMetadata data) {
        if (spec != null) spec.setMetadata(data);
        engine.setMetadata(data);
    }

    public void setDanmakuController(DanmakuController controller) {
        releaseDanmakuController();
        danmakuController = controller;
        danmakuController.setOkHttpClient(OkHttp.player());
        danmakuController.setConfig(DanmakuSetting.getConfig());
        applyDanmakuRenderer();
    }

    public void setRichDanmakuView(RichDanmakuView view) {
        // Rebinding the same view (a repeated service connect) must not drop the loaded danmaku.
        if (richDanmakuView != view) {
            richDanmakuView = view;
            if (view != null) {
                view.setOnFirstFrameListener(() -> {
                    if (richDanmakuView != view || view.getVisibility() != android.view.View.VISIBLE) return;
                    richDanmakuActive = true;
                    applyDanmakuRenderer();
                });
                view.setItems(null);
            }
            richLoadedGeneration = -1;
        }
        refreshRichDanmakuConfig();
        applyDanmakuRenderer();
        ensureRichDanmakuLoaded();
    }

    public void setDanmakuConfig(DanmakuConfig config) {
        danmakuController.setConfig(config);
        refreshRichDanmakuConfig();
        applyDanmakuRenderer();
        ensureRichDanmakuLoaded();
    }

    public void setDanmakuEnabled(boolean enabled) {
        danmakuEnabled = enabled;
        applyDanmakuRenderer();
    }

    public void sendDanmaku(String text) {
        danmakuController.sendNow(text);
    }

    public String setSpeed(float speed) {
        if (!player.isCommandAvailable(Player.COMMAND_SET_SPEED_AND_PITCH)) return getSpeedText();
        player.setPlaybackParameters(player.getPlaybackParameters().withSpeed(speed));
        return getSpeedText();
    }

    public String addSpeed() {
        float speed = getSpeed();
        float addon = speed >= 2 ? 1f : 0.25f;
        speed = speed >= 5 ? 0.25f : Math.min(speed + addon, 5.0f);
        return setSpeed(speed);
    }

    public String addSpeed(float value) {
        return setSpeed(Math.min(getSpeed() + value, 5));
    }

    public String subSpeed(float value) {
        return setSpeed(Math.max(getSpeed() - value, 0.25f));
    }

    public String toggleSpeed() {
        return setSpeed(getSpeed() == 1 ? PlayerSetting.getSpeed() : 1);
    }

    public void setTrack(List<Track> tracks) {
        if (!tracks.isEmpty()) engine.setTrack(tracks);
    }

    public void play() {
        player.play();
    }

    public void pause() {
        player.pause();
    }

    public void stop() {
        clearPreload();
        player.stop();
        stopParse();
        releaseNodePlayback();
    }

    public void clearMediaItems() {
        player.clearMediaItems();
    }

    /**
     * True when the player has settled enough for a background preload to make sense: a second
     * stream cannot be prepared while the first one is still starting, and live has no "next".
     */
    public boolean canPreload() {
        return PreloadSetting.isEnabled() && engine != null && player != null && player.getPlaybackState() == Player.STATE_READY && !engine.isLive();
    }

    /**
     * Prepares the next episode off screen so switching to it does not pay for container parsing,
     * track selection and the first seconds of buffering on screen.
     *
     * @param tag             caller-owned identity (the episode URL) used to recognise the preloaded
     *                        item later
     * @param startPositionMs where the next episode starts playing (after the intro); the prepared
     *                        range starts there so the switch lands on already buffered data
     * @return true when preloading started; it may still fail later, which simply falls back to the
     * ordinary resolve-and-start path
     */
    public boolean preload(PlaySpec spec, Object tag, long startPositionMs) {
        if (spec == null || spec.getUrl() == null || tag == null || !canPreload()) return false;
        clearPreload();
        PendingPreload request = new PendingPreload(spec.checkUa(), tag);
        pendingPreload = request;
        if (engine.preload(request.spec(), Math.max(0, startPositionMs), () -> onPreloadReady(request), () -> onPreloadError(request))) return true;
        if (pendingPreload == request) pendingPreload = null;
        return false;
    }

    /**
     * Switches onto the preloaded item. The player keeps its instance, surface and decoders, so the
     * change looks like a seek rather than a new playback.
     *
     * @param positionMs the position the item was preloaded from (the seek must match it, see
     *                   {@link PlayerEngine#preload(PlaySpec, long, Runnable, Runnable)})
     * @return false when {@code tag} is not the item currently queued behind the playing one
     */
    public boolean seekToPreloaded(Object tag, long positionMs) {
        PendingPreload request = queuedPreload;
        if (request == null || !Objects.equals(request.tag(), tag)) return false;
        if (engine.seekToPreloaded(null, positionMs)) {
            App.removeCallbacks(runnable);
            return true;
        }
        clearPreload();
        return false;
    }

    public void clearPreload() {
        pendingPreload = null;
        queuedPreload = null;
        if (engine != null) engine.clearPreload();
    }

    private void onPreloadReady(PendingPreload request) {
        if (pendingPreload != request) return;
        pendingPreload = null;
        queuedPreload = request;
        PlaybackLog.add("preload", "ready");
    }

    private void onPreloadError(PendingPreload request) {
        boolean active = pendingPreload == request || queuedPreload == request;
        if (pendingPreload == request) pendingPreload = null;
        if (queuedPreload == request) queuedPreload = null;
        // A stale failure from a request the screen already replaced must not clear the new one.
        PlaybackLog.add("preload", "failed");
        if (active) callback.onPreloadFailed(request.tag());
    }

    public boolean isRepeatOne() {
        return engine.isRepeatOne();
    }

    public void setRepeatOne(boolean repeat) {
        engine.setRepeatOne(repeat);
    }

    public void seekTo(long time) {
        PlaybackLog.add("seek", "position=" + time);
        player.seekTo(time);
    }

    /** Whether the current live stream can be rewound through the source's time-shift template. */
    public boolean hasTimeshift() {
        if (timeshift == null || spec == null) return false;
        return timeshift.getConfig().isAvailable(System.currentTimeMillis());
    }

    /** How far behind live the current stream is, in milliseconds. */
    public long getTimeshiftDelayMs() {
        return timeshift == null ? 0 : timeshift.delayMs(getPosition(), System.currentTimeMillis());
    }

    /**
     * Rewinds live playback by re-opening the stream at an earlier instant. Live has no timeline,
     * so this replaces the media item; position 0 of the new request is {@code backMs} behind live.
     *
     * @return true when the stream was reopened, false when the source cannot serve that instant
     */
    public boolean timeshiftBack(long backMs) {
        if (!hasTimeshift() || spec == null || backMs <= 0) return false;
        PlaySpec replay = timeshift.back(backMs, System.currentTimeMillis());
        if (replay == null) return false;
        PlaybackLog.add("timeshift", "back=" + backMs);
        start(replay, Constant.TIMEOUT_PLAY);
        return true;
    }

    public long getTextOffsetMs() {
        if (player.isCommandAvailable(Player.COMMAND_GET_TEXT_OFFSET)) return player.getTextOffsetMs();
        return 0;
    }

    public void setTextOffsetMs(long offsetMs) {
        if (player.isCommandAvailable(Player.COMMAND_SET_TEXT_OFFSET)) player.setTextOffsetMs(offsetMs);
    }

    public long getAudioOffsetMs() {
        if (player.isCommandAvailable(Player.COMMAND_GET_AUDIO_OFFSET)) return player.getAudioOffsetMs();
        return 0;
    }

    public void setAudioOffsetMs(long offsetMs) {
        if (player.isCommandAvailable(Player.COMMAND_SET_AUDIO_OFFSET)) player.setAudioOffsetMs(offsetMs);
    }

    public void reset() {
        App.removeCallbacks(runnable);
        retry = 0;
    }

    public void clear() {
        releaseNodePlayback();
        spec = null;
    }

    public void resetTrack() {
        engine.resetTrack();
    }

    /** Applies output settings that can change on a running player (see the engine). */
    public void applyOutputSettings() {
        if (engine != null) engine.applyOutputSettings();
    }

    /** True when an output setting changed that only a rebuilt player can pick up. */
    public boolean needsRebuildForOutputSettings() {
        return engine != null && engine.needsRebuildForOutputSettings();
    }

    public void toggleDecode() {
        engine.setDecode(engine.isHard() ? PlayerEngine.SOFT : PlayerEngine.HARD);
        PlaybackLog.add("decode", engine.isHard() ? "hardware" : "software");
        rebuildPlayer();
        setMediaItem();
    }

    private void rebuildPlayer() {
        player = engine.rebuild(listener);
        callback.onPlayerRebuild(player);
    }

    public void browse(PlaySpec spec) {
        reset();
        clear();
        stopParse();
        start(spec, Constant.TIMEOUT_PLAY);
    }

    public void start(PlaySpec spec, long timeout) {
        this.spec = spec;
        updateNodePlayback(spec.getKey());
        setMediaItem(timeout);
    }

    public void parse(String key, Result result, boolean useParse, MediaMetadata metadata) {
        stopParse();
        spec = PlaySpec.fromParse(result, key, metadata);
        updateNodePlayback(key);
        parseJob = ParseJob.create(this).start(result, useParse);
    }

    private void updateNodePlayback(String key) {
        boolean next = key != null && key.startsWith("nodejs_");
        if (next == nodePlayback) return;
        if (next) AndroidNodeSourceManager.get().acquirePlayback();
        else AndroidNodeSourceManager.get().releasePlayback();
        nodePlayback = next;
    }

    private void releaseNodePlayback() {
        if (!nodePlayback) return;
        nodePlayback = false;
        AndroidNodeSourceManager.get().releasePlayback();
    }

    private void stopParse() {
        if (parseJob != null) parseJob.stop();
        parseJob = null;
    }

    public void setMediaItem() {
        setMediaItem(Constant.TIMEOUT_PLAY);
    }

    private void setMediaItem(long timeout) {
        if (spec == null || spec.getUrl() == null) return;
        // A new media item replaces whatever was queued behind the old one.
        clearPreload();
        skipPolicy.reset();
        if (spec != loggedSpec) {
            loggedSpec = spec;
            PlaybackLog.begin(spec.getMetadata() == null ? null : String.valueOf(spec.getMetadata().title), spec);
        }
        timeshift = TimeshiftPlayback.of(spec, System.currentTimeMillis());
        preloadAdopted = false;
        setDanmakus(spec.getDanmakus());
        engine.start(spec.checkUa());
        StartupTrace.submitted();
        App.post(runnable, timeout);
        callback.onPrepare();
        initTrack = false;
    }

    private void setDanmakus(List<Danmaku> items) {
        if (items == null || items.isEmpty()) {
            setDanmaku(null);
            return;
        }
        setDanmaku(items.get(0));
    }

    public void setDanmaku(Danmaku item) {
        if (danmakuController == null) return;
        if (spec != null) spec.selectDanmaku(item);
        syncDanmakuSource();
    }

    public void toggleDanmaku(Danmaku item) {
        if (danmakuController == null) return;
        if (spec != null) spec.toggleDanmaku(item);
        syncDanmakuSource();
    }

    public void addDanmaku(Danmaku item) {
        if (item == null || item.isEmpty()) return;
        if (spec != null) spec.addDanmaku(item);
    }

    private void syncDanmakuSource() {
        Danmaku item = spec == null ? null : spec.getSelectedDanmaku();
        Uri uri = item == null ? null : item.getUri();
        if (danmakuController == null) return;
        OkHttp.cancel("rich-danmaku");
        danmakuController.clearItems();
        int generation = richGeneration.incrementAndGet();
        richDanmakuActive = false;
        richLoadedGeneration = -1;
        richDanmakuUri = uri;
        if (richDanmakuView != null) richDanmakuView.setItems(null);
        applyDanmakuRenderer();
        if (uri != null) danmakuController.setDataSource(uri);
        loadRichDanmakuIfNeeded(uri, generation);
    }

    /**
     * The rich overlay is only ever needed with 高级弹幕特效 on; while it is off the standard
     * renderer paints the danmaku, so downloading/parsing the same source twice is wasted work.
     * When the switch is turned on later the source is fetched on demand from
     * {@link #ensureRichDanmakuLoaded()}.
     */
    private void loadRichDanmakuIfNeeded(Uri uri, int generation) {
        if (uri == null || richDanmakuView == null) return;
        if (!DanmakuSetting.isAdvancedEffectsEnabled()) return;
        if (richLoadedGeneration == generation) return;
        richLoadedGeneration = generation;
        loadRichDanmaku(uri, generation);
    }

    private void ensureRichDanmakuLoaded() {
        loadRichDanmakuIfNeeded(richDanmakuUri, richGeneration.get());
    }

    private void loadRichDanmaku(Uri uri, int generation) {
        Task.execute(() -> {
            try {
                ByteArrayOutputStream output = new ByteArrayOutputStream();
                if ("file".equalsIgnoreCase(uri.getScheme()) || "content".equalsIgnoreCase(uri.getScheme())) {
                    try (InputStream input = openDanmakuStream(uri)) {
                        if (input == null || !copyBounded(input, output)) return;
                    }
                } else {
                    try (Response response = OkHttp.newCall(uri.toString(), "rich-danmaku").execute()) {
                        if (!response.isSuccessful() || response.body() == null || response.body().contentLength() > 16 * 1024 * 1024) return;
                        if (!copyBounded(response.body().byteStream(), output)) return;
                    }
                }
                List<RichDanmakuView.Item> items = RichDanmakuParser.parse(output.toString(StandardCharsets.UTF_8.name()));
                App.post(() -> {
                    if (generation != richGeneration.get() || richDanmakuView == null) return;
                    richDanmakuActive = false;
                    richDanmakuView.setItems(items);
                    applyDanmakuRenderer();
                });
            } catch (Exception ignored) {
                // Rich overlay is optional; the normal DanmakuController remains active.
            }
        });
    }

    private void applyDanmakuRenderer() {
        boolean advanced = DanmakuSetting.isAdvancedEffectsEnabled();
        boolean rich = DanmakuRenderer.useRichOverlay(danmakuEnabled, advanced, richDanmakuActive);
        // The overlay may only run with 高级弹幕特效 on; it prepares frames at alpha 0 until its
        // first frame lands, then replaces the standard renderer. With the switch off the standard
        // (piliplus-style) renderer stays in charge.
        if (richDanmakuView != null) {
            richDanmakuView.setDanmakuActive(danmakuEnabled && advanced);
            richDanmakuView.setDanmakuVisible(rich);
        }
        if (danmakuController != null) danmakuController.setEnabled(DanmakuRenderer.useStandardRenderer(danmakuEnabled, advanced, richDanmakuActive));
    }

    private void refreshRichDanmakuConfig() {
        if (richDanmakuView == null) return;
        RichDanmakuView.EffectsConfig config = new RichDanmakuView.EffectsConfig();
        config.enabled = DanmakuSetting.isAdvancedEffectsEnabled();
        config.auto = DanmakuSetting.isAutoEffectsEnabled();
        config.randomColor = DanmakuSetting.isRandomColorEnabled();
        config.gradient = DanmakuSetting.isGradientEnabled();
        config.trail = DanmakuSetting.isTrailEnabled();
        config.badge = DanmakuSetting.isBadgeEnabled();
        config.bubble = DanmakuSetting.isBubbleEnabled();
        config.heart = DanmakuSetting.isFloatingHeartEnabled();
        config.textScale = DanmakuSetting.getTextScale();
        config.scrollAreaRatio = DanmakuSetting.getScrollAreaRatio();
        config.lineSpacing = DanmakuSetting.getLineSpacing();
        config.maxScrollLines = DanmakuSetting.getMaxScrollLines();
        config.maxTopLines = DanmakuSetting.getMaxTopLines();
        config.maxBottomLines = DanmakuSetting.getMaxBottomLines();
        config.allowOverlap = DanmakuSetting.isMassiveMode() || DanmakuSetting.getMaxOnScreen() > 100;
        richDanmakuView.setEffectsConfig(config);
        richDanmakuView.setMaxVisible(DanmakuSetting.getMaxOnScreen());
    }

    private InputStream openDanmakuStream(Uri uri) throws Exception {
        String scheme = uri.getScheme();
        if ("file".equalsIgnoreCase(scheme) || "content".equalsIgnoreCase(scheme)) {
            return App.get().getContentResolver().openInputStream(uri);
        }
        return null;
    }

    private boolean copyBounded(InputStream input, ByteArrayOutputStream output) throws Exception {
        byte[] buffer = new byte[16384];
        int read;
        int total = 0;
        while ((read = input.read(buffer)) != -1) {
            total += read;
            if (total > 16 * 1024 * 1024) return false;
            output.write(buffer, 0, read);
        }
        return true;
    }

    private void releaseDanmakuController() {
        if (danmakuController == null) return;
        danmakuController.release();
        danmakuController = null;
    }

    @Override
    public void onParseSuccess(Map<String, String> headers, String url, String from) {
        if (!TextUtils.isEmpty(from)) Notify.show(ResUtil.getString(R.string.parse_from, from));
        if (headers != null) headers.remove(HttpHeaders.RANGE);
        if (spec != null) spec.setHeaders(headers);
        if (spec != null) spec.setUrl(url);
        setMediaItem();
    }

    @Override
    public void onParseError() {
        callback.onError(ResUtil.getString(R.string.error_play_parse));
    }

    public interface Callback {

        void onPrepare();

        void onTracksChanged();

        void onTitlesChanged();

        /** The first frame of the current media item has been rendered after a (re)prepare. */
        default void onFirstFrame() {
        }

        void onError(String msg);

        void onPlayerRebuild(Player newPlayer);

        /**
         * Playback moved onto the preloaded episode; the UI must follow.
         *
         * @param autoAdvance true when the previous episode ended and playback continued on its own,
         *                    false when the screen switched deliberately (it already knows the item)
         */
        void onPreloadTransition(boolean autoAdvance);

        /** The preloaded URL turned out to be stale; the caller must resolve the episode again. */
        void onPreloadExpired();

        /**
         * Preparing the next episode failed (dead URL, unsupported container); the caller may retry
         * later or fall back to the ordinary resolve path.
         */
        default void onPreloadFailed(Object tag) {
        }
    }

    private record PendingPreload(PlaySpec spec, Object tag) {
    }

    private static String stateName(int state) {
        return switch (state) {
            case Player.STATE_IDLE -> "idle";
            case Player.STATE_BUFFERING -> "buffering";
            case Player.STATE_READY -> "ready";
            case Player.STATE_ENDED -> "ended";
            default -> String.valueOf(state);
        };
    }

    /** Compact stack of the failure cause, for the playback log (retraceable with mapping.txt). */
    private static String frames(PlaybackException e) {
        Throwable cause = e.getCause() == null ? e : e.getCause();
        StackTraceElement[] frames = cause.getStackTrace();
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < frames.length && i < 10; i++) {
            if (i > 0) builder.append(" <- ");
            builder.append(frames[i].getClassName()).append('.').append(frames[i].getMethodName()).append(':').append(frames[i].getLineNumber());
        }
        return builder.toString();
    }

    private final Player.Listener listener = new Player.Listener() {

        @Override
        public void onPositionDiscontinuity(@NonNull Player.PositionInfo oldPosition, @NonNull Player.PositionInfo newPosition, int reason) {
            PendingPreload request = queuedPreload;
            if (request == null || newPosition.mediaItem == null) return;
            PlaySpec next = engine.takePreloaded(newPosition.mediaItem);
            if (next == null) return;
            queuedPreload = null;
            spec = next;
            preloadAdopted = true;
            initTrack = false;
            // The preloaded spec carries this episode's own danmaku list; rebinding it here keeps the
            // overlay from showing the previous episode's comments.
            setDanmakus(next.getDanmakus());
            App.removeCallbacks(runnable);
            callback.onPreloadTransition(reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION);
        }

        @Override
        public void onPlaybackStateChanged(int state) {
            if (state != Player.STATE_IDLE) App.removeCallbacks(runnable);
            if (state == Player.STATE_READY) StartupTrace.ready();
            PlaybackLog.add("state", stateName(state));
        }

        @Override
        public void onRenderedFirstFrame() {
            StartupTrace.firstFrame();
            PlaybackLog.add("first-frame", null);
            callback.onFirstFrame();
        }

        @Override
        public void onVideoSizeChanged(@NonNull VideoSize size) {
            videoSize = size;
        }

        @Override
        public void onTracksChanged(@NonNull Tracks tracks) {
            if (tracks.isEmpty() || initTrack) return;
            PlaybackLog.add("tracks", "groups=" + tracks.getGroups().size());
            setTrack(Track.find(getKey()));
            callback.onTracksChanged();
            initTrack = true;
        }

        @Override
        public void onMediaEditionsChanged(@NonNull List<MediaEdition> titles) {
            callback.onTitlesChanged();
        }

        @Override
        public void onPlayerError(@NonNull PlaybackException e) {
            // The message carries the actual runtime-check text; the code name alone never says why.
            // An unexpected runtime error has no message at all, so the frames are the only lead -
            // release builds are obfuscated, but mapping.txt from the same build retraces them.
            PlaybackLog.add("error", e.getErrorCodeName() + " " + e.getClass().getSimpleName() + " msg=" + e.getMessage() + " cause=" + (e.getCause() == null ? "" : e.getCause()) + " at=" + frames(e));
            // A preloaded episode keeps the URL signed while the previous one played; once that URL
            // expires the site has to be asked again. Only the first failure of an adopted episode is
            // turned into a re-resolve, so a stream that is really broken still ends as an error.
            if (preloadAdopted && PreloadFallback.isStale(e.errorCode)) {
                preloadAdopted = false;
                clearPreload();
                callback.onPreloadExpired();
                return;
            }
            PlayerEngine.ErrorAction action = engine.handleError(e);
            if (action == PlayerEngine.ErrorAction.RECOVERED) {
                setDanmakus(spec.getDanmakus());
            } else if (action == PlayerEngine.ErrorAction.FATAL) {
                StartupTrace.fail("error");
                Task.execute(PlaybackLog::writeFile);
                callback.onError(engine.getErrorMessage(e));
            } else if (++retry > 1) {
                StartupTrace.fail("error");
                Task.execute(PlaybackLog::writeFile);
                callback.onError(engine.getErrorMessage(e));
            } else {
                toggleDecode();
            }
        }
    };
}
