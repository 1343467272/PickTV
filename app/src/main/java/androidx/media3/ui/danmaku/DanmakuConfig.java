/*
 * Patched copy of DanmakuConfig from the vendored danmaku engine AAR (app/libs/lib-ui-danmaku-release.aar,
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

import android.graphics.Typeface;
import androidx.annotation.Nullable;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.common.util.Util;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@UnstableApi
public final class DanmakuConfig {
    public static final int STYLE_NONE = 0;
    public static final int STYLE_SHADOW = 1;
    public static final int STYLE_STROKE = 2;
    public static final int STYLE_PROJECTION = 3;
    public static final int COLOR_MODE_DEFAULT = 1;
    public static final int COLOR_MODE_COLORFUL = 2;
    public static final int COLOR_MODE_GRADIENT = 3;
    public static final DanmakuConfig DEFAULT = new Builder().build();
    private static final float MIN_TEXT_SIZE_SP = 0.01f;
    public final long durationMs;
    public final long fixedDurationMs;
    public final float textSizeSp;
    public final float textScale;
    @Nullable
    public final Typeface typeface;
    public final boolean textBold;
    public final float transparency;
    public final int styleMode;
    public final float shadowTransparency;
    public final float shadowRadiusMultiplier;
    public final float strokeWidthMultiplier;
    public final float projectionOffsetXMultiplier;
    public final float projectionOffsetYMultiplier;
    public final float projectionTransparency;
    public final int maxOnScreen;
    public final int maxScrollLines;
    public final int maxTopLines;
    public final int maxBottomLines;
    public final float scrollAreaRatio;
    public final float lineSpacing;
    public final boolean showScroll;
    public final boolean showTop;
    public final boolean showBottom;
    public final boolean showReverse;
    public final boolean allowScrollOverlap;
    public final boolean allowTopOverlap;
    public final boolean allowBottomOverlap;
    public final boolean allowReverseOverlap;
    public final float scrollSpeedFactor;
    /** When true every scrolling danmaku moves at the same px/ms (PiliPlus scrollFixedVelocity). */
    public final boolean scrollFixedVelocity;
    public final float scrollGapRatio;
    public final boolean showPositioned;
    public final boolean showSubtitle;
    public final boolean showSpecial;
    public final int colorMode;
    public final long timeOffsetMs;

    private DanmakuConfig(Builder builder) {
        this.durationMs = builder.durationMs;
        this.fixedDurationMs = builder.fixedDurationMs;
        this.textSizeSp = builder.textSizeSp;
        this.textScale = builder.textScale;
        this.typeface = builder.typeface;
        this.textBold = builder.textBold;
        this.transparency = builder.transparency;
        this.styleMode = builder.styleMode;
        this.shadowTransparency = builder.shadowTransparency;
        this.shadowRadiusMultiplier = builder.shadowRadiusMultiplier;
        this.strokeWidthMultiplier = builder.strokeWidthMultiplier;
        this.projectionOffsetXMultiplier = builder.projectionOffsetXMultiplier;
        this.projectionOffsetYMultiplier = builder.projectionOffsetYMultiplier;
        this.projectionTransparency = builder.projectionTransparency;
        this.maxOnScreen = builder.maxOnScreen;
        this.maxScrollLines = builder.maxScrollLines;
        this.maxTopLines = builder.maxTopLines;
        this.maxBottomLines = builder.maxBottomLines;
        this.scrollAreaRatio = builder.scrollAreaRatio;
        this.lineSpacing = builder.lineSpacing;
        this.showScroll = builder.showScroll;
        this.showTop = builder.showTop;
        this.showBottom = builder.showBottom;
        this.showReverse = builder.showReverse;
        this.allowScrollOverlap = builder.allowScrollOverlap;
        this.allowTopOverlap = builder.allowTopOverlap;
        this.allowBottomOverlap = builder.allowBottomOverlap;
        this.allowReverseOverlap = builder.allowReverseOverlap;
        this.scrollSpeedFactor = builder.scrollSpeedFactor;
        this.scrollFixedVelocity = builder.scrollFixedVelocity;
        this.scrollGapRatio = builder.scrollGapRatio;
        this.showPositioned = builder.showPositioned;
        this.showSubtitle = builder.showSubtitle;
        this.showSpecial = builder.showSpecial;
        this.colorMode = builder.colorMode;
        this.timeOffsetMs = builder.timeOffsetMs;
    }

    public Builder buildUpon() {
        return new Builder(this);
    }

    public static final class Builder {
        private long durationMs;
        private long fixedDurationMs;
        private float textSizeSp;
        private float textScale;
        @Nullable
        private Typeface typeface;
        private boolean textBold;
        private float transparency;
        private int styleMode;
        private float shadowTransparency;
        private float shadowRadiusMultiplier;
        private float strokeWidthMultiplier;
        private float projectionOffsetXMultiplier;
        private float projectionOffsetYMultiplier;
        private float projectionTransparency;
        private int maxOnScreen;
        private int maxScrollLines;
        private int maxTopLines;
        private int maxBottomLines;
        private float scrollAreaRatio;
        private float lineSpacing;
        private boolean showScroll;
        private boolean showTop;
        private boolean showBottom;
        private boolean showReverse;
        private boolean allowScrollOverlap;
        private boolean allowTopOverlap;
        private boolean allowBottomOverlap;
        private boolean allowReverseOverlap;
        private float scrollSpeedFactor;
        private boolean scrollFixedVelocity;
        private float scrollGapRatio;
        private boolean showPositioned;
        private boolean showSubtitle;
        private boolean showSpecial;
        private int colorMode;
        private long timeOffsetMs;

        public Builder() {
            this.durationMs = 8000L;
            this.fixedDurationMs = 5000L;
            this.textSizeSp = 14.0f;
            this.textScale = 1.0f;
            this.typeface = null;
            this.textBold = false;
            this.transparency = 0.0f;
            this.styleMode = 2;
            this.shadowTransparency = 0.1f;
            this.shadowRadiusMultiplier = 0.15f;
            this.strokeWidthMultiplier = 0.12f;
            this.projectionOffsetXMultiplier = 0.08f;
            this.projectionOffsetYMultiplier = 0.08f;
            this.projectionTransparency = 0.2f;
            this.maxOnScreen = 150;
            this.maxScrollLines = 0;
            this.maxTopLines = 0;
            this.maxBottomLines = 0;
            this.scrollAreaRatio = 0.5f;
            this.lineSpacing = 1.4f;
            this.showScroll = true;
            this.showTop = true;
            this.showBottom = true;
            this.showReverse = true;
            this.allowScrollOverlap = false;
            this.allowTopOverlap = false;
            this.allowBottomOverlap = false;
            this.allowReverseOverlap = false;
            this.scrollSpeedFactor = 1.0f;
            this.scrollFixedVelocity = false;
            this.scrollGapRatio = 0.0f;
            this.showPositioned = true;
            this.showSubtitle = true;
            this.showSpecial = true;
            this.colorMode = 1;
            this.timeOffsetMs = 0L;
        }

        private Builder(DanmakuConfig config) {
            this.durationMs = config.durationMs;
            this.fixedDurationMs = config.fixedDurationMs;
            this.textSizeSp = config.textSizeSp;
            this.textScale = config.textScale;
            this.typeface = config.typeface;
            this.textBold = config.textBold;
            this.transparency = config.transparency;
            this.styleMode = config.styleMode;
            this.shadowTransparency = config.shadowTransparency;
            this.shadowRadiusMultiplier = config.shadowRadiusMultiplier;
            this.strokeWidthMultiplier = config.strokeWidthMultiplier;
            this.projectionOffsetXMultiplier = config.projectionOffsetXMultiplier;
            this.projectionOffsetYMultiplier = config.projectionOffsetYMultiplier;
            this.projectionTransparency = config.projectionTransparency;
            this.maxOnScreen = config.maxOnScreen;
            this.maxScrollLines = config.maxScrollLines;
            this.maxTopLines = config.maxTopLines;
            this.maxBottomLines = config.maxBottomLines;
            this.scrollAreaRatio = config.scrollAreaRatio;
            this.lineSpacing = config.lineSpacing;
            this.showScroll = config.showScroll;
            this.showTop = config.showTop;
            this.showBottom = config.showBottom;
            this.showReverse = config.showReverse;
            this.allowScrollOverlap = config.allowScrollOverlap;
            this.allowTopOverlap = config.allowTopOverlap;
            this.allowBottomOverlap = config.allowBottomOverlap;
            this.allowReverseOverlap = config.allowReverseOverlap;
            this.scrollSpeedFactor = config.scrollSpeedFactor;
            this.scrollFixedVelocity = config.scrollFixedVelocity;
            this.scrollGapRatio = config.scrollGapRatio;
            this.showPositioned = config.showPositioned;
            this.showSubtitle = config.showSubtitle;
            this.showSpecial = config.showSpecial;
            this.colorMode = config.colorMode;
            this.timeOffsetMs = config.timeOffsetMs;
        }

        public Builder setDurationMs(long durationMs) {
            this.durationMs = Math.max(1L, durationMs);
            return this;
        }

        public Builder setFixedDurationMs(long fixedDurationMs) {
            this.fixedDurationMs = Math.max(1L, fixedDurationMs);
            return this;
        }

        public Builder setTextSizeSp(float textSizeSp) {
            this.textSizeSp = Math.max(0.01f, textSizeSp);
            return this;
        }

        public Builder setTextScale(float textScale) {
            this.textScale = Math.max(0.01f, textScale);
            return this;
        }

        public Builder setTypeface(@Nullable Typeface typeface) {
            this.typeface = typeface;
            return this;
        }

        public Builder setTextBold(boolean textBold) {
            this.textBold = textBold;
            return this;
        }

        public Builder setTransparency(float transparency) {
            this.transparency = Util.constrainValue((float)transparency, (float)0.0f, (float)1.0f);
            return this;
        }

        public Builder setStyleMode(int styleMode) {
            this.styleMode = styleMode;
            return this;
        }

        public Builder setShadowTransparency(float shadowTransparency) {
            this.shadowTransparency = Util.constrainValue((float)shadowTransparency, (float)0.0f, (float)1.0f);
            return this;
        }

        public Builder setShadowRadiusMultiplier(float shadowRadiusMultiplier) {
            this.shadowRadiusMultiplier = Util.constrainValue((float)shadowRadiusMultiplier, (float)0.0f, (float)1.0f);
            return this;
        }

        public Builder setStrokeWidthMultiplier(float strokeWidthMultiplier) {
            this.strokeWidthMultiplier = Util.constrainValue((float)strokeWidthMultiplier, (float)0.0f, (float)1.0f);
            return this;
        }

        public Builder setProjectionOffsetXMultiplier(float projectionOffsetXMultiplier) {
            this.projectionOffsetXMultiplier = Util.constrainValue((float)projectionOffsetXMultiplier, (float)0.0f, (float)1.0f);
            return this;
        }

        public Builder setProjectionOffsetYMultiplier(float projectionOffsetYMultiplier) {
            this.projectionOffsetYMultiplier = Util.constrainValue((float)projectionOffsetYMultiplier, (float)0.0f, (float)1.0f);
            return this;
        }

        public Builder setProjectionTransparency(float projectionTransparency) {
            this.projectionTransparency = Util.constrainValue((float)projectionTransparency, (float)0.0f, (float)1.0f);
            return this;
        }

        public Builder setMaxOnScreen(int maxOnScreen) {
            this.maxOnScreen = Math.max(1, maxOnScreen);
            return this;
        }

        public Builder setMaxScrollLines(int maxScrollLines) {
            this.maxScrollLines = Math.max(0, maxScrollLines);
            return this;
        }

        public Builder setMaxTopLines(int maxTopLines) {
            this.maxTopLines = Math.max(0, maxTopLines);
            return this;
        }

        public Builder setMaxBottomLines(int maxBottomLines) {
            this.maxBottomLines = Math.max(0, maxBottomLines);
            return this;
        }

        public Builder setScrollAreaRatio(float scrollAreaRatio) {
            this.scrollAreaRatio = Util.constrainValue((float)scrollAreaRatio, (float)0.01f, (float)1.0f);
            return this;
        }

        public Builder setLineSpacing(float lineSpacing) {
            this.lineSpacing = Math.max(0.01f, lineSpacing);
            return this;
        }

        public Builder setShowScroll(boolean showScroll) {
            this.showScroll = showScroll;
            return this;
        }

        public Builder setShowTop(boolean showTop) {
            this.showTop = showTop;
            return this;
        }

        public Builder setShowBottom(boolean showBottom) {
            this.showBottom = showBottom;
            return this;
        }

        public Builder setShowReverse(boolean showReverse) {
            this.showReverse = showReverse;
            return this;
        }

        public Builder setAllowOverlapping(boolean allowOverlapping) {
            this.allowScrollOverlap = allowOverlapping;
            this.allowTopOverlap = allowOverlapping;
            this.allowBottomOverlap = allowOverlapping;
            this.allowReverseOverlap = allowOverlapping;
            return this;
        }

        public Builder setAllowScrollOverlap(boolean allowScrollOverlap) {
            this.allowScrollOverlap = allowScrollOverlap;
            return this;
        }

        public Builder setAllowTopOverlap(boolean allowTopOverlap) {
            this.allowTopOverlap = allowTopOverlap;
            return this;
        }

        public Builder setAllowBottomOverlap(boolean allowBottomOverlap) {
            this.allowBottomOverlap = allowBottomOverlap;
            return this;
        }

        public Builder setAllowReverseOverlap(boolean allowReverseOverlap) {
            this.allowReverseOverlap = allowReverseOverlap;
            return this;
        }

        public Builder setScrollSpeedFactor(float scrollSpeedFactor) {
            this.scrollSpeedFactor = Math.max(0.01f, scrollSpeedFactor);
            return this;
        }

        /** Fixed-velocity scrolling: all danmaku cross at the same speed instead of the same time. */
        public Builder setScrollFixedVelocity(boolean scrollFixedVelocity) {
            this.scrollFixedVelocity = scrollFixedVelocity;
            return this;
        }

        public Builder setScrollGapRatio(float scrollGapRatio) {
            this.scrollGapRatio = Math.min(5.0f, Math.max(0.0f, scrollGapRatio));
            return this;
        }

        public Builder setShowPositioned(boolean showPositioned) {
            this.showPositioned = showPositioned;
            return this;
        }

        public Builder setShowSubtitle(boolean showSubtitle) {
            this.showSubtitle = showSubtitle;
            return this;
        }

        public Builder setShowSpecial(boolean showSpecial) {
            this.showSpecial = showSpecial;
            return this;
        }

        public Builder setColorMode(int colorMode) {
            this.colorMode = colorMode;
            return this;
        }

        public Builder setTimeOffsetMs(long timeOffsetMs) {
            this.timeOffsetMs = timeOffsetMs;
            return this;
        }

        public DanmakuConfig build() {
            return new DanmakuConfig(this);
        }
    }

    @Documented
    @Retention(value=RetentionPolicy.SOURCE)
    @Target(value={ElementType.FIELD, ElementType.METHOD, ElementType.PARAMETER, ElementType.LOCAL_VARIABLE, ElementType.TYPE_USE})
    public static @interface ColorMode {
    }

    @Documented
    @Retention(value=RetentionPolicy.SOURCE)
    @Target(value={ElementType.FIELD, ElementType.METHOD, ElementType.PARAMETER, ElementType.LOCAL_VARIABLE, ElementType.TYPE_USE})
    public static @interface StyleMode {
    }
}

