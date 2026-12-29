package com.fongmi.android.tv.ui.activity;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Intent;
import android.content.res.Configuration;
import android.content.ServiceConnection;
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;
import android.util.Log;
import android.view.KeyEvent;
import android.view.WindowManager;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.exoplayer.drm.FrameworkMediaDrm;
import androidx.media3.session.MediaController;
import androidx.media3.session.SessionToken;
import androidx.media3.ui.PlayerView;
import androidx.media3.ui.SubtitleView;
import com.fongmi.android.tv.ui.custom.RichDanmakuView;
import com.fongmi.android.tv.player.subtitle.AssSubtitleView;
import com.fongmi.android.tv.player.subtitle.AssSubtitleSession;
import com.fongmi.android.tv.player.subtitle.AssSubtitleRenderer;
import com.fongmi.android.tv.player.subtitle.AssSubtitleSupport;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.player.WindowsFetchClient;
import com.fongmi.android.tv.player.WindowsStreamOverlay;
import com.fongmi.android.tv.player.PlayerManager;
import com.fongmi.android.tv.player.Preconnect;
import com.fongmi.android.tv.player.engine.PlaySpec;
import com.fongmi.android.tv.player.exo.ExoUtil;
import com.fongmi.android.tv.player.exo.TrackUtil;
import com.fongmi.android.tv.player.PlayerHelper;
import com.fongmi.android.tv.service.PlaybackService;
import com.fongmi.android.tv.service.PlaybackServiceConnection;
import com.fongmi.android.tv.setting.PlayerSetting;
import com.fongmi.android.tv.setting.DanmakuSetting;
import com.fongmi.android.tv.setting.SubtitleSetting;
import com.fongmi.android.tv.setting.WindowsFetchSetting;
import com.fongmi.android.tv.bean.Sub;
import com.fongmi.android.tv.player.subtitle.DualTextTrackSelector;
import com.fongmi.android.tv.player.subtitle.ExternalFont;
import com.fongmi.android.tv.player.subtitle.SecondaryTextOutput;
import com.fongmi.android.tv.player.subtitle.SubtitleConverter;
import com.fongmi.android.tv.ui.base.BaseActivity;
import com.fongmi.android.tv.ui.custom.CustomSeekView;
import com.fongmi.android.tv.utils.ResUtil;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.SubtitleArchive;
import com.fongmi.android.tv.utils.Task;
import com.fongmi.android.tv.watchparty.WatchPartyManager;
import com.fongmi.android.tv.watchparty.WatchPartyMix;
import com.fongmi.android.tv.watchparty.WatchPartyChatOverlay;
import com.fongmi.android.tv.watchparty.WatchPartyChatPopupPolicy;
import com.fongmi.android.tv.watchparty.WatchPartyModels;
import com.fongmi.android.tv.watchparty.WatchPartyPlaybackCoordinator;
import com.fongmi.android.tv.watchparty.WatchPartyPublishPolicy;
import com.fongmi.android.tv.watchparty.WatchPartySetting;
import com.google.common.util.concurrent.ListenableFuture;

import java.lang.ref.WeakReference;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

public abstract class PlaybackActivity extends BaseActivity implements MediaController.Listener, Player.Listener, ServiceConnection, WatchPartyManager.Listener {

    public static final String EXTRA_PARTY_INVITE = "watch_party_invite";
    /** How often the active controller publishes a low-latency playback snapshot. */
    private static final long PARTY_SNAPSHOT_INTERVAL_MS = 1500;
    /** How far the movie audio is dipped while a member speaks (ducking). */
    private static final float PARTY_DUCK_FACTOR = 0.35f;
    private static WeakReference<PlaybackActivity> latestActivity = new WeakReference<>(null);

    private ListenableFuture<MediaController> mControllerFuture;
    private MediaController mController;
    private WindowsStreamOverlay windowsOverlay;
    private PlaybackService mService;
    /** Idempotent binding to the playback service; re-delivers the binder instead of re-binding. */
    private PlaybackServiceConnection connection;
    private boolean audioOnly;
    private boolean redirect;
    private boolean stop;
    private boolean lock;
    /** Set when the activity leaves PiP; onResume clears it for expansion, onStop acts on dismissal. */
    private boolean pipDismissed;
    /** True while finishing because the PiP window was closed, so finish() must not re-enter PiP. */
    private boolean pipExitPending;
    /** Key taken as a shortcut, so its release can be swallowed with the press. */
    private int shortcutKey = KeyEvent.KEYCODE_UNKNOWN;
    private final WatchPartyPlaybackCoordinator partyCoordinator = new WatchPartyPlaybackCoordinator();
    private final WatchPartyPlaybackCoordinator.Player partyPlayer = new WatchPartyPlaybackCoordinator.Player() {
        @Override public long position() { return player().getPosition(); }
        @Override public boolean isPlaying() { return player().getPlayer().getPlayWhenReady(); }
        @Override public float speed() { return player().getSpeed(); }
        @Override public void seekTo(long positionMs) { player().seekTo(positionMs); }
        @Override public void setSpeed(float speed) { player().setSpeed(speed); }
        @Override public void play() { player().play(); }
        @Override public void pause() { player().pause(); }
    };
    private final Runnable partySnapshot = this::sendPartySnapshot;
    private final Runnable restorePartySpeed = this::restorePartySpeed;
    private final Runnable clearPartyApplying = () -> applyingPartyState = false;
    private WatchPartyModels.PlaybackState authoritativePartyState;
    private boolean applyingPartyState;
    private boolean partyDucked;
    /** The volume the player had before the party mix or ducking touched it. */
    private float partyVolume = 1f;
    private boolean partyVolumeCaptured;
    /** Movie-audio gain from the voice/video mix; 1.0 at the neutral midpoint. */
    private float partyMixVideo = 1f;
    private ValueAnimator partyVolumeAnimator;
    private WatchPartyChatOverlay partyChatOverlay;
    private String partyChatRoomCode = "";
    private boolean partyChatForeground;
    private AssSubtitleSession assSubtitleSession;
    private AssSubtitleSession secondaryAssSubtitleSession;
    private int assSubtitleWidth;
    private int assSubtitleHeight;
    private int secondaryAssSubtitleWidth;
    private int secondaryAssSubtitleHeight;
    private boolean secondaryAssSubtitleEnabled;
    private boolean secondaryAssFramePosted;
    private boolean assSubtitleForeground;
    private boolean primaryAssFramePosted;
    private boolean externalPrimary;
    private String externalPrimaryName = "";
    private Uri externalPrimaryUri;
    private final Runnable primaryAssFrame = new Runnable() {
        @Override public void run() {
            primaryAssFramePosted = false;
            if (!assSubtitleForeground || !externalPrimary || assSubtitleSession == null || mService == null) return;
            AssSubtitleView view = getWindow().getDecorView().findViewById(R.id.assSubtitle);
            if (view == null) return;
            view.render(subtitleClockUs());
            if (player().getPlayer().isPlaying()) schedulePrimaryAssFrame(view);
        }
    };
    private final Runnable secondaryAssFrame = new Runnable() {
        @Override public void run() {
            secondaryAssFramePosted = false;
            if (!assSubtitleForeground || !secondaryAssSubtitleEnabled ||
                    secondaryAssSubtitleSession == null || mService == null) return;
            AssSubtitleView view = getWindow().getDecorView().findViewById(R.id.assSubtitleSecondary);
            if (view == null) return;
            renderSecondaryAssSubtitle(view);
            if (player().getPlayer().isPlaying()) scheduleSecondaryAssFrame(view);
        }
    };

    public String assFontDirectory() {
        return ExternalFont.getDirectory().getAbsolutePath();
    }

    /** Re-reads the font directory so newly imported fonts apply without restarting playback. */
    public void reloadAssSubtitleFonts() {
        if (assSubtitleSession != null) assSubtitleSession.reloadFonts(assFontDirectory());
        if (secondaryAssSubtitleSession != null) secondaryAssSubtitleSession.reloadFonts(assFontDirectory());
        syncRichDanmaku(mService != null && player() != null && player().isPlaying(), false);
    }

    /** Re-applies the current subtitle preferences to both renderers without waiting for a playback event. */
    public void refreshSubtitleOverlays() {
        if (player() == null) return;
        View root = getWindow().getDecorView();
        AssSubtitleView ass = root.findViewById(R.id.assSubtitle);
        if (ass != null) {
            applyAssSubtitlePreferences(ass);
            ass.render(subtitleClockUs());
        }
        AssSubtitleView secondary = root.findViewById(R.id.assSubtitleSecondary);
        if (secondary != null) {
            applySecondaryAssSubtitlePreferences(secondary);
            if (secondaryAssSubtitleSession != null && secondaryAssSubtitleEnabled) renderSecondaryAssSubtitle(secondary);
        }
        applySecondaryTextPreferences(root.findViewById(R.id.textSubtitleSecondary));
        SubtitleSetting.applyStyle(getExoView().getSubtitleView());
    }

