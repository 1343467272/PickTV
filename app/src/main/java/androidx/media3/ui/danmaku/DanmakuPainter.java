/*
 * Patched copy of DanmakuPainter from the vendored danmaku engine AAR (app/libs/lib-ui-danmaku-release.aar,
 * Media3 danmaku UI module, Apache License 2.0). Kept in-tree as source because PickTV adds the
 * "rolling danmaku fixed speed" option (scrollFixedVelocity), which the prebuilt AAR cannot express:
 * its scrolling duration is global, while the fixed-speed mode (same semantics as PiliPlus
 * canvas_danmaku's scrollFixedVelocity) needs a per-danmaku duration of
 * (viewWidth + measuredWidth) / (viewWidth / durationMs).
 *
 * The replaced classes are stripped from that AAR at build time by the
 * stripDanmakuEngineClasses Gradle task; re-verify this file if the AAR is ever upgraded.
 */
package androidx.media3.ui.danmaku;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import androidx.annotation.Nullable;
import androidx.media3.common.util.Util;
import androidx.media3.ui.danmaku.DanmakuConfig;
import androidx.media3.ui.danmaku.DanmakuMeasurement;
import androidx.media3.ui.danmaku.DanmakuRenderItem;
import androidx.media3.ui.danmaku.PaintColorState;
import androidx.media3.ui.danmaku.ShadowPaintState;
import java.util.List;

final class DanmakuPainter {
    private static final float DARK_LUMINANCE_THRESHOLD = 0.5f;
    private static final float COLORFUL_SATURATION = 0.55f;
    private static final float COLORFUL_VALUE = 1.0f;
    private static final float GRADIENT_HUE_OFFSET = 117.0f;
    private static final int[] GENERATED_GRADIENT = new int[0];
    private final Paint fillPaint = new Paint(1);
    private final Paint strokePaint = new Paint(1);
    private final Matrix gradientMatrix = new Matrix();
    private final float[] hsv = new float[3];
    private final PaintColorState fillState = new PaintColorState();
    private final PaintColorState strokeState = new PaintColorState();
    private final ShadowPaintState shadowState = new ShadowPaintState();
    private final DisplayMetrics displayMetrics;
    private DanmakuConfig config = DanmakuConfig.DEFAULT;
    private float textSizePx;
    private float trackHeight;
    private float currentPaintSizePx;
    private float lastStrokeWidth = -1.0f;

    DanmakuPainter(DisplayMetrics displayMetrics) {
        this.displayMetrics = displayMetrics;
        this.fillPaint.setStyle(Paint.Style.FILL);
        this.strokePaint.setStyle(Paint.Style.STROKE);
        this.setConfig(DanmakuConfig.DEFAULT);
    }

    private static int computeShadowColor(int textColor) {
        float blue;
        float green;
        float red = (float)Color.red((int)textColor) / 255.0f;
        float luminance = 0.2126f * red + 0.7152f * (green = (float)Color.green((int)textColor) / 255.0f) + 0.0722f * (blue = (float)Color.blue((int)textColor) / 255.0f);
        return luminance < 0.5f ? -1 : -16777216;
    }

    private static int applyAlpha(int color, float alpha) {
        int clampedAlpha = (int)(255.0f * Util.constrainValue((float)alpha, (float)0.0f, (float)1.0f));
        return color & 0xFFFFFF | clampedAlpha << 24;
    }

    private static float hueOf(int textHash) {
        return (float)Math.abs(textHash) * 137.508f % 360.0f;
    }

