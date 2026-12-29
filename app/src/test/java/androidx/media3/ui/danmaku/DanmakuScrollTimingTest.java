package androidx.media3.ui.danmaku;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/**
 * Pins the fixed-speed arithmetic of the patched danmaku engine.
 *
 * <p>Default scrolling keeps one global duration, so longer danmaku move faster. With
 * 滚动弹幕固定速度 enabled the speed is pinned to {@code viewWidth / duration} and each danmaku's
 * on-screen time becomes {@code (viewWidth + danmakuWidth) / speed} — the same behaviour as
 * PiliPlus's canvas_danmaku {@code scrollFixedVelocity}.
 */
public class DanmakuScrollTimingTest {

    @Test
    public void defaultModeKeepsTheGlobalDuration() {
        assertEquals(8000L, DanmakuScrollTiming.scrollDurationMs(8000L, false, 1000, 0f));
        assertEquals(8000L, DanmakuScrollTiming.scrollDurationMs(8000L, false, 1000, 900f));
    }

    @Test
    public void fixedVelocityScalesDurationWithDanmakuWidth() {
        // A zero-width danmaku still crosses in the configured duration, ...
        assertEquals(8000L, DanmakuScrollTiming.scrollDurationMs(8000L, true, 1000, 0f));
        // ... while a half-screen-wide one takes 1.5x as long, keeping the velocity identical.
        assertEquals(12000L, DanmakuScrollTiming.scrollDurationMs(8000L, true, 1000, 500f));
        // Twice the width, twice the time.
        assertEquals(16000L, DanmakuScrollTiming.scrollDurationMs(8000L, true, 1000, 1000f));
    }

    @Test
    public void fixedVelocityKeepsVelocityConstant() {
        int viewWidth = 1080;
        long base = 7000L;
        float expectedVelocity = (float) viewWidth / (float) base;
        for (float width : new float[]{0f, 120f, 480f, 1080f, 2400f}) {
            long duration = DanmakuScrollTiming.scrollDurationMs(base, true, viewWidth, width);
            float velocity = ((float) viewWidth + width) / (float) duration;
            assertEquals("width=" + width, expectedVelocity, velocity, expectedVelocity * 0.01f);
        }
    }

    @Test
    public void nonPositiveViewWidthFallsBackToGlobalDuration() {
        assertEquals(8000L, DanmakuScrollTiming.scrollDurationMs(8000L, true, 0, 500f));
        assertEquals(8000L, DanmakuScrollTiming.scrollDurationMs(8000L, true, -1, 500f));
    }

    @Test
    public void durationIsNeverBelowOneMillisecond() {
        assertEquals(1L, DanmakuScrollTiming.scrollDurationMs(0L, false, 1000, 0f));
        assertEquals(1L, DanmakuScrollTiming.scrollDurationMs(0L, true, 1000, 0f));
        assertEquals(1L, DanmakuScrollTiming.scrollDurationMs(-5L, true, 1000, 10f));
    }
}
