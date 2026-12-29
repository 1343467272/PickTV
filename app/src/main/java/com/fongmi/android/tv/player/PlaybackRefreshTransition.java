package com.fongmi.android.tv.player;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.view.PixelCopy;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;

import androidx.media3.ui.PlayerView;

/**
 * Smooths a playback page refresh.
 *
 * <p>Replacing the media item (refresh, episode change) tears down the decoder and the video
 * surface, which used to flash black until the new stream rendered. This keeps the old stream's
 * last frame on top of the player while the refresh runs, then fades it out as soon as the new
 * stream's first frame is on screen — the page appears to dissolve into the next video instead of
 * blinking.</p>
 */
public final class PlaybackRefreshTransition {

    private static final long FADE_MS = 220;
    /** Safety net so a stream that never renders cannot leave the snapshot on screen. */
    private static final long TIMEOUT_MS = 10_000;

    private final Activity activity;
    private final ViewGroup container;
    private final PlayerView playerView;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable timeout = this::fade;
    private ImageView curtain;
    private Bitmap captured;
    private boolean active;

    public PlaybackRefreshTransition(Activity activity, ViewGroup container, PlayerView playerView) {
        this.activity = activity;
        this.container = container;
        this.playerView = playerView;
    }

    /**
     * Snapshots the current frame and then runs {@code refresh} on the main thread. The refresh is
     * deferred until the copy finishes, otherwise the surface would already be black when the copy
     * runs. Any failure just runs the refresh without the overlay.
     */
    public void capture(Runnable refresh) {
        if (active) {
            refresh.run();
            return;
        }
        View surface = playerView == null ? null : playerView.getVideoSurfaceView();
        if (surface == null || surface.getWidth() <= 0 || surface.getHeight() <= 0) {
            refresh.run();
            return;
        }
        Bitmap bitmap;
        try {
            bitmap = Bitmap.createBitmap(surface.getWidth(), surface.getHeight(), Bitmap.Config.ARGB_8888);
        } catch (Throwable e) {
            refresh.run();
            return;
        }
        if (surface instanceof SurfaceView view) {
            try {
                PixelCopy.request(view, bitmap, result -> {
                    if (result == PixelCopy.SUCCESS) show(bitmap);
                    else bitmap.recycle();
                    refresh.run();
                }, handler);
                return;
            } catch (Throwable ignored) {
            }
        } else if (surface instanceof TextureView view) {
            Bitmap snapshot = view.getBitmap();
            bitmap.recycle();
            if (snapshot != null) show(snapshot);
            refresh.run();
            return;
        }
        bitmap.recycle();
        refresh.run();
    }

    /** The new stream rendered its first frame: dissolve the snapshot away. */
    public void firstFrame() {
        if (active) fade();
    }

    public void cancel() {
        handler.removeCallbacks(timeout);
        ImageView view = curtain;
        curtain = null;
        active = false;
        if (view != null) {
            view.animate().cancel();
            container.removeView(view);
        }
        recycle();
    }

    private void show(Bitmap bitmap) {
        if (activity.isFinishing() || activity.isDestroyed()) {
            bitmap.recycle();
            return;
        }
        recycle();
        active = true;
        captured = bitmap;
        ImageView view = new ImageView(activity);
        view.setScaleType(ImageView.ScaleType.FIT_CENTER);
        view.setBackgroundColor(Color.BLACK);
        view.setImageBitmap(bitmap);
        container.addView(view, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        curtain = view;
        handler.removeCallbacks(timeout);
        handler.postDelayed(timeout, TIMEOUT_MS);
    }

    private void fade() {
        handler.removeCallbacks(timeout);
        ImageView view = curtain;
        curtain = null;
        active = false;
        if (view == null) {
            recycle();
            return;
        }
        view.animate().alpha(0f).setDuration(FADE_MS).withEndAction(() -> {
            container.removeView(view);
            recycle();
        }).start();
    }

    private void recycle() {
        if (captured == null) return;
        Bitmap bitmap = captured;
        captured = null;
        if (!bitmap.isRecycled()) bitmap.recycle();
    }
}