    void setConfig(DanmakuConfig config) {
        if (this.config.styleMode == 1 && config.styleMode != 1) {
            this.shadowState.clearIfSet(this.fillPaint);
        }
        this.config = config;
        this.textSizePx = this.resolveTextSizePx(config.textSizeSp);
        float strokeWidthPx = this.textSizePx * config.strokeWidthMultiplier;
        this.trackHeight = this.textSizePx * config.lineSpacing;
        Typeface typeface = config.typeface != null ? config.typeface : Typeface.DEFAULT;
        this.fillPaint.setTextSize(this.textSizePx);
        this.fillPaint.setFakeBoldText(config.textBold);
        this.fillPaint.setTypeface(typeface);
        this.strokePaint.setTextSize(this.textSizePx);
        this.strokePaint.setStrokeWidth(strokeWidthPx);
        this.strokePaint.setFakeBoldText(config.textBold);
        this.strokePaint.setTypeface(typeface);
        this.currentPaintSizePx = this.textSizePx;
        this.shadowState.invalidate();
        this.lastStrokeWidth = strokeWidthPx;
        this.fillState.reset();
        this.strokeState.reset();
    }

    float textSizePx() {
        return this.textSizePx;
    }

    float trackHeight() {
        return this.trackHeight;
    }

    float resolveTextSizePx(float textSizeSp) {
        return TypedValue.applyDimension((int)2, (float)textSizeSp, (DisplayMetrics)this.displayMetrics) * this.config.textScale;
    }

    float measureWidth(DanmakuRenderItem item) {
        float sizePx = item.textSizeSp > 0.0f ? this.resolveTextSizePx(item.textSizeSp) : this.textSizePx;
        this.fillPaint.setTextSize(sizePx);
        float width = this.fillPaint.measureText(item.text);
        this.fillPaint.setTextSize(this.textSizePx);
        return width;
    }

    void remeasure(List<DanmakuRenderItem> items) {
        for (int i = 0; i < items.size(); ++i) {
            float sizePx;
            DanmakuRenderItem item = items.get(i);
            float f = sizePx = item.textSizeSp > 0.0f ? this.resolveTextSizePx(item.textSizeSp) : this.textSizePx;
            if (this.fillPaint.getTextSize() != sizePx) {
                this.fillPaint.setTextSize(sizePx);
            }
            item.measuredWidth = this.fillPaint.measureText(item.text);
        }
        this.fillPaint.setTextSize(this.textSizePx);
    }

    DanmakuMeasurement measurement(int poolGeneration, int configGeneration) {
        return new DanmakuMeasurement(poolGeneration, configGeneration, this.textSizePx, this.config.textScale, this.displayMetrics, this.config.typeface != null ? this.config.typeface : Typeface.DEFAULT, this.config.textBold);
    }

    void beginFrame() {
        this.currentPaintSizePx = this.textSizePx;
        this.fillPaint.setTextSize(this.textSizePx);
        this.strokePaint.setTextSize(this.textSizePx);
    }

    boolean draw(@Nullable Canvas canvas, DanmakuRenderItem item, long currentMs, int viewWidth, int viewHeight) {
        boolean alive;
        float y;
        float x;
        long elapsedMs = currentMs - item.activatedTimeMs;
        float sizePx = item.textSizeSp > 0.0f ? this.resolveTextSizePx(item.textSizeSp) : this.textSizePx;
        this.setPaintSize(sizePx);
        switch (item.type) {
            case 1: {
                float speed = ((float)viewWidth + item.measuredWidth) / (float)this.scrollDurationMs(viewWidth, item.measuredWidth);
                x = (float)viewWidth - speed * (float)elapsedMs;
                y = this.baseline(item.trackIndex, item.trackSpan);
                alive = x + item.measuredWidth > 0.0f;
                break;
            }
            case 6: {
                float reverseSpeed = ((float)viewWidth + item.measuredWidth) / (float)this.scrollDurationMs(viewWidth, item.measuredWidth);
                x = -item.measuredWidth + reverseSpeed * (float)elapsedMs;
                y = this.baseline(item.trackIndex, item.trackSpan);
                alive = x < (float)viewWidth;
                break;
            }
            case 5: {
                x = ((float)viewWidth - item.measuredWidth) / 2.0f;
                y = this.baseline(item.trackIndex, item.trackSpan);
                alive = elapsedMs < this.config.fixedDurationMs;
                break;
            }
            case 4: {
                x = ((float)viewWidth - item.measuredWidth) / 2.0f;
                y = this.bottomBaseline(item.trackIndex, item.trackSpan, viewHeight);
                alive = elapsedMs < this.config.fixedDurationMs;
                break;
            }
            case 7: {
                long durationMs = item.durationMs > 0L ? item.durationMs : this.config.fixedDurationMs;
                x = item.x * (float)viewWidth - item.measuredWidth / 2.0f;
                y = item.y * (float)viewHeight;
                alive = elapsedMs < durationMs;
                break;
            }
            default: {
                return false;
            }
        }
        if (!alive) {
            return false;
        }
        if (canvas != null) {
            this.drawAt(canvas, item, x, y, sizePx);
        }
        return true;
    }

