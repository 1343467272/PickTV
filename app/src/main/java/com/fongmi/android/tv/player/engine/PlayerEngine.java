package com.fongmi.android.tv.player.engine;

import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.MediaEdition;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.Tracks;

import com.fongmi.android.tv.bean.Track;

import java.util.Collections;
import java.util.List;

public interface PlayerEngine {

    int SOFT = 0;
    int HARD = 1;

    Player getPlayer();

    void release();

    Player rebuild(Player.Listener listener);

    int getDecode();

    void setDecode(int decode);

    boolean isHard();

    String getDecodeText();

    void start(PlaySpec spec);

    void start(PlaySpec spec, long position, boolean play);

    void setMetadata(MediaMetadata data);

    boolean isLive();

    boolean isVod();

    void setTrack(List<Track> tracks);

    void resetTrack();

    /** Applies output settings that the running player can pick up without being rebuilt. */
    default void applyOutputSettings() {
    }

    /** True when an output setting changed that only a newly built player can honour. */
    default boolean needsRebuildForOutputSettings() {
        return false;
    }

    boolean haveTrack(int type);

    Tracks getCurrentTracks();

    default boolean haveTitle() {
        return false;
    }

    default boolean isRepeatOne() {
        return false;
    }

    default void setRepeatOne(boolean repeat) {
    }

    default List<MediaEdition> getCurrentMediaTitles() {
        return Collections.emptyList();
    }

    /**
     * Prepares the media that will play next, off screen, so switching to it costs nothing.
     *
     * <p>Implementations with a preload pipeline attach the prepared item right behind the playing
     * one; {@link #seekToPreloaded(MediaItem, long)} then jumps onto it and
     * {@link #takePreloaded(MediaItem)} promotes it to the current media once the player really moved
     * there.</p>
     *
     * @param startPositionMs where the preloaded range starts, i.e. the position playback resumes at
     *                        when the episode is adopted. The pipeline reuses the prepared period only
     *                        when the player seeks to exactly this position, so
     *                        {@link #seekToPreloaded(MediaItem, long)} has to be called with it too
     * @return true when preloading started; {@code onReady} runs when the item can be adopted
     */
    default boolean preload(PlaySpec spec, long startPositionMs, Runnable onReady, Runnable onError) {
        return false;
    }

    /**
     * Jumps to the preloaded item at the position it was prepared from. False when there is nothing
     * preloaded behind the current one.
     */
    default boolean seekToPreloaded(MediaItem mediaItem, long positionMs) {
        return false;
    }

    /**
     * Promotes the preloaded item to the current media after the player moved onto it.
     *
     * @return the spec of the new current media, or null when {@code mediaItem} is not the preloaded one
     */
    default PlaySpec takePreloaded(MediaItem mediaItem) {
        return null;
    }

    /** Drops the preloaded item and the media item queued for it, if any. */
    default void clearPreload() {
    }


    String getErrorMessage(PlaybackException e);

    ErrorAction handleError(PlaybackException e);

    enum ErrorAction {
        RECOVERED,
        DECODE,
        FATAL
    }
}
