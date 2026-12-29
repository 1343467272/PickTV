package androidx.media3.ui.danmaku;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Guards the in-tree copy of {@code DanmakuConfig}: it must keep the upstream defaults (the whole
 * engine reads them) and only add the fixed-speed flag.
 */
public class DanmakuConfigTest {

    @Test
    public void upstreamDefaultsAreUnchanged() {
        DanmakuConfig config = DanmakuConfig.DEFAULT;
        assertEquals(8000L, config.durationMs);
        assertEquals(5000L, config.fixedDurationMs);
        assertEquals(14.0f, config.textSizeSp, 0f);
        assertEquals(1.0f, config.textScale, 0f);
        assertEquals(DanmakuConfig.STYLE_STROKE, config.styleMode);
        assertEquals(DanmakuConfig.COLOR_MODE_DEFAULT, config.colorMode);
        assertEquals(150, config.maxOnScreen);
        assertEquals(0.5f, config.scrollAreaRatio, 0f);
        assertEquals(1.4f, config.lineSpacing, 0f);
        assertEquals(1.0f, config.scrollSpeedFactor, 0f);
        assertTrue(config.showScroll && config.showTop && config.showBottom && config.showReverse);
        assertFalse(config.allowScrollOverlap || config.allowTopOverlap || config.allowBottomOverlap || config.allowReverseOverlap);
    }

    @Test
    public void fixedVelocityDefaultsOffAndRoundTrips() {
        assertFalse(DanmakuConfig.DEFAULT.scrollFixedVelocity);
        assertTrue(new DanmakuConfig.Builder().setScrollFixedVelocity(true).build().scrollFixedVelocity);
        // buildUpon must carry it over like every other field.
        assertTrue(DanmakuConfig.DEFAULT.buildUpon().setScrollFixedVelocity(true).build().scrollFixedVelocity);
        assertTrue(new DanmakuConfig.Builder().setScrollFixedVelocity(true).build().buildUpon().build().scrollFixedVelocity);
    }
}
