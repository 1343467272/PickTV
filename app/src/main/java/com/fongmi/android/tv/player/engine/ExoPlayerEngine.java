package com.fongmi.android.tv.player.engine;

import android.os.HandlerThread;

import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.MediaEdition;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.Tracks;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.bean.Track;
import com.fongmi.android.tv.player.effect.video.ExoVideoEffectController;
import com.fongmi.android.tv.player.exo.ErrorMsgProvider;
import com.fongmi.android.tv.player.exo.ExoPreload;
import com.fongmi.android.tv.player.exo.ExoUtil;
import com.fongmi.android.tv.player.exo.TrackUtil;
import com.fongmi.android.tv.player.subtitle.DualTextTrackSelector;
import com.fongmi.android.tv.setting.DecodeSetting;
import com.fongmi.android.tv.setting.VideoSetting;
import com.fongmi.android.tv.utils.ResUtil;

import java.util.List;
import java.util.concurrent.TimeUnit;

public class ExoPlayerEngine implements PlayerEngine {

    private final ErrorMsgProvider provider;
    private final ExoVideoEffectController videoEffect = new ExoVideoEffectController();
    private PlaySpec spec;
    private Player player;
    private int decode;
    /** Bounded retries used to re-open a stream whose real container differs from its URL. */
    private final FormatRetryPolicy formatRetry = new FormatRetryPolicy();
    /** Playback thread, shared with the preload manager (see the constructor). */
    private final HandlerThread playbackThread;

    /** Next-episode pipeline: preloaded source, the item queued behind the current one. */
    private ExoPreload preload;
    private PlaySpec preloadSpec;
    private MediaItem preloadItem;
    private boolean preloadAttached;

    /** Output settings the current player was built with; see {@link #needsRebuildForOutputSettings()}. */
    private boolean tunnel;
    private boolean passThrough;
    private int dolbyVisionPolicy;

    public ExoPlayerEngine(int decode, Player.Listener listener) {
        // One looper for playback and preloading: media3's PreloadMediaSource is prepared by the
        // player on its playback thread and asserts that this is the preload manager's looper too.
        // Two separate loopers made every adoption fail with ERROR_CODE_FAILED_RUNTIME_CHECK.
        playbackThread = new HandlerThread("PickTV:Playback");
        playbackThread.start();
        this.player = ExoUtil.buildPlayer(decode, listener, playbackThread.getLooper());
        this.provider = new ErrorMsgProvider();
        this.decode = decode;
        captureOutputSettings();
        applyVideoEffect();
    }

    @Override
    public Player getPlayer() {
        return player;
    }

    @Override
    public void release() {
        clearPreload();
        if (preload != null) {
            preload.release();
            preload = null;
        }
        player.release();
        playbackThread.quitSafely();
    }

    @Override
    public Player rebuild(Player.Listener listener) {
        clearPreload();
        if (preload != null) {
            preload.release();
            preload = null;
        }
        player.release();
        formatRetry.reset();
        player = ExoUtil.buildPlayer(decode, listener, playbackThread.getLooper());
        captureOutputSettings();
        applyVideoEffect();
        return player;
    }

    /**
     * Applies the configured video quality preset (see {@link VideoSetting}).
     *
     * <p>Silently skipped when Media3 reports the current video pipeline cannot carry effects (DRM,
     * tunneling, an unsupported renderer/format) or when applying them throws, so a quality setting
     * can never break playback.</p>
     */
    private void applyVideoEffect() {
        if (!(player instanceof ExoPlayer exo)) return;
        try {
            if (VideoSetting.isEnabled() && exo.getVideoEffectsSupport() == ExoPlayer.VIDEO_EFFECTS_SUPPORTED) videoEffect.apply(exo, VideoSetting.getProfile());
            else videoEffect.clear(exo);
        } catch (Throwable ignored) {
        }
    }

    /**
     * Applies the output settings Media3 can change on a running player. Tunneling lives in the
     * track selector, so it does not need a new player; Dolby Vision policy, audio passthrough and
     * the decoder choice are baked into the renderers and only take effect on the next build.
     */
    public void applyOutputSettings() {
        if (!(player instanceof ExoPlayer)) return;
        DualTextTrackSelector selector = DualTextTrackSelector.getActive();
        if (selector == null) return;
        try {
            DefaultTrackSelector delegate = selector.delegate();
            DefaultTrackSelector.Parameters.Builder builder = delegate.getParameters().buildUpon();
            builder.setTunnelingEnabled(DecodeSetting.isTunnelingEnabled());
            if (DecodeSetting.isPreferAAC()) builder.setPreferredAudioMimeType(MimeTypes.AUDIO_AAC);
            delegate.setParameters(builder.build());
            tunnel = DecodeSetting.isTunnelingEnabled();
        } catch (RuntimeException ignored) {
            // A stale selector must never interrupt playback.
        }
    }