    /** Secondary overlay clock: main clock plus the independent secondary delay. */
    private long secondaryClockUs() {
        return subtitleClockUs() + Math.round(SubtitleSetting.getSecondaryDelayMs()) * 1000L;
    }

    /** The libass overlays follow the same text offset as the Media3 text renderer. */
    private long subtitleClockUs() {
        if (player() == null) return 0;
        return (player().getPosition() + player().getTextOffsetMs()) * 1000L;
    }

    protected MediaController controller() {
        return mController;
    }

    protected PlaybackService service() {
        return mService;
    }

    protected PlayerManager player() {
        // During a configuration-change relaunch (display size, desktop mode, ...) the activity is
        // created before the playback service is bound again, so every caller has to be able to ask
        // for the player and get null instead of an NPE from an unbound service.
        return mService == null ? null : mService.player();
    }

    protected boolean isRedirect() {
        return redirect;
    }

    protected void setRedirect(boolean redirect) {
        this.redirect = redirect;
        if (mService != null) mService.setNavigationCallback(redirect ? null : getNavigationCallback(), getPlaybackKey());
    }

    protected void updateNavigationKey() {
        if (mService != null) mService.setNavigationCallback(getNavigationCallback(), getPlaybackKey());
    }

    protected boolean isAudioOnly() {
        return audioOnly;
    }

    protected void setAudioOnly(boolean audioOnly) {
        this.audioOnly = audioOnly;
    }

    protected boolean isStop() {
        return stop;
    }

    protected void setStop(boolean stop) {
        this.stop = stop;
    }

    protected boolean isLock() {
        return lock;
    }

    protected void setLock(boolean lock) {
        this.lock = lock;
    }

    protected abstract PlaybackService.NavigationCallback getNavigationCallback();

    protected abstract CustomSeekView getSeekView();

    protected abstract PlayerView getExoView();

    protected abstract String getPlaybackKey();

    protected boolean isOwner() {
        String key = getPlaybackKey();
        return key == null || (mService != null && key.equals(player().getKey()));
    }

    public static boolean routePartyInvite(Activity source, Uri invite) {
        PlaybackActivity target = latestActivity.get();
        if (target == null || target.isFinishing() || target.isDestroyed()) return false;
        Intent intent = new Intent(source, target.getClass())
                .putExtra(EXTRA_PARTY_INVITE, invite.toString())
                .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        source.startActivity(intent);
        return true;
    }

    protected boolean isIdle() {
        return mController.getPlaybackState() == Player.STATE_IDLE;
    }

    protected boolean isEnded() {
        return mController.getPlaybackState() == Player.STATE_ENDED;
    }

    protected boolean isBuffering() {
        return mController.getPlaybackState() == Player.STATE_BUFFERING;
    }

    protected boolean isPaused() {
        return !isBuffering() && !isIdle();
    }

    /**
     * Keyboard shortcuts for a physical keyboard (TV box, desktop mode, an attached keyboard):
     * space plays/pauses, F toggles full screen, J/K jump to the previous/next episode and E goes
     * back, mirroring what the Windows player does with the same keys.
     *
     * <p>Only the first key-down is acted on (a held key must not repeat a pause or an episode
     * change), and a combination with Ctrl/Alt/Windows is left to the system. Typing always wins:
     * while a text field such as the watch-party chat input has focus, every one of these keys —
     * space included — belongs to the field.</p>
     *
     * <p>The release of a key that was taken as a shortcut is swallowed too. On TV, space is also
     * the "OK" key, whose action runs on key-up: letting that through would pause on the press and
     * immediately play again on the release.</p>
     */
    protected boolean handleShortcutKey(KeyEvent event) {
        int keyCode = event.getKeyCode();
        if (event.getAction() == KeyEvent.ACTION_UP) {
            if (shortcutKey != keyCode) return false;
            shortcutKey = KeyEvent.KEYCODE_UNKNOWN;
            return true;
        }
        if (event.getAction() != KeyEvent.ACTION_DOWN || event.getRepeatCount() > 0) return false;
        if ((event.getMetaState() & (KeyEvent.META_CTRL_ON | KeyEvent.META_ALT_ON | KeyEvent.META_META_ON)) != 0) return false;
        View focus = getCurrentFocus();
        if (focus instanceof EditText) return false;
        boolean handled;
        switch (keyCode) {
            case KeyEvent.KEYCODE_SPACE -> handled = onPlayPauseShortcut();
            case KeyEvent.KEYCODE_F -> handled = onFullscreenShortcut();
            case KeyEvent.KEYCODE_J -> handled = onPrevShortcut();
            case KeyEvent.KEYCODE_K -> handled = onNextShortcut();
            case KeyEvent.KEYCODE_E -> handled = onBackShortcut();
            default -> handled = false;
        }
        if (handled) shortcutKey = keyCode;
        return handled;
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (handleShortcutKey(event)) return true;
        return super.dispatchKeyEvent(event);
    }

    /**
     * Space. Consumed only when there is something to control, so the key still reaches the system
     * while the player is empty. Flavours override this to run their own play/pause flow.
     */
    protected boolean onPlayPauseShortcut() {
        if (mController == null || mService == null || player() == null) return false;
        if (!allowWatchPartyControl()) return true;
        if (player().isPlaying()) mController.pause();
        else mController.play();
        return true;
    }

    /** F. "Full screen" means something different in each flavour; off by default. */
    protected boolean onFullscreenShortcut() {
        return false;
    }

    /** J. Previous episode; only flavours that own an episode list handle it. */
    protected boolean onPrevShortcut() {
        return false;
    }

    /** K. Next episode; only flavours that own an episode list handle it. */
    protected boolean onNextShortcut() {
        return false;
    }

    /** E. The same path the system back key takes: leave full screen first, then the player. */
    protected boolean onBackShortcut() {
        onBackInvoked();
        return true;
    }

    protected void onServiceConnected() {
    }

    protected void onPrepare() {
    }

    protected void onTracksChanged() {
    }

    protected void onTitlesChanged() {
    }

    /**
     * Playback moved onto a preloaded episode without a resolve round trip. Overriders refresh the
     * episode-derived UI (title, history, danmaku) instead of restarting playback.
     *
     * @param autoAdvance true when the previous episode ended and playback continued on its own,
     *                    false when the screen jumped deliberately
     */
    /** The first frame of a freshly prepared item is on screen; overriders can end page transitions. */
    protected void onFirstFrame() {
    }

    protected void onPreloadTransition(boolean autoAdvance) {
    }

    /**
     * The preloaded URL expired before the switch (signed links are short lived), so playback has to be
     * started the ordinary way: resolve the episode again and begin from the current position.
     */
    protected void onPreloadExpired() {
    }

    /**
     * Preparing the next episode ahead of time failed. Overriders drop the preloaded state and may
     * retry later; playback itself falls back to the ordinary resolve path.
     */
    protected void onPreloadFailed(Object tag) {
    }

    public void onError(String msg) {
    }

    protected void onPlayingChanged(boolean isPlaying) {
    }

    protected void onStateChanged(int state) {
    }

    protected void onSizeChanged(VideoSize size) {
    }

    protected void onReclaim() {
    }

    protected WatchPartyModels.MediaDescriptor getWatchPartyMedia() {
        return null;
    }

    protected void onWatchPartyMediaChanged(WatchPartyModels.MediaDescriptor media) {
    }

    protected final boolean allowWatchPartyControl() {
        WatchPartyManager party = WatchPartyManager.get();
        if (!party.isJoined() || party.canControl() || applyingPartyState) return true;
        Notify.show(R.string.party_control_denied);
        applyPartyState(party.getSnapshot() == null ? null : party.getSnapshot().room.playback, "SNAPSHOT");
        return false;
    }

    protected final void publishWatchPartyMedia(String type) {
        publishPartyState(type, false);
    }

    protected final void retryWatchPartyState() {
        WatchPartyModels.Snapshot snapshot = WatchPartyManager.get().getSnapshot();
        WatchPartyModels.PlaybackState state = snapshot == null ? authoritativePartyState : snapshot.room.playback;
        applyPartyState(state, "SNAPSHOT");
    }

    public final WatchPartyModels.PlaybackState captureWatchPartyState() {
        if (mService == null || !isOwner()) return null;
        WatchPartyModels.MediaDescriptor media = getWatchPartyMedia();
        if (media == null) return null;
        WatchPartyModels.PlaybackState state = new WatchPartyModels.PlaybackState();
        state.media = media;
        state.positionMs = player().getPosition();
        state.durationMs = player().getDuration();
        state.playing = player().getPlayer().getPlayWhenReady();
        state.speed = player().getSpeed();
        state.updatedAt = WatchPartyManager.get().serverNow();
        return state;
    }

