package com.fongmi.android.tv.player.exo;

import android.os.Looper;
import androidx.annotation.Nullable;
import androidx.media3.common.MediaItem;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.cache.Cache;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.preload.DefaultPreloadManager;
import androidx.media3.exoplayer.source.preload.MediaSourceFactorySupplier;
import androidx.media3.exoplayer.source.preload.PreloadException;
import androidx.media3.exoplayer.source.preload.PreloadManagerListener;

import com.fongmi.android.tv.App;

/**
 * Wraps media3's {@link DefaultPreloadManager} for exactly one "next" media item.
 *
 * <p>The manager prepares the media source out of band — container parsing, track selection and a
 * few seconds of samples land in the same {@code SimpleCache} the player reads from — so that the
 * player can adopt a source that is already ready instead of paying that cost on screen. Handing the
 * source over with {@link #take()} transfers ownership to the caller; this class then only remembers
 * the adopted item so the manager can forget it when the following preload starts.</p>
 */
public final class ExoPreload {

    /** How far into the next episode the manager prepares before reporting ready. */
    private static final long RANGE_MS = 10_000;
    /**
     * Ceiling for the loader used while preloading, so it can never starve the playing stream.
     * Matches the upstream player's preload budget; a 10s range of a high-bitrate 4K stream needs
     * well over the old 32MB.
     */
    private static final int MAX_BUFFER_BYTES = 64 * 1024 * 1024;

    private static final MediaSourceFactorySupplier SUPPLIER = new MediaSourceFactorySupplier() {

        @Override
        public MediaSource.Factory get() {
            // A dedicated factory per preload: MediaSourceFactory keeps per-call HTTP defaults, and
            // sharing one with the playing source would let headers cross over.
            return ExoUtil.newMediaSourceFactory();
        }

        @Override
        public MediaSourceFactorySupplier setCache(Cache cache) {
            return this;
        }

        @Override
        public MediaSourceFactorySupplier setDataSourceFactory(DataSource.Factory factory) {
            return this;
        }
    };

    private final int decode;
    /** Player playback looper, shared with the preload manager. */
    private final Looper looper;
    private final PreloadManagerListener listener = new PreloadManagerListener() {

        @Override
        public void onCompleted(MediaItem mediaItem) {
            if (!mediaItem.equals(item)) return;
            Runnable callback = ready;
            ready = null;
            if (callback != null) callback.run();
        }

        @Override
        public void onError(PreloadException exception) {
            if (!exception.mediaItem.equals(item)) return;
            Runnable callback = error;
            ready = null;
            error = null;
            if (callback != null) callback.run();
        }
    };

    private DefaultPreloadManager manager;
    private MediaItem item;
    /** Where the preloaded range starts; the player must seek here to reuse the prepared period. */
    private volatile long startPositionMs;
    /** Item handed to the player; the manager drops it once playback really moved onto it. */
    private MediaItem adopted;
    private Runnable ready;
    private Runnable error;

    public ExoPreload(int decode, Looper looper) {
        this.decode = decode;
        this.looper = looper;
    }

    /**
     * Starts preloading {@code mediaItem}. {@code onReady} runs once the manager has a usable source,
     * {@code onError} when the stream cannot be prepared ahead of time (dead URL, unsupported
     * container). Both run on the main thread.
     */
    public boolean start(MediaItem mediaItem, long startPositionMs, Runnable onReady, Runnable onError) {
        clear();
        this.startPositionMs = Math.max(0, startPositionMs);
        manager().add(mediaItem, 0);
        manager().invalidate();
        item = mediaItem;
        ready = onReady;
        error = onError;
        return true;
    }

    /**
     * @return the preloaded source for the current item, or null when it is not ready. Ownership
     * moves to the caller: the player must be the only one using it from now on.
     */
    @Nullable
    public MediaSource take() {
        if (manager == null || item == null) return null;
        MediaSource source = manager.getMediaSource(item);
        // Ownership moved to the caller. Keep the item only so forgetAdopted() can drop the
        // manager's copy once the player really moved onto it; until then clear() must not release
        // a source the player may already have queued.
        adopted = item;
        item = null;
        ready = null;
        error = null;
        return source;
    }

    /** Drops the preloaded source (and its buffers) but keeps the manager for the next episode. */
    public void clear() {
        ready = null;
        error = null;
        if (manager != null && item != null) manager.remove(item);
        item = null;
        forgetAdopted();
    }

    /**
     * Drops the manager's copy of a source the player has taken over. media3 keeps preloaded sources
     * in its ranking map until they are removed, so an adopted item left there would be considered
     * again by the next round of preloading even though it is already on screen.
     */
    public void forgetAdopted() {
        if (manager == null || adopted == null) return;
        manager.remove(adopted);
        adopted = null;
    }

    public void release() {
        clear();
        if (manager == null) return;
        manager.removeListener(listener);
        manager.release();
        manager = null;
    }

    private DefaultPreloadManager manager() {
        if (manager != null) return manager;
        DefaultPreloadManager.Builder builder = new DefaultPreloadManager.Builder(App.get(), ignored -> DefaultPreloadManager.PreloadStatus.specifiedRangeLoaded(startPositionMs, RANGE_MS))
                .setMediaSourceFactorySupplier(SUPPLIER)
                .setRenderersFactory(ExoUtil.newRenderersFactory(decode))
                .setTrackSelectorFactory(ExoUtil.newTrackSelectorFactory())
                .setLoadControl(ExoUtil.newPreloadLoadControl(MAX_BUFFER_BYTES));
        // The player prepares a preloaded source on its playback thread and PreloadMediaSource asserts
        // that this equals the preload looper, so the caller hands us the very looper the player runs
        // on. Left null only when no player looper is known.
        if (looper != null) builder.setPreloadLooper(looper);
        manager = builder.build();
        manager.addListener(listener);
        return manager;
    }
}