    /**
     * True when a renderer-level output setting changed after this player was built. Callers may
     * surface it, but they must not rebuild the player mid-playback just for it.
     */
    public boolean needsRebuildForOutputSettings() {
        return tunnel != DecodeSetting.isTunnelingEnabled()
                || passThrough != DecodeSetting.isAudioPassThrough()
                || dolbyVisionPolicy != DecodeSetting.getDolbyVisionOutputPolicy();
    }

    private void captureOutputSettings() {
        tunnel = DecodeSetting.isTunnelingEnabled();
        passThrough = DecodeSetting.isAudioPassThrough();
        dolbyVisionPolicy = DecodeSetting.getDolbyVisionOutputPolicy();
    }

    @Override
    public boolean isRepeatOne() {
        return player.getRepeatMode() == Player.REPEAT_MODE_ONE;
    }

    @Override
    public void setRepeatOne(boolean repeat) {
        player.setRepeatMode(repeat ? Player.REPEAT_MODE_ONE : Player.REPEAT_MODE_OFF);
    }

    @Override
    public int getDecode() {
        return decode;
    }

    @Override
    public void setDecode(int decode) {
        clearPreload();
        this.decode = decode;
        // The preloader built its renderers for the old decoder, so it has to be rebuilt lazily.
        if (preload != null) {
            preload.release();
            preload = null;
        }
    }

    @Override
    public boolean isHard() {
        return decode == HARD;
    }

    @Override
    public String getDecodeText() {
        return ResUtil.getStringArray(R.array.select_decode)[decode];
    }

    @Override
    public void start(PlaySpec spec) {
        this.spec = spec;
        clearPreload();
        formatRetry.reset();
        startInternal();
    }

    @Override
    public void start(PlaySpec spec, long position, boolean play) {
        this.spec = spec;
        clearPreload();
        formatRetry.reset();
        player.setMediaItem(ExoUtil.getMediaItem(spec, decode), Math.max(0, position));
        player.prepare();
        player.setPlayWhenReady(play);
    }

    /**
     * Prepares the next media off screen. The manager parses the container, selects tracks and pulls
     * a few seconds of samples from {@code startPositionMs}; once it reports ready the prepared
     * source is appended behind the playing item, so switching is a {@code seekTo(index, position)}
     * instead of a fresh prepare.
     */
    @Override
    public boolean preload(PlaySpec spec, long startPositionMs, Runnable onReady, Runnable onError) {
        if (spec == null || spec.getUrl() == null) return false;
        if (player.getMediaItemCount() == 0) return false;
        if (player.getPlaybackState() == Player.STATE_IDLE || player.isCurrentMediaItemLive()) return false;
        MediaItem item = ExoUtil.getMediaItem(spec.checkUa(), decode);
        clearPreload();
        preloadSpec = spec;
        preloadItem = item;
        if (preloader().start(item, startPositionMs, () -> onPreloadReady(item, onReady), () -> onPreloadError(item, onError))) return true;
        clearPreload();
        return false;
    }

    @Override
    public boolean seekToPreloaded(MediaItem mediaItem, long positionMs) {
        if (!preloadAttached || preloadItem == null) return false;
        if (mediaItem != null && !mediaItem.equals(preloadItem)) return false;
        int index = player.getCurrentMediaItemIndex() + 1;
        if (index >= player.getMediaItemCount()) return false;
        if (!preloadItem.equals(player.getMediaItemAt(index))) return false;
        // The position must equal the one the source was prepared from, otherwise media3 throws the
        // preloaded period away and re-buffers from scratch.
        player.seekTo(index, Math.max(0, positionMs));
        return true;
    }