    /**
     * Seeks by a delta. Landing on (or past) the end stops exactly at the end without resuming, so
     * the ended flow runs instead of playing the last frame and bouncing back.
     *
     * @return true when the seek landed on the end of the media
     */
    protected boolean seekTo(long time) {
        // Live has no timeline to seek in; a backward gesture re-opens the stream earlier instead,
        // when the source published a time-shift window.
        if (time < 0 && player() != null && player().isLive() && player().timeshiftBack(-time)) return false;
        boolean windows = windowsOverlay != null && windowsOverlay.active();
        long position = windows ? windowsOverlay.getCurrentPosition() : player().getPosition();
        long target = Math.max(0, position + time);
        long duration = displayDuration();
        boolean seekToEnd = duration > 0 && target >= duration;
        long landing = seekToEnd ? duration : target;
        if (windows) windowsOverlay.seekTo(landing);
        else mController.seekTo(landing);
        if (!seekToEnd) mController.play();
        return seekToEnd;
    }

    /**
     * Applies a source-provided intro/recap/credits jump when playback has just entered one.
     *
     * <p>Called from the periodic progress tick of each flavour, which is also why only the moment
     * of entering a segment is acted on: a deliberate seek into the middle of the intro is left
     * alone (see {@link com.fongmi.android.tv.player.SkipPolicy}).</p>
     *
     * @return true when playback was moved, so the caller skips the rest of its tick
     */
    protected boolean skipSegment(long position, long duration) {
        long target = player().consumeSkipTarget(position, duration);
        if (target <= 0 || target <= position) return false;
        player().seekTo(target);
        return true;
    }

    protected void startPlayer(String key, Result result, boolean useParse, long timeout, MediaMetadata metadata) {
        // A configuration-change relaunch (display size, font scale, desktop mode) rebuilds the
        // activity while its retained view model replays the already resolved result, so this can be
        // called before the playback service is bound. Keep the request and run it on connect.
        if (player() == null) {
            pendingKey = key;
            pendingResult = result;
            pendingUseParse = useParse;
            pendingTimeout = timeout;
            pendingMetadata = metadata;
            hasPendingStart = true;
            return;
        }
        if (WindowsFetchSetting.isConfigured() && routeThroughWindows(key, result, useParse, timeout, metadata)) return;
        // Ordinary playback: the overlay stays a pure pass-through.
        stopWindowsStream();
        startPlayerDirect(key, result, useParse, timeout, metadata);
    }

    /** Runs the playback request that arrived before the service was bound, if any. */
    private void runPendingStart() {
        if (!hasPendingStart) return;
        String key = pendingKey;
        Result result = pendingResult;
        boolean useParse = pendingUseParse;
        long timeout = pendingTimeout;
        MediaMetadata metadata = pendingMetadata;
        hasPendingStart = false;
        pendingKey = null;
        pendingResult = null;
        pendingMetadata = null;
        if (key == null || result == null) return;
        startPlayer(key, result, useParse, timeout, metadata);
    }

    /**
     * Prepares playback.
     *
     * <p>When the "fetch from Windows" mode is on, the direct source URL is handed to the LAN
     * transcode service first and the returned HLS playlist is played instead; subtitles and danmaku
     * stay local because only the video/audio stream is replaced. A real failure (host down, DRM,
     * parse-mode episode) falls back to the direct URL so playback never depends on the host.</p>
     *
     * <p>A superseded attempt is neither: the app regularly prepares the same episode twice (the
     * stream is re-resolved, or a second player starts), and the newer attempt owns playback. Saying
     * "fetch failed, fell back to a direct connection" there was simply wrong — the original stream
     * was still being played through the host.</p>
     *
     * @return true when the Windows path took over and playback will start asynchronously
     */
    /**
     * State of a stream the host is transcoding: where the current stream starts inside the episode
     * ({@code windowsBaseMs} lives in the overlay), how long the episode really is, and what to ask
     * for again when a seek needs a stream from another position.
     */
    /** Tag shared with {@link WindowsFetchClient}, so one logcat filter shows the whole decision. */
    private static final String WINDOWS_TAG = "WindowsFetch";

    private boolean windowsStream;
    private boolean windowsSeeking;
    private long windowsLastSeekMs = -1;
    private long windowsLastSeekAtMs;
    private long windowsDurationMs;
    private String windowsSourceUrl = "";
    private Map<String, String> windowsHeaders;
    private String windowsKey;
    private Result windowsResult;
    private long windowsTimeout;
    private MediaMetadata windowsMetadata;
    private boolean hasPendingStart;
    private String pendingKey;
    private Result pendingResult;
    private boolean pendingUseParse;
    private long pendingTimeout;
    private MediaMetadata pendingMetadata;

    private boolean routeThroughWindows(String key, Result result, boolean useParse, long timeout, MediaMetadata metadata) {
        // Logged because "why is this episode not going through the host?" is otherwise invisible: the
        // release build strips all logging, the debug build keeps it.
        if (useParse || result.needParse() || result.getDrm() != null) {
            Log.i(WINDOWS_TAG, "windows fetch skipped: useParse=" + useParse + " needParse=" + result.needParse()
                    + " drm=" + (result.getDrm() != null) + " values=" + result.getUrl().getValues().size());
            return false;
        }
        if (result.getRealUrl().isEmpty()) {
            Log.i(WINDOWS_TAG, "windows fetch skipped: the result carries no address");
            return false;
        }
        Log.i(WINDOWS_TAG, "windows fetch starting for " + sourceHost(result.getRealUrl()));
        // Kept so a seek into the part the host has not transcoded yet can ask for that position. The
        // address itself is filled in once the site has been asked again, below.
        windowsKey = key;
        windowsResult = result;
        windowsTimeout = timeout;
        windowsMetadata = metadata;
        // Resume where the episode was left off: the host starts transcoding from there, so the app's
        // own jump to that position lands inside the stream instead of waiting for a part that does
        // not exist yet (which used to end in the player's "timed out" watchdog).
        long resumeMs = result.hasPosition() ? Math.max(0, result.getPosition()) : 0;
        Notify.show(R.string.windows_fetch_starting);
        Task.execute(() -> {
            // Ask the site again before the host is given anything: the address the app holds can be a
            // preloaded snapshot, a history entry or a retry, and spider addresses are signed for a
            // short while. An expired one makes the provider answer with a redirect to its own web
            // page, which the host can only report as a failed fetch — the app then falls back to a
            // direct connection for no reason. Resolving here is off the main thread, so nothing waits.
            Result fresh = refreshSource(key, result);
            String source = fresh.getRealUrl();
            Map<String, String> headers = fresh.getHeader();
            Log.i(WINDOWS_TAG, fresh == result ? "windows fetch: keeping the address the app holds"
                    : "windows fetch: re-resolved the source before asking the host");
            WindowsFetchClient.FetchResult fetched = WindowsFetchClient.open(source, headers, resumeMs / 1000.0);
            App.post(() -> {
                if (isFinishing() || isDestroyed()) {
                    WindowsFetchClient.closeAll();
                    return;
                }
                switch (fetched.outcome) {
                    case PLAY -> {
                        windowsSourceUrl = source;
                        windowsHeaders = headers;
                        startWindowsStream(resumeMs, fetched.durationMs);
                        startPlayerDirect(key, resultForWindows(fetched.playlist, result), false, timeout, metadata);
                        loadWindowsDuration();
                    }
                    case FAILED -> {
                        Notify.show(R.string.windows_fetch_failed);
                        // Direct playback uses the freshly resolved address too: the one the app held
                        // is what the host just refused.
                        startPlayerDirect(key, fresh, false, timeout, metadata);
                    }
                    // SUPERSEDED: a newer request is already starting this playback; stay quiet.
                    default -> {
                    }
                }
            });
        });
        return true;
    }

    /** Host and port of a source, for logs only: a full address can carry tokens. */
    private static String sourceHost(String url) {
        try {
            android.net.Uri parsed = android.net.Uri.parse(url);
            return parsed.getHost() + ":" + parsed.getPort();
        } catch (Throwable e) {
            return "?";
        }
    }

    /**
     * Length the user may scrub through: the episode's real length while the host transcodes, and the
     * player's own duration otherwise (where the two are the same thing).
     */
    protected long displayDuration() {
        if (windowsOverlay != null && windowsOverlay.active()) return windowsOverlay.getDuration();
        return player().getDuration();
    }

