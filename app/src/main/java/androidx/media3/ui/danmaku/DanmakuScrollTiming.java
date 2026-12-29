/*
 * PickTV addition to the patched danmaku engine (see DanmakuPainter / DanmakuTrackManager).
 *
 * Media3's scrolling danmaku all share one global on-screen duration, so a longer danmaku travels
 * faster. PiliPlus's canvas_danmaku offers "滚动弹幕固定速度" (scrollFixedVelocity) instead: the
 * speed is pinned to viewWidth / duration and a danmaku's duration grows with its own width.
 *
 * This helper holds that arithmetic so it can be unit-tested without an Android device; it is a new
 * class in the patched package, so it never collides with the prebuilt AAR.
 */
package androidx.media3.ui.danmaku;

final class DanmakuScrollTiming {

    private DanmakuScrollTiming() {
    }

    /**
     * On-screen duration for one scrolling danmaku.
     *
     * @param baseDurationMs global scrolling duration (already adjusted by the speed factor)
     * @param fixedVelocity  whether the fixed-speed mode is enabled
     * @param viewWidth      overlay width in px; a non-positive width falls back to the global value
     * @param measuredWidth  measured width of this danmaku in px
     */
    static long scrollDurationMs(long baseDurationMs, boolean fixedVelocity, int viewWidth, float measuredWidth) {
        if (!fixedVelocity || viewWidth <= 0) return Math.max(1L, baseDurationMs);
        // velocity = viewWidth / baseDurationMs  =>  duration = distance / velocity
        return Math.max(1L, (long) ((float) baseDurationMs * ((float) viewWidth + measuredWidth) / (float) viewWidth));
    }
}