    @Override
    public PlaySpec takePreloaded(MediaItem mediaItem) {
        if (!preloadAttached || preloadItem == null || !preloadItem.equals(mediaItem)) return null;
        PlaySpec next = preloadSpec;
        spec = next;
        preloadSpec = null;
        preloadItem = null;
        preloadAttached = false;
        formatRetry.reset();
        // Keep the playlist at one item: the episodes before this one are watched.
        int index = player.getCurrentMediaItemIndex();
        if (index > 0) player.removeMediaItems(0, index);
        return next;
    }

    @Override
    public void clearPreload() {
        preloadSpec = null;
        preloadItem = null;
        preloadAttached = false;
        if (preload != null) preload.clear();
        if (player == null) return;
        int index = player.getCurrentMediaItemIndex() + 1;
        if (index > 0 && index < player.getMediaItemCount()) player.removeMediaItems(index, player.getMediaItemCount());
    }

    private void onPreloadReady(MediaItem item, Runnable onReady) {
        if (preloadItem != item || preloadAttached) return;
        MediaSource source = preloader().take();
        if (source == null) {
            clearPreload();
            return;
        }
        preloadAttached = true;
        if (player instanceof ExoPlayer exo) exo.addMediaSource(source);
        else {
            preloadAttached = false;
            return;
        }
        if (onReady != null) onReady.run();
    }

    private void onPreloadError(MediaItem item, Runnable onError) {
        if (preloadItem != item) return;
        clearPreload();
        if (onError != null) onError.run();
    }

    private ExoPreload preloader() {
        if (preload == null) preload = new ExoPreload(decode, playbackThread.getLooper());
        return preload;
    }

    @Override
    public void setMetadata(MediaMetadata data) {
        MediaItem current = player.getCurrentMediaItem();
        if (current != null) player.replaceMediaItem(player.getCurrentMediaItemIndex(), current.buildUpon().setMediaMetadata(data).build());
    }

    @Override
    public boolean isLive() {
        return player.getDuration() < TimeUnit.MINUTES.toMillis(1) || player.isCurrentMediaItemLive();
    }

    @Override
    public boolean isVod() {
        return player.getDuration() > TimeUnit.MINUTES.toMillis(1) && !player.isCurrentMediaItemLive();
    }

    @Override
    public void setTrack(List<Track> tracks) {
        TrackUtil.setTrackSelection(player, tracks);
    }

    @Override
    public void resetTrack() {
        TrackUtil.reset(player);
    }

    @Override
    public boolean haveTrack(int type) {
        return TrackUtil.count(getCurrentTracks(), type) > 0;
    }

    @Override
    public Tracks getCurrentTracks() {
        return player.getCurrentTracks();
    }

    @Override
    public boolean haveTitle() {
        return !player.getCurrentMediaEditions().isEmpty();
    }

    @Override
    public List<MediaEdition> getCurrentMediaTitles() {
        return player.getCurrentMediaEditions();
    }

    @Override
    public String getErrorMessage(PlaybackException e) {
        return provider.get(e);
    }

    @Override
    public ErrorAction handleError(PlaybackException e) {
        return switch (e.errorCode) {
            case PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW -> seekToDefaultPosition();
            case PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED, PlaybackException.ERROR_CODE_DECODING_FAILED -> ErrorAction.DECODE;
            case PlaybackException.ERROR_CODE_IO_UNSPECIFIED, PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED, PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED, PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED, PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED -> retryFormat(e.errorCode);
            default -> ErrorAction.FATAL;
        };
    }

    private void startInternal() {
        startInternal(C.TIME_UNSET);
    }

    private void startInternal(long position) {
        player.setMediaItem(ExoUtil.getMediaItem(spec, decode), position);
        player.prepare();
        player.play();
    }

    private ErrorAction seekToDefaultPosition() {
        player.seekToDefaultPosition();
        player.prepare();
        return ErrorAction.RECOVERED;
    }

    /**
     * Re-opens the stream with the container type suggested by the parse error, which is how a
     * "disguised" stream (an HLS manifest served from a {@code .mp4}/extension-less URL, or the
     * opposite) gets a second chance. {@link FormatRetryPolicy} bounds it, so a stream that keeps
     * failing ends up as a real error instead of restarting playback forever.
     */
    private ErrorAction retryFormat(int errorCode) {
        String format = formatRetry.next(spec.getFormat(), ExoUtil.getMimeType(errorCode));
        if (format == null) return ErrorAction.FATAL;
        spec.setFormat(format);
        startInternal(player.getCurrentPosition());
        return ErrorAction.RECOVERED;
    }
}