    /**
     * Resolves the source again, right before the host is asked to transcode it.
     *
     * <p>Called on a background thread only from the Windows path. The default hands back what it was
     * given, so sources the app cannot re-resolve (live, a pushed address, a flavour without the
     * episode at hand) behave exactly as before.</p>
     */
    protected Result refreshSource(String key, Result result) {
        return result;
    }

    /**
     * Tells the episode that playback moved to {@code positionMs} on the episode's timeline, so the
     * saved progress follows a jump that needed a new stream. Ordinary playback never calls this.
     */
    protected void onTimelineSeeked(long positionMs) {
    }

    /** Seeks on the timeline the user sees; the overlay translates it while the host transcodes. */
    protected void seekOnTimeline(long positionMs) {
        if (windowsOverlay != null && windowsOverlay.active()) windowsOverlay.seekTo(positionMs);
        else player().seekTo(positionMs);
    }

    /** Marks playback as coming from the host, with {@code baseMs} where the current stream starts. */
    private void startWindowsStream(long baseMs, long durationMs) {
        windowsStream = true;
        windowsDurationMs = durationMs;
        if (windowsOverlay != null) {
            windowsOverlay.start(baseMs);
            windowsOverlay.setDurationMs(durationMs);
        }
    }

    private void stopWindowsStream() {
        windowsStream = false;
        windowsDurationMs = 0;
        if (windowsOverlay != null) windowsOverlay.stop();
    }

    /**
     * Picks up the real length of the episode from the host.
     *
     * <p>The host probes the source with ffprobe while it transcodes, so this arrives a moment after
     * playback starts. Until then the seek bar shows the length of what has been transcoded so far,
     * exactly as it did before.</p>
     */
    private void loadWindowsDuration() {
        if (windowsDurationMs > 0 || !WindowsFetchSetting.isConfigured()) return;
        Task.execute(() -> {
            long ms = WindowsFetchClient.fetchDurationMs();
            if (ms <= 0) return;
            App.post(() -> {
                if (!windowsStream || isFinishing() || isDestroyed()) return;
                windowsDurationMs = ms;
                if (windowsOverlay != null) windowsOverlay.setDurationMs(ms);
                getSeekView().refresh();
            });
        });
    }

    /**
     * A seek landed outside the part of the episode the host has already transcoded: ask it for a
     * stream that starts there and play that instead, keeping the timeline absolute so the seek bar
     * and the time readout stay on the episode's clock.
     */
    private void onWindowsSeekOutside(long positionMs) {
        if (!windowsStream || windowsSeeking || windowsSourceUrl.isEmpty()) return;
        // Safety net: never start a second stream for a position one was just started at. A player
        // that keeps asking for the same spot would otherwise restart the transcode in a loop.
        long now = android.os.SystemClock.elapsedRealtime();
        if (Math.abs(positionMs - windowsLastSeekMs) < 2000 && now - windowsLastSeekAtMs < 5000) return;
        windowsLastSeekMs = positionMs;
        windowsLastSeekAtMs = now;
        windowsSeeking = true;
        double startSeconds = positionMs / 1000.0;
        Task.execute(() -> {
            // The new stream is a second read of the source, and the address may have expired since
            // playback started (a jump late in a long episode), so it is resolved again here too.
            Result fresh = refreshSource(windowsKey, windowsResult);
            String source = fresh.getRealUrl().isEmpty() ? windowsSourceUrl : fresh.getRealUrl();
            Map<String, String> headers = fresh == windowsResult || fresh.getHeader().isEmpty() ? windowsHeaders : fresh.getHeader();
            WindowsFetchClient.FetchResult fetched = WindowsFetchClient.open(source, headers, startSeconds);
            App.post(() -> {
                windowsSeeking = false;
                if (isFinishing() || isDestroyed()) {
                    WindowsFetchClient.closeAll();
                    return;
                }
                if (fetched.outcome != WindowsFetchClient.Outcome.PLAY) {
                    Notify.show(R.string.windows_fetch_failed);
                    return;
                }
                windowsSourceUrl = source;
                windowsHeaders = headers;
                long duration = windowsDurationMs > 0 ? windowsDurationMs : fetched.durationMs;
                // The new stream starts at the position just asked for, so record it as the episode's
                // progress; otherwise the player's own "resume where you left off" would jump back.
                onTimelineSeeked(positionMs);
                startWindowsStream(positionMs, duration);
                startPlayerDirect(windowsKey, resultForWindows(fetched.playlist, windowsResult), false, windowsTimeout, windowsMetadata);
                loadWindowsDuration();
            });
        });
    }

    /** Replaces only the stream location; subtitles/danmaku/metadata are kept for local rendering. */
    private Result resultForWindows(String playlist, Result source) {
        Result result = new Result();
        result.setUrl(playlist);
        result.setFormat(MimeTypes.APPLICATION_M3U8);
        result.setHeader(new HashMap<>());
        result.setSubs(source.getSubs());
        result.setDanmaku(source.getDanmaku());
        return result;
    }

    private void startPlayerDirect(String key, Result result, boolean useParse, long timeout, MediaMetadata metadata) {
        if (result.getDrm() != null && !FrameworkMediaDrm.isCryptoSchemeSupported(result.getDrm().getUUID())) {
            onError(ResUtil.getString(R.string.error_play_drm));
        } else if (result.hasMsg()) {
            onError(result.getMsg());
        } else if (result.getRealUrl().isEmpty()) {
            onError(ResUtil.getString(R.string.error_play_url));
        } else if (result.needParse() || useParse) {
            attachSurface();
            player().parse(key, result, useParse, metadata);
        } else {
            Preconnect.warm(result);
            attachSurface();
            player().start(PlaySpec.from(result, key, metadata), timeout);
        }
    }

    private void bindPlaybackService() {
        if (connection == null) connection = new PlaybackServiceConnection(this);
        connection.attach(this::onServiceBound);
        buildControllerAsync();
    }

    /**
     * Delivered once per binding, or immediately when the binder is already cached. Kept separate
     * from {@link #onServiceConnected(ComponentName, IBinder)} so a repeated attach cannot register
     * the player callback twice.
     */
    private void onServiceBound(PlaybackService service) {
        if (mService == service && connection != null && connection.isConnected()) return;
        mService = service;
        service.replaceBinding(this::closePiP);
        service.setSessionActivity(buildSessionIntent());
        service.setNavigationCallback(getNavigationCallback(), getPlaybackKey());
        service.addPlayerCallback(mPlayerCallback);
        onServiceConnected();
        runPendingStart();
        applyCurrentPartyState();
        applyPartyMix();
    }

    private void buildControllerAsync() {
        SessionToken token = new SessionToken(this, new ComponentName(this, PlaybackService.class));
        mControllerFuture = new MediaController.Builder(this, token).setListener(this).buildAsync();
        mControllerFuture.addListener(this::onControllerConnected, ContextCompat.getMainExecutor(this));
    }

    private void onControllerConnected() {
        try {
            mController = mControllerFuture.get();
            // The seek view talks to the overlay rather than the controller directly, so a stream the
            // host is still transcoding can be presented on the episode's real timeline. For ordinary
            // playback the overlay forwards every call unchanged.
            windowsOverlay = new WindowsStreamOverlay(mController, this::onWindowsSeekOutside);
            getSeekView().setPlayer(windowsOverlay);
            mController.addListener(this);
        } catch (Exception ignored) {
        }
    }

