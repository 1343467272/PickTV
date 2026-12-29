package com.fongmi.android.tv.player.subtitle;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;

/** Bitmap overlay for the optional libass renderer. */
public final class AssSubtitleView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private LibassBridge bridge;
    private Bitmap bitmap;
    /** Straight ARGB scratch reused by every pass; only the dirty rectangle is filled. */
    private int[] pixels;
    /** Receives left, top, right, bottom of the pixels written by the last pass. */
    private final int[] bounds = new int[4];
    private long positionUs;
    private float scale = 1f;
    private float alpha = 1f;
    private float bottomFraction = 0.08f;
    private boolean enabled = true;

    public AssSubtitleView(Context context, AttributeSet attrs) { super(context, attrs); setWillNotDraw(false); }
    public AssSubtitleView(Context context) { this(context, null); }

    public void setBridge(LibassBridge value) {
        if (bridge == value) return;
        // The session owns and closes the bridge. The view only borrows it;
        // closing here races session reconfiguration and causes double release.
        bridge = value;
        if (bridge != null) bridge.setStyle(scale, bottomFraction);
        clearBitmap();
        invalidate();
    }
    public void setEnabled(boolean value) {
        if (enabled == value) return;
        enabled = value;
        if (!value) clearBitmap();
        invalidate();
    }
    public void setScale(float value) {
        scale = clamp(value, 0.25f, 4f);
        if (bridge != null) bridge.setStyle(scale, bottomFraction);
        render(positionUs);
    }
    public void setAlphaFraction(float value) { alpha = clamp(value, 0f, 1f); invalidate(); }
    public void setBottomFraction(float value) {
        bottomFraction = clamp(value, 0f, 1f);
        if (bridge != null) bridge.setStyle(scale, bottomFraction);
        render(positionUs);
    }

    /** Render a frame at the player clock. Returns false when native rendering is unavailable. */
    public synchronized boolean render(long timeUs) {
        positionUs = Math.max(0, timeUs);
        int width = getWidth();
        int height = getHeight();
        long pixelCount = (long) width * height;
        if (!enabled || bridge == null || !AssSubtitleSupport.isValidDimensions(width, height) ||
                pixelCount > Integer.MAX_VALUE) {
            clearBitmap();
            invalidate();
            return false;
        }
        // A (re)created bitmap holds nothing, so the next pass must compose the
        // whole subtitle again instead of trusting the previous dirty rectangle.
        boolean force = false;
        if (bitmap == null || bitmap.getWidth() != width || bitmap.getHeight() != height) {
            clearBitmap();
            bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            pixels = new int[(int) pixelCount];
            force = true;
        } else if (pixels == null || pixels.length != (int) pixelCount) {
            pixels = new int[(int) pixelCount];
            force = true;
        }
        if (force) {
            // The next drawn frame comes from a different bitmap, so whatever was
            // recorded before it can no longer be trusted: repaint the whole view.
            invalidate();
        }
        int status = bridge.renderInto(positionUs, width, height, pixels, bounds, force);
        if (status == LibassBridge.RENDER_FAILED) {
            clearBitmap();
            invalidate();
            return false;
        }
        if (status != LibassBridge.RENDER_UPDATED && status != LibassBridge.RENDER_CLEARED) return true;
        int left = bounds[0];
        int top = bounds[1];
        int right = bounds[2];
        int bottom = bounds[3];
        int dirtyWidth = right - left;
        int dirtyHeight = bottom - top;
        if (dirtyWidth <= 0 || dirtyHeight <= 0) return true;
        // Push and repaint only the rectangle libass actually touched. hwui
        // still re-uploads the whole texture on a pixel change, but the CPU side
        // no longer copies a full frame every frame.
        bitmap.setPixels(pixels, 0, dirtyWidth, left, top, dirtyWidth, dirtyHeight);
        // A recreated bitmap already invalidated the whole view; Android unions
        // both damage rectangles, so the composed pixels are always presented.
        invalidate(left, top, right, bottom);
        return true;
    }

    /** Test hook: the overlay bitmap currently presented, or null when detached. */
    Bitmap overlayBitmap() {
        return bitmap;
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (!enabled || bitmap == null) return;
        paint.setAlpha((int) (alpha * 255));
        canvas.drawBitmap(bitmap, 0, 0, paint);
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        if (width <= 0 || height <= 0 || bridge == null ||
                (width == oldWidth && height == oldHeight)) return;
        // Layout/rotation can happen between player callbacks. Re-render at
        // the last clock position so an old-size bitmap is never presented.
        post(() -> {
            if (bridge != null && getWidth() > 0 && getHeight() > 0) render(positionUs);
        });
    }

    @Override protected void onDetachedFromWindow() {
        // AssSubtitleSession owns the bridge. Detaching a view must not close
        // a session that may be reattached after a rotation or layout change.
        if (bitmap != null) { bitmap.recycle(); bitmap = null; }
        pixels = null;
        super.onDetachedFromWindow();
    }

    private static float clamp(float value, float min, float max) {
        return Float.isFinite(value) ? Math.max(min, Math.min(max, value)) : min;
    }

    private void clearBitmap() {
        if (bitmap != null) {
            bitmap.recycle();
            bitmap = null;
        }
        pixels = null;
    }
}