    private void drawAt(Canvas canvas, DanmakuRenderItem item, float x, float y, float sizePx) {
        boolean forceWhite = this.shouldForceWhite(item);
        int color = forceWhite ? -1 : this.resolveColor(item);
        int alpha = (int)((float)Color.alpha((int)color) * (1.0f - this.config.transparency));
        this.fillState.apply(this.fillPaint, color, alpha);
        int[] gradientColors = null;
        if (!forceWhite && this.config.colorMode == 3) {
            gradientColors = GENERATED_GRADIENT;
        } else if (!forceWhite && this.config.colorMode == 1 && item.sourceGradientColors != null && item.sourceGradientColors.length >= 2) {
            gradientColors = item.sourceGradientColors;
        }
        if (gradientColors != null) {
            this.buildGradient(item, this.config.colorMode, gradientColors);
            this.gradientMatrix.setTranslate(x, 0.0f);
            item.gradientShader.setLocalMatrix(this.gradientMatrix);
            this.fillPaint.setShader(item.gradientShader);
        }
        this.drawText(canvas, item.text, x, y, color, alpha, sizePx);
        if (gradientColors != null) {
            this.fillPaint.setShader(null);
        }
    }

    private int resolveColor(DanmakuRenderItem item) {
        if (this.config.colorMode != 2) {
            return item.color;
        }
        if (!item.generatedColorResolved) {
            item.generatedColor = this.hsvColor(DanmakuPainter.hueOf(item.textHash));
            item.generatedColorResolved = true;
        }
        return item.generatedColor;
    }

    private boolean shouldForceWhite(DanmakuRenderItem item) {
        return (this.config.colorMode == 2 || this.config.colorMode == 3) && item.forceGeneratedWhite;
    }

    private void buildGradient(DanmakuRenderItem item, int colorMode, int[] sourceColors) {
        if (item.gradientShader != null && item.gradientShaderWidth == item.measuredWidth && item.gradientShaderColorMode == colorMode) {
            return;
        }
        if (sourceColors.length == 0) {
            float hue = DanmakuPainter.hueOf(item.textHash);
            item.gradientShader = new LinearGradient(0.0f, 0.0f, item.measuredWidth, 0.0f, this.hsvColor(hue), this.hsvColor(hue + 117.0f), Shader.TileMode.CLAMP);
        } else if (sourceColors.length == 2) {
            item.gradientShader = new LinearGradient(0.0f, 0.0f, item.measuredWidth, 0.0f, sourceColors[0], sourceColors[1], Shader.TileMode.CLAMP);
        } else {
            float[] positions = new float[sourceColors.length];
            for (int i = 0; i < sourceColors.length; ++i) {
                positions[i] = (float)i / (float)(sourceColors.length - 1);
            }
            item.gradientShader = new LinearGradient(0.0f, 0.0f, item.measuredWidth, 0.0f, sourceColors, positions, Shader.TileMode.CLAMP);
        }
        item.gradientShaderWidth = item.measuredWidth;
        item.gradientShaderColorMode = colorMode;
    }