    private PendingIntent buildSessionIntent() {
        Intent intent = new Intent(this, getClass()).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        Bundle extras = getIntent().getExtras();
        if (extras != null) intent.putExtras(extras);
        return PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private boolean shouldReclaim() {
        return mService != null && !isOwner();
    }

    private void closePiP() {
        if (!isInPictureInPictureMode()) return;
        detach();
        finish();
    }

    private void attachSurface() {
        if (mService != null && getExoView().getPlayer() == null) getExoView().setPlayer(player().getPlayer());
    }

    private void detachSurface() {
        getExoView().setPlayer(null);
    }

    private void setRender() {
        getExoView().setRender(PlayerSetting.getRender());
        detachSurface();
        attachSurface();
    }

    private void releasePlaybackService() {
        if (mService != null) releaseService(isOwner());
        detach();
    }

    private void releaseService(boolean owner) {
        mService.removePlayerCallback(mPlayerCallback);
        if (owner) mService.setNavigationCallback(null, null);
        if (mService.hasExternalClient() || mService.hasPlayerCallback()) {
            if (owner) mService.suspend();
            mService.resetSessionActivity();
        } else if (owner) {
            mService.shutdown();
        }
    }

    private void detach() {
        releaseController();
        releaseBinding();
    }

    private void releaseController() {
        if (mControllerFuture != null) MediaController.releaseFuture(mControllerFuture);
        if (mController != null) mController.removeListener(this);
        mControllerFuture = null;
        mController = null;
    }

    private void releaseBinding() {
        if (mService != null) mService.removePlayerCallback(mPlayerCallback);
        mService = null;
        if (connection != null) connection.release();
        connection = null;
    }

    private final PlaybackService.PlayerCallback mPlayerCallback = new PlaybackService.PlayerCallback() {

        @Override
        public void onPrepare() {
            if (!isOwner()) return;
            // A new media item replaces any externally loaded primary subtitle.
            clearPrimaryAssSubtitle();
            PlaybackActivity.this.onPrepare();
            WatchPartyManager party = WatchPartyManager.get();
            if (party.isJoined() && !party.canControl()) App.post(PlaybackActivity.this::retryWatchPartyState, 100);
        }

        @Override
        public void onFirstFrame() {
            if (isOwner()) PlaybackActivity.this.onFirstFrame();
        }

        @Override
        public void onTracksChanged() {
            if (isOwner()) PlaybackActivity.this.onTracksChanged();
        }

        @Override
        public void onTitlesChanged() {
            if (isOwner()) PlaybackActivity.this.onTitlesChanged();
        }

        @Override
        public void onPreloadTransition(boolean autoAdvance) {
            if (!isOwner()) return;
            // Same reason as onPrepare: the previous episode's externally loaded ASS must not stay.
            clearPrimaryAssSubtitle();
            PlaybackActivity.this.onPreloadTransition(autoAdvance);
        }

        @Override
        public void onPreloadExpired() {
            if (isOwner()) PlaybackActivity.this.onPreloadExpired();
        }

        @Override
        public void onPreloadFailed(Object tag) {
            if (isOwner()) PlaybackActivity.this.onPreloadFailed(tag);
        }

        @Override
        public void onError(String msg) {
            if (isOwner()) PlaybackActivity.this.onError(msg);
        }

        @Override
        public void onPlayerRebuild(Player player) {
            if (isOwner()) setRender();
        }
    };

    @Override
    protected void initView(Bundle savedInstanceState) {
        super.initView(savedInstanceState);
        ExoUtil.setPlayerView(getExoView());
        AssSubtitleView ass = getWindow().getDecorView().findViewById(R.id.assSubtitle);
        if (ass != null) {
            assSubtitleSession = new AssSubtitleSession(ass);
            int width = Math.max(1, getResources().getDisplayMetrics().widthPixels);
            int height = Math.max(1, getResources().getDisplayMetrics().heightPixels);
            if (assSubtitleSession.configure(width, height, assFontDirectory())) {
                assSubtitleWidth = width;
                assSubtitleHeight = height;
                AssSubtitleRenderer.setDefaultSession(assSubtitleSession);
            } else {
                assSubtitleSession.close();
                assSubtitleSession = null;
                AssSubtitleRenderer.setDefaultSession(null);
            }
        }
        SubtitleView secondaryText = getWindow().getDecorView().findViewById(R.id.textSubtitleSecondary);
        SecondaryTextOutput.setView(secondaryText);
        applySecondaryTextPreferences(secondaryText);
        // The secondary libass overlay is created up-front so the dedicated embedded
        // secondary renderer can drive it (styled + independently delayed).
        AssSubtitleView secondaryAss = getWindow().getDecorView().findViewById(R.id.assSubtitleSecondary);
        if (secondaryAss != null) {
            secondaryAssSubtitleSession = new AssSubtitleSession(secondaryAss);
            int width = Math.max(1, getResources().getDisplayMetrics().widthPixels);
            int height = Math.max(1, getResources().getDisplayMetrics().heightPixels);
            if (secondaryAssSubtitleSession.configure(width, height, assFontDirectory())) {
                secondaryAssSubtitleWidth = width;
                secondaryAssSubtitleHeight = height;
                AssSubtitleRenderer.setSecondarySession(secondaryAssSubtitleSession);
                applySecondaryAssSubtitlePreferences(secondaryAss);
            } else {
                secondaryAssSubtitleSession.close();
                secondaryAssSubtitleSession = null;
                AssSubtitleRenderer.setSecondarySession(null);
            }
        }
        String secondaryUri = SubtitleSetting.getSecondaryTrackId();
        if (SubtitleSetting.isSecondaryEnabled() && !secondaryUri.isEmpty()) {
            loadSecondaryAssSubtitle(Uri.parse(secondaryUri), false);
        }
        if (getExoView().getParent() instanceof ViewGroup parent) partyChatOverlay = new WatchPartyChatOverlay(parent);
        WatchPartyManager.get().addListener(this);
        App.post(partySnapshot, PARTY_SNAPSHOT_INTERVAL_MS);
        bindPlaybackService();
    }

    @Override
    public void onPlayWhenReadyChanged(boolean playWhenReady, int reason) {
        if (!isOwner() || applyingPartyState || !partyCoordinator.shouldPublishLocalEvent(System.currentTimeMillis()) || !WatchPartyManager.get().isJoined()) return;
        if (!WatchPartyManager.get().canControl()) applyCurrentPartyState();
        else publishPartyState(playWhenReady ? "PLAY" : "PAUSE", false);
    }

    @Override
    public void onPositionDiscontinuity(@NonNull Player.PositionInfo oldPosition, @NonNull Player.PositionInfo newPosition, int reason) {
        syncRichDanmaku(mService != null && player().isPlaying(), reason == Player.DISCONTINUITY_REASON_SEEK);
        if (!isOwner() || applyingPartyState || !partyCoordinator.shouldPublishLocalEvent(System.currentTimeMillis()) || reason != Player.DISCONTINUITY_REASON_SEEK || !WatchPartyManager.get().isJoined()) return;
        if (!WatchPartyManager.get().canControl()) applyCurrentPartyState();
        else publishPartyState("SEEK", false);
    }

    @Override
    public void onPlaybackParametersChanged(@NonNull PlaybackParameters playbackParameters) {
        syncRichDanmaku(mService != null && player().isPlaying());
        if (!isOwner() || applyingPartyState || !partyCoordinator.shouldPublishLocalEvent(System.currentTimeMillis()) || !WatchPartyManager.get().isJoined()) return;
        if (!WatchPartyManager.get().canControl()) applyCurrentPartyState();
        else publishPartyState("SET_SPEED", false);
    }

    @Override
    public void onIsPlayingChanged(boolean isPlaying) {
        if (!isOwner()) return;
        syncRichDanmaku(isPlaying);
        if (isPlaying) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else if (!isBuffering()) getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        onPlayingChanged(isPlaying);
    }

    @Override
    public void onPlaybackStateChanged(int state) {
        if (isOwner()) onStateChanged(state);
        // A new player core starts at its own default volume, so re-assert the party mix.
        applyPartyMix();
    }

    @Override
    public void onVideoSizeChanged(@NonNull VideoSize size) {
        if (isOwner()) onSizeChanged(size);
    }

    @Override
    public void onServiceConnected(ComponentName name, IBinder binder) {
        // Binding now goes through {@link PlaybackServiceConnection}; this callback only remains
        // because the activity implements ServiceConnection for the media session controller.
        onServiceBound(((PlaybackService.LocalBinder) binder).getService());
    }

    @Override
    public void onServiceDisconnected(ComponentName name) {
        mService = null;
    }

    @Override
    protected void onStart() {
        super.onStart();
        latestActivity = new WeakReference<>(this);
    }

    private void syncRichDanmaku(boolean playing) {
        syncRichDanmaku(playing, false);
    }

    private void syncRichDanmaku(boolean playing, boolean allowRewind) {
        if (mService == null) return;
        View root = getWindow().getDecorView();
        AssSubtitleView ass = root.findViewById(com.fongmi.android.tv.R.id.assSubtitle);
        if (ass != null && player() != null) {
            applyAssSubtitlePreferences(ass);
            if (assSubtitleSession == null) assSubtitleSession = new AssSubtitleSession(ass);
            if (ass.getWidth() > 0 && ass.getHeight() > 0 &&
                    (ass.getWidth() != assSubtitleWidth || ass.getHeight() != assSubtitleHeight)) {
                assSubtitleWidth = ass.getWidth();
                assSubtitleHeight = ass.getHeight();
                assSubtitleSession.configure(assSubtitleWidth, assSubtitleHeight, assFontDirectory());
            }
            AssSubtitleRenderer.setDefaultSession(assSubtitleSession);
            ass.render(subtitleClockUs());
            if (externalPrimary && mService != null && player().getPlayer().isPlaying()) schedulePrimaryAssFrame(ass);
        }
        AssSubtitleView secondaryAss = root.findViewById(com.fongmi.android.tv.R.id.assSubtitleSecondary);
        if (secondaryAss != null && player() != null) {
            secondaryAss.setEnabled(DanmakuSetting.isShowSubtitle() &&
                    secondaryAssSubtitleSession != null && secondaryAssSubtitleEnabled);
        }
        if (secondaryAss != null && player() != null && secondaryAssSubtitleSession != null && secondaryAssSubtitleEnabled) {
            applySecondaryAssSubtitlePreferences(secondaryAss);
            renderSecondaryAssSubtitle(secondaryAss);
            if (playing) scheduleSecondaryAssFrame(secondaryAss);
        }
        RichDanmakuView overlay = root.findViewById(com.fongmi.android.tv.R.id.richDanmaku);
        if (overlay != null && player() != null) {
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
            config.allowOverlap = DanmakuSetting.getMaxOnScreen() > 100;
            overlay.setEffectsConfig(config);
            overlay.setMaxVisible(DanmakuSetting.getMaxOnScreen());
            overlay.setPlayback(player().getPosition(), playing, player().getSpeed(), allowRewind);
        }
    }

    private void applyAssSubtitlePreferences(AssSubtitleView view) {
        // The primary libass overlay is inactive when Media3 native rendering is chosen.
        view.setEnabled(DanmakuSetting.isShowSubtitle() && !SubtitleSetting.isMedia3RendererEnabled());
        float position = SubtitleSetting.getPosition() / 100f;
        view.setScale(SubtitleSetting.getScale());
        view.setBottomFraction(Float.isFinite(position) ? Math.max(0f, position) : 0f);
    }

    private void applySecondaryAssSubtitlePreferences(AssSubtitleView view) {
        view.setScale(SubtitleSetting.getSecondaryScale());
        view.setBottomFraction(SubtitleSetting.getSecondaryPosition());
        view.setAlphaFraction(SubtitleSetting.getSecondaryAlpha());
    }

    /** Applies the shared secondary-subtitle preferences to the embedded-track view. */
    private void applySecondaryTextPreferences(SubtitleView view) {
        if (view == null) return;
        view.reset();
        view.setStyle(SubtitleSetting.getStyle());
        view.setApplyEmbeddedStyles(!SubtitleSetting.isStyleForced());
        view.setApplyEmbeddedFontSizes(true);
        view.setTextSizeScale(SubtitleSetting.getSecondaryScale());
        view.setBottomPosition(SubtitleSetting.getSecondaryPosition());
        view.setAlpha(SubtitleSetting.getSecondaryAlpha());
        view.setVisibility(SubtitleSetting.isEmbeddedSecondaryEnabled() ? View.VISIBLE : View.GONE);
    }

    /** Re-selects the text track after the Media3/libass renderer preference changed. */
    public void refreshSubtitleRenderer() {
        // Media3 cannot render an external file without a MediaItem, so an externally
        // loaded primary subtitle cannot survive switching to the Media3 renderer.
        if (SubtitleSetting.isMedia3RendererEnabled()) clearPrimaryAssSubtitle();
        DualTextTrackSelector selector = DualTextTrackSelector.getActive();
        if (selector != null) selector.refresh();
        refreshSubtitleOverlays();
    }

    /**
     * Applies an external subtitle as the primary subtitle. In libass mode the payload
     * is fed straight into the overlay, so the MediaItem is never rebuilt; anything the
     * converter cannot handle (or Media3 rendering) falls back to the Media3 track.
     */
    public void applyPrimarySubtitle(Uri uri, String path, String name, String lang) {
        if (uri == null || assSubtitleSession == null || SubtitleSetting.isMedia3RendererEnabled()) {
            applyPrimaryViaPlayer(uri, path, name, lang);
            return;
        }
        Task.execute(() -> {
            byte[] script = null;
            try (InputStream input = getContentResolver().openInputStream(uri)) {
                script = SubtitleConverter.toAss(name, readAssScript(input));
            } catch (Exception ignored) {
                // Conversion problems fall back to the Media3 track below.
            }
            byte[] result = script;
            App.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (result != null && setPrimaryAssSubtitle(uri, name, result)) {
                    Notify.show(R.string.subtitle_primary_applied);
                } else {
                    applyPrimaryViaPlayer(uri, path, name, lang);
                }
            });
        });
    }

    private void applyPrimaryViaPlayer(Uri uri, String path, String name, String lang) {
        if (player() == null || player().isEmpty()) {
            Notify.show(R.string.subtitle_apply_start_first);
            return;
        }
        Sub sub;
        if (path != null) sub = Sub.from(path);
        else if (uri != null) sub = Sub.create(name, uri.toString(), lang, PlayerHelper.getSubtitleMimeType(name));
        else return;
        clearPrimaryAssSubtitle();
        player().setSub(sub);
    }

    private boolean setPrimaryAssSubtitle(Uri uri, String name, byte[] ass) {
        if (assSubtitleSession == null) return false;
        // Claim the overlay before loading the script: disabling the text track
        // type below tears the embedded renderer down, and that teardown must not
        // flush a session an external file owns (libass drops every event on a
        // flush, which used to make the freshly applied subtitle disappear).
        AssSubtitleRenderer.setExternalOwner(AssSubtitleRenderer.Target.PRIMARY, true);
        if (!assSubtitleSession.setTrack("external", ass)) {
            AssSubtitleRenderer.setExternalOwner(AssSubtitleRenderer.Target.PRIMARY, false);
            return false;
        }
        externalPrimary = true;
        externalPrimaryName = name == null ? "" : name;
        externalPrimaryUri = uri;
        AssSubtitleView view = getWindow().getDecorView().findViewById(R.id.assSubtitle);
        if (view != null) {
            applyAssSubtitlePreferences(view);
            view.render(subtitleClockUs());
            if (player() != null && player().getPlayer().isPlaying()) schedulePrimaryAssFrame(view);
        }
        // Keep Media3 from rendering an embedded text track over the external one.
        if (player() != null) TrackUtil.setTextDisabled(player().getPlayer(), true);
        return true;
    }

    /** Drops an externally loaded primary subtitle and restores embedded text tracks. */
    public void clearPrimaryAssSubtitle() {
        // The embedded renderer may touch the session again from now on.
        AssSubtitleRenderer.setExternalOwner(AssSubtitleRenderer.Target.PRIMARY, false);
        if (!externalPrimary) return;
        externalPrimary = false;
        externalPrimaryName = "";
        externalPrimaryUri = null;
        stopPrimaryAssFrames();
        if (assSubtitleSession != null) assSubtitleSession.reset();
        if (player() != null) TrackUtil.setTextDisabled(player().getPlayer(), false);
        // Let the embedded text renderer take the overlay back on the next selection.
        DualTextTrackSelector selector = DualTextTrackSelector.getActive();
        if (selector != null) selector.refresh();
    }

    public boolean isExternalPrimaryActive() {
        return externalPrimary;
    }

    /**
     * Reuses the externally loaded primary file as the secondary subtitle. The
     * primary keeps playing: the subtitle dialog offers this from the row of the
     * loaded file, mirroring the long press on a search result.
     */
    public boolean promoteExternalPrimaryToSecondary() {
        if (!externalPrimary || externalPrimaryUri == null) return false;
        loadSecondaryAssSubtitle(externalPrimaryUri);
        return true;
    }

    public String getExternalPrimaryName() {
        return externalPrimaryName;
    }

    private void schedulePrimaryAssFrame(AssSubtitleView view) {
        if (primaryAssFramePosted || !assSubtitleForeground || !externalPrimary) return;
        primaryAssFramePosted = true;
        view.postOnAnimation(primaryAssFrame);
    }

    private void stopPrimaryAssFrames() {
        primaryAssFramePosted = false;
        AssSubtitleView view = getWindow().getDecorView().findViewById(R.id.assSubtitle);
        if (view != null) view.removeCallbacks(primaryAssFrame);
    }

    /** Re-evaluates the automatic embedded secondary track and its appearance. */
    public void refreshEmbeddedSecondary() {
        DualTextTrackSelector selector = DualTextTrackSelector.getActive();
        if (selector != null) selector.refresh();
        applySecondaryTextPreferences(getWindow().getDecorView().findViewById(R.id.textSubtitleSecondary));
    }

    private void renderSecondaryAssSubtitle(AssSubtitleView view) {
        if (mService == null || secondaryAssSubtitleSession == null || !secondaryAssSubtitleEnabled) return;
        if (view.getWidth() > 0 && view.getHeight() > 0 &&
                (view.getWidth() != secondaryAssSubtitleWidth || view.getHeight() != secondaryAssSubtitleHeight)) {
            secondaryAssSubtitleWidth = view.getWidth();
            secondaryAssSubtitleHeight = view.getHeight();
            if (!secondaryAssSubtitleSession.configure(secondaryAssSubtitleWidth,
                    secondaryAssSubtitleHeight, assFontDirectory())) {
                disableSecondaryAssSubtitle();
                return;
            }
        }
        secondaryAssSubtitleSession.render(secondaryClockUs());
    }

    private void scheduleSecondaryAssFrame(AssSubtitleView view) {
        if (secondaryAssFramePosted || !assSubtitleForeground || !secondaryAssSubtitleEnabled) return;
        secondaryAssFramePosted = true;
        view.postOnAnimation(secondaryAssFrame);
    }

    private void stopSecondaryAssFrames() {
        secondaryAssFramePosted = false;
        AssSubtitleView view = getWindow().getDecorView().findViewById(R.id.assSubtitleSecondary);
        if (view != null) view.removeCallbacks(secondaryAssFrame);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Expanding a PiP window resumes the activity, so the pending-dismiss flag must be cleared.
        pipDismissed = false;
        pipExitPending = false;
        assSubtitleForeground = true;
        partyChatForeground = true;
        setRedirect(false);
        if (shouldReclaim()) {
            detachSurface();
            onReclaim();
        }
    }

    @Override
    protected void onPause() {
        assSubtitleForeground = false;
        stopSecondaryAssFrames();
        partyChatForeground = false;
        clearPartyChatOverlay();
        super.onPause();
        if (isRedirect() && mController != null) mController.pause();
    }

    @Override
    protected void onStop() {
        super.onStop();
        // Closing the PiP window does not finish the activity on every ROM, and the PiP-mode
        // callback may run before onStop; when the window is gone and the activity stops, run
        // the normal exit path so playback does not keep playing behind an invisible window.
        if (pipDismissed && !isAudioOnly() && !isChangingConfigurations() && !isFinishing()) {
            pipExitPending = true;
            finish();
        }
        if (isOwner() && (isFinishing() || PlayerSetting.isBackgroundOff())) pausePlayback();
    }

    /** Pauses playback through whichever control path is currently connected. */
    private void pausePlayback() {
        if (mController != null) mController.pause();
        else if (mService != null) player().pause();
    }

    @Override
    protected void onDestroy() {
        // No transcode-session cleanup here: this activity can be destroyed while the playback
        // service keeps playing (background playback, low memory), and the session is shared by the
        // whole app, so closing it from one activity would cut off whatever is still playing.
        // PlaybackService closes it when playback really stops instead.
        assSubtitleForeground = false;
        SecondaryTextOutput.setView(null);
        AssSubtitleRenderer.setSecondarySession(null);
        stopPrimaryAssFrames();
        stopSecondaryAssFrames();
        if (assSubtitleSession != null) assSubtitleSession.close();
        assSubtitleSession = null;
        if (secondaryAssSubtitleSession != null) secondaryAssSubtitleSession.close();
        secondaryAssSubtitleSession = null;
        AssSubtitleRenderer.setDefaultSession(null);
        if (latestActivity.get() == this) latestActivity.clear();
        if (!isChangingConfigurations() && !isInPictureInPictureMode()) publishPartyIdleIfHost();
        WatchPartyManager.get().removeListener(this);
        App.removeCallbacks(partySnapshot, restorePartySpeed, clearPartyApplying);
        if (partyVolumeAnimator != null) partyVolumeAnimator.cancel();
        // Undo both the ducking dip and the mix's movie gain so the next activity starts clean.
        if (partyVolumeCaptured && mService != null) player().getPlayer().setVolume(partyVolume);
        partyVolumeCaptured = false;
        partyDucked = false;
        if (partyChatOverlay != null) partyChatOverlay.destroy();
        partyChatOverlay = null;
        super.onDestroy();
        releasePlaybackService();
    }

    @Override
    public void finish() {
        // Exiting the full player moves playback into picture-in-picture on mobile, so synced
        // playback and the watch party room stay alive. The hook returns false when unavailable.
        if (!pipExitPending && enterPictureInPictureOnExit()) return;
        super.finish();
    }

    /** Mobile players override this to keep playback (and the watch party room) alive in PiP. */
    protected boolean enterPictureInPictureOnExit() {
        return false;
    }

    /** Host exit keeps the room alive but leaves it in a not-playing state members can pause on. */
    private void publishPartyIdleState() {
        WatchPartyManager party = WatchPartyManager.get();
        if (!party.isJoined() || !party.canControl()) return;
        WatchPartyModels.PlaybackState state = captureWatchPartyState();
        if (state == null) return;
        state.playing = false;
        state.idle = true;
        state.updatedAt = party.serverNow();
        party.sendPlayback("PAUSE", state, false);
    }

    /** The host leaving the player (or closing its PiP window) parks the room in the idle state. */
    private void publishPartyIdleIfHost() {
        WatchPartyManager party = WatchPartyManager.get();
        if (!party.isJoined() || !party.isHost() || !party.canControl() || getWatchPartyMedia() == null) return;
        publishPartyIdleState();
    }

    /** Configures the optional secondary ASS track without affecting primary subtitles. */
    protected boolean setSecondaryAssSubtitle(AssSubtitleView view, String trackId, byte[] assBytes) {
        if (view == null || !AssSubtitleSupport.isValidTrackId(trackId) ||
                !AssSubtitleSupport.isValidPayload(assBytes, false)) return false;
        if (secondaryAssSubtitleSession == null) {
            secondaryAssSubtitleSession = new AssSubtitleSession(view);
            AssSubtitleRenderer.setSecondarySession(secondaryAssSubtitleSession);
        }
        if (view.getWidth() > 0 && view.getHeight() > 0 &&
                !secondaryAssSubtitleSession.configure(view.getWidth(), view.getHeight(), assFontDirectory())) {
            secondaryAssSubtitleSession.close();
            secondaryAssSubtitleSession = null;
            AssSubtitleRenderer.setSecondarySession(null);
            secondaryAssSubtitleEnabled = false;
            return false;
        }
        // The loaded file owns the secondary overlay; the embedded secondary
        // renderer must not flush it while it is being torn down.
        AssSubtitleRenderer.setExternalOwner(AssSubtitleRenderer.Target.SECONDARY, true);
        secondaryAssSubtitleEnabled = secondaryAssSubtitleSession.setTrack(trackId, assBytes);
        if (!secondaryAssSubtitleEnabled) {
            AssSubtitleRenderer.setExternalOwner(AssSubtitleRenderer.Target.SECONDARY, false);
            secondaryAssSubtitleSession.close();
            secondaryAssSubtitleSession = null;
            AssSubtitleRenderer.setSecondarySession(null);
        }
        if (secondaryAssSubtitleEnabled) {
            // The overlay stays disabled until the first secondary subtitle arrives,
            // so turn it on here instead of waiting for the next playback event.
            view.setEnabled(DanmakuSetting.isShowSubtitle());
            renderSecondaryAssSubtitle(view);
            if (assSubtitleForeground && mService != null && player().getPlayer().isPlaying()) {
                scheduleSecondaryAssFrame(view);
            }
        }
        return secondaryAssSubtitleEnabled;
    }

    public boolean isSecondaryAssSubtitleEnabled() {
        return secondaryAssSubtitleEnabled && secondaryAssSubtitleSession != null;
    }

    public void loadSecondaryAssSubtitle(Uri uri) {
        loadSecondaryAssSubtitle(uri, true);
    }

    private void loadSecondaryAssSubtitle(Uri uri, boolean notifyFailure) {
        if (uri == null) {
            if (notifyFailure) Notify.show(R.string.ass_secondary_load_failed);
            return;
        }
        Task.execute(() -> {
            byte[] script = null;
            try (InputStream input = getContentResolver().openInputStream(uri)) {
                // SRT/WebVTT payloads are converted to ASS so libass can render them
                // as the secondary subtitle; ASS/SSA is passed through unchanged.
                script = SubtitleConverter.toAss(uri.getLastPathSegment(), readAssScript(input));
            } catch (Exception ignored) {
                // The optional secondary track must never interrupt playback.
            }
            byte[] result = script;
            App.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                AssSubtitleView view = getWindow().getDecorView().findViewById(R.id.assSubtitleSecondary);
                String trackId = "secondary:" + Integer.toHexString(uri.toString().hashCode());
                if (result != null && setSecondaryAssSubtitle(view, trackId, result)) {
                    applySecondaryAssSubtitlePreferences(view);
                    SubtitleSetting.putSecondaryTrackId(uri.toString());
                    SubtitleSetting.putSecondaryEnabled(true);
                    // A loaded file owns the overlay; drop the embedded secondary.
                    refreshEmbeddedSecondary();
                } else {
                    if (!notifyFailure) disableSecondaryAssSubtitle();
                    if (notifyFailure) Notify.show(R.string.ass_secondary_load_failed);
                }
            });
        });
    }

    private static byte[] readAssScript(InputStream input) throws Exception {
        if (input == null) return null;
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[16 * 1024];
        int total = 0;
        int read;
        while ((read = input.read(buffer)) != -1) {
            total += read;
            if (total > AssSubtitleSupport.MAX_SCRIPT_BYTES) return null;
            output.write(buffer, 0, read);
        }
        byte[] bytes = output.toByteArray();
        return AssSubtitleSupport.isValidPayload(bytes, false) ? bytes : null;
    }


    /**
     * Turns the secondary subtitle off. The libass session is kept alive (only its
     * track is cleared) because the embedded secondary renderer shares it.
     */
    public void disableSecondaryAssSubtitle() {
        secondaryAssSubtitleEnabled = false;
        stopSecondaryAssFrames();
        AssSubtitleRenderer.setExternalOwner(AssSubtitleRenderer.Target.SECONDARY, false);
        if (secondaryAssSubtitleSession != null) secondaryAssSubtitleSession.reset();
        AssSubtitleView view = getWindow().getDecorView().findViewById(R.id.assSubtitleSecondary);
        if (view != null) view.setEnabled(false);
        SubtitleSetting.putSecondaryEnabled(false);
        SubtitleSetting.putSecondaryTrackId("");
        refreshEmbeddedSecondary();
    }

    @Override
    public void onPlayback(WatchPartyModels.PlaybackState state, String type) {
        applyPartyState(state, type);
    }

    @Override
    public void onSessionChanged(WatchPartyModels.Snapshot snapshot) {
        String roomCode = snapshot == null || snapshot.room == null || snapshot.room.code == null ? "" : snapshot.room.code;
        if (!partyChatRoomCode.equals(roomCode)) {
            partyChatRoomCode = roomCode;
            clearPartyChatOverlay();
        }
        if (snapshot == null) {
            authoritativePartyState = null;
            resetPartyMix();
        } else {
            applyPartyMix();
            applyPartyState(snapshot.room.playback, "SNAPSHOT");
        }
    }

    @Override
    public void onChat(WatchPartyModels.ChatMessage message) {
        WatchPartyManager party = WatchPartyManager.get();
        if (partyChatOverlay == null || !WatchPartyChatPopupPolicy.shouldShow(message, party.getParticipantId(), WatchPartySetting.isChatPopupsEnabled(), partyChatForeground, isInPictureInPictureMode(), party.isChatPanelVisible())) return;
        partyChatOverlay.show(message);
    }

    @Override
    public void onChatPanelVisibilityChanged(boolean visible) {
        if (visible) clearPartyChatOverlay();
    }

    @Override
    public void onChatPopupSettingChanged(boolean enabled) {
        if (!enabled) clearPartyChatOverlay();
    }

    @Override
    public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode, @NonNull Configuration newConfig) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig);
        if (isInPictureInPictureMode) {
            pipDismissed = false;
            clearPartyChatOverlay();
        } else {
            // Expanded PiP is followed by onResume (which clears the flag); dismissed PiP is
            // followed by onStop (which uses the flag to finish).
            pipDismissed = true;
        }
    }

    private void clearPartyChatOverlay() {
        if (partyChatOverlay != null) partyChatOverlay.clear();
    }

    @Override
    public void onActiveSpeakers(java.util.List<String> participantIds) {
        boolean speaking = mService != null && WatchPartySetting.isDuckingEnabled() && participantIds != null && !participantIds.isEmpty();
        if (partyDucked == speaking) return;
        partyDucked = speaking;
        applyPartyVolume();
    }

    /** The voice/video mix changed; its movie-audio gain takes effect immediately. */
    @Override
    public void onMixChanged() {
        applyPartyMix();
    }

    /** Re-reads the voice/video balance and applies its movie-audio gain right away. */
    private void applyPartyMix() {
        WatchPartyManager party = WatchPartyManager.get();
        partyMixVideo = party.isJoined() ? WatchPartyMix.videoGain(party.getMix()) : 1f;
        applyPartyVolume();
    }

    /** Drops the mix and ducking gains, handing the player back the user's own volume. */
    private void resetPartyMix() {
        partyDucked = false;
        partyMixVideo = 1f;
        applyPartyVolume();
    }

    /**
     * Steps the movie audio to the level the mix and the ducking state ask for. The volume the
     * user had is captured once, so the mix never compounds with itself.
     */
    private void applyPartyVolume() {
        if (mService == null) return;
        if (!partyVolumeCaptured) {
            partyVolume = player().getPlayer().getVolume();
            partyVolumeCaptured = true;
        }
        float target = partyVolume * partyMixVideo * (partyDucked ? PARTY_DUCK_FACTOR : 1f);
        float current = player().getPlayer().getVolume();
        if (Math.abs(target - current) < 0.0001f) return;
        if (partyVolumeAnimator != null) partyVolumeAnimator.cancel();
        partyVolumeAnimator = ValueAnimator.ofFloat(current, target);
        partyVolumeAnimator.setDuration(250);
        partyVolumeAnimator.addUpdateListener(animator -> {
            if (mService != null) player().getPlayer().setVolume((float) animator.getAnimatedValue());
        });
        partyVolumeAnimator.start();
    }

    private void sendPartySnapshot() {
        WatchPartyManager party = WatchPartyManager.get();
        if (party.isJoined() && party.isActiveController() && mService != null && isOwner()) publishPartyState("SNAPSHOT", true);
        App.post(partySnapshot, PARTY_SNAPSHOT_INTERVAL_MS);
    }

    private void publishPartyState(String type, boolean snapshot) {
        WatchPartyModels.PlaybackState state = captureWatchPartyState();
        if (state == null) return;
        type = WatchPartyPublishPolicy.effectiveType(type, snapshot, state.media, roomMedia());
        WatchPartyManager.get().sendPlayback(type, state, snapshot);
    }

    private WatchPartyModels.MediaDescriptor roomMedia() {
        WatchPartyModels.Snapshot snapshot = WatchPartyManager.get().getSnapshot();
        return snapshot == null || snapshot.room == null || snapshot.room.playback == null ? null : snapshot.room.playback.media;
    }

    private void applyCurrentPartyState() {
        WatchPartyModels.Snapshot snapshot = WatchPartyManager.get().getSnapshot();
        if (snapshot != null) applyPartyState(snapshot.room.playback, "SNAPSHOT");
    }

    private void applyPartyState(WatchPartyModels.PlaybackState state, String type) {
        if (state != null && state.media != null) authoritativePartyState = state;
        state = authoritativePartyState;
        if (state == null || state.media == null || mService == null || !isOwner()) return;
        if (state.idle) {
            applyPartyIdleState();
            return;
        }
        WatchPartyModels.MediaDescriptor current = getWatchPartyMedia();
        if (current == null || !current.sameEpisode(state.media)) {
            // Followers adopt the room media; the active controller owns the media choice, so an
            // echoed room state must not drag it back to the previous title while it switches.
            if (WatchPartyPublishPolicy.shouldAdoptRoomMedia(WatchPartyManager.get().isActiveController(), current, state.media)) {
                onWatchPartyMediaChanged(state.media);
            }
            return;
        }
        applyingPartyState = true;
        WatchPartyPlaybackCoordinator.Result result = partyCoordinator.apply(partyPlayer, state, WatchPartyManager.get().serverNow(), System.currentTimeMillis());
        if (result.temporarySpeed()) {
            App.removeCallbacks(restorePartySpeed);
            App.post(restorePartySpeed, 2500);
        }
        App.removeCallbacks(clearPartyApplying);
        App.post(clearPartyApplying, 500);
    }

    /** A follower in an idle room blanks the player and clears the detail until the host loads again. */
    private void applyPartyIdleState() {
        applyingPartyState = true;
        if (mService != null && isOwner()) {
            try {
                player().stop();
            } catch (Exception ignored) {
            }
        }
        onWatchPartyIdle();
        App.removeCallbacks(clearPartyApplying);
        App.post(clearPartyApplying, 500);
    }

    /** Player screens override this to clear the title/episode panel while waiting for the host. */
    protected void onWatchPartyIdle() {
    }

    private void restorePartySpeed() {
        WatchPartyModels.Snapshot snapshot = WatchPartyManager.get().getSnapshot();
        if (snapshot == null || mService == null) return;
        applyingPartyState = true;
        partyCoordinator.suppressLocalEvents(System.currentTimeMillis(), 300);
        player().setSpeed((float) snapshot.room.playback.speed);
        App.removeCallbacks(clearPartyApplying);
        App.post(clearPartyApplying, 300);
    }
}
