package com.fongmi.android.tv.player;

/**
 * Decides which of the two danmaku renderers paints the overlay.
 *
 * <p>The player view owns the stock bilibili-style danmaku engine
 * ({@code androidx.media3.ui.danmaku.DanmakuController}); on top of it PickTV adds the rich effect
 * overlay ({@link com.fongmi.android.tv.ui.custom.RichDanmakuView}) that draws gradient / badge /
 * bubble / floating-heart danmaku.
 *
 * <p>The overlay may only take over while the user has 高级弹幕特效 enabled and the overlay has
 * already produced its first frame. With that switch off the stock renderer stays in charge, which
 * is the plain piliplus-like danmaku: original colours with a black stroke, honouring every knob in
 * the danmaku settings panel (style, opacity, bold, area, durations, row limits, type filters...)
 * instead of the effect overlay's randomised colours.
 *
 * <p>Keeping the rule as pure functions makes it directly unit-testable without an Android device.
 */
public final class DanmakuRenderer {

    private DanmakuRenderer() {
    }

    /** True when the rich effect overlay should be the visible renderer. */
    public static boolean useRichOverlay(boolean danmakuEnabled, boolean advancedEffects, boolean richReady) {
        return danmakuEnabled && advancedEffects && richReady;
    }

    /** True when the standard (piliplus-style) renderer should be the visible renderer. */
    public static boolean useStandardRenderer(boolean danmakuEnabled, boolean advancedEffects, boolean richReady) {
        return danmakuEnabled && !useRichOverlay(danmakuEnabled, advancedEffects, richReady);
    }
}