    private void drawText(Canvas canvas, String text, float x, float y, int textColor, int alpha, float sizePx) {
        switch (this.config.styleMode) {
            case 0: {
                canvas.drawText(text, x, y, this.fillPaint);
                return;
            }
            case 1: {
                int shadowColor = DanmakuPainter.applyAlpha(DanmakuPainter.computeShadowColor(textColor), 1.0f - this.config.shadowTransparency);
                this.shadowState.apply(this.fillPaint, shadowColor, sizePx * this.config.shadowRadiusMultiplier);
                canvas.drawText(text, x, y, this.fillPaint);
                return;
            }
            case 3: {
                this.drawProjection(canvas, text, x, y, textColor, sizePx);
                return;
            }
        }
        float strokeWidth = sizePx * this.config.strokeWidthMultiplier;
        if (this.lastStrokeWidth != strokeWidth) {
            this.strokePaint.setStrokeWidth(strokeWidth);
            this.lastStrokeWidth = strokeWidth;
        }
        this.strokeState.apply(this.strokePaint, DanmakuPainter.computeShadowColor(textColor), alpha);
        canvas.drawText(text, x, y, this.strokePaint);
        canvas.drawText(text, x, y, this.fillPaint);
    }

    private void drawProjection(Canvas canvas, String text, float x, float y, int textColor, float sizePx) {
        this.strokePaint.setStyle(Paint.Style.FILL);
        int projectionAlpha = (int)(255.0f * Util.constrainValue((float)((1.0f - this.config.projectionTransparency) * (1.0f - this.config.transparency)), (float)0.0f, (float)1.0f));
        this.strokeState.apply(this.strokePaint, DanmakuPainter.computeShadowColor(textColor), projectionAlpha);
        canvas.drawText(text, x + sizePx * this.config.projectionOffsetXMultiplier, y + sizePx * this.config.projectionOffsetYMultiplier, this.strokePaint);
        canvas.drawText(text, x, y, this.fillPaint);
        this.strokePaint.setStyle(Paint.Style.STROKE);
    }

    private void setPaintSize(float sizePx) {
        if (this.currentPaintSizePx != sizePx) {
            this.fillPaint.setTextSize(sizePx);
            this.strokePaint.setTextSize(sizePx);
            this.currentPaintSizePx = sizePx;
        }
    }

    private float baseline(int trackIndex, int trackSpan) {
        float trackTop = (float)trackIndex * this.trackHeight;
        return trackTop + ((float)trackSpan * this.trackHeight - this.fillPaint.descent() - this.fillPaint.ascent()) / 2.0f;
    }

    private float bottomBaseline(int trackIndex, int trackSpan, int viewHeight) {
        float trackTop = (float)viewHeight - (float)(trackIndex + trackSpan) * this.trackHeight;
        return trackTop + ((float)trackSpan * this.trackHeight - this.fillPaint.descent() - this.fillPaint.ascent()) / 2.0f;
    }

    private long effectiveScrollDurationMs() {
        return Math.max(1L, (long)((float)this.config.durationMs / Math.max(0.01f, this.config.scrollSpeedFactor)));
    }

    /**
     * Duration a scrolling danmaku of the given width stays on screen.
     *
     * <p>Default behaviour keeps this constant, so longer danmaku travel faster. With
     * {@code scrollFixedVelocity} on, the speed is pinned to {@code viewWidth / duration} and the
     * duration grows with the danmaku width, exactly like PiliPlus's canvas_danmaku.
     */
    private long scrollDurationMs(int viewWidth, float measuredWidth) {
        long base = this.effectiveScrollDurationMs();
        return DanmakuScrollTiming.scrollDurationMs(base, this.config.scrollFixedVelocity, viewWidth, measuredWidth);
    }

    private int hsvColor(float hue) {
        this.hsv[0] = (hue % 360.0f + 360.0f) % 360.0f;
        this.hsv[1] = 0.55f;
        this.hsv[2] = 1.0f;
        return Color.HSVToColor((float[])this.hsv);
    }
}

