package com.fongmi.android.tv.player;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * The 高级弹幕特效 switch decides which renderer paints the danmaku: with it off the standard
 * (piliplus-style) renderer must own the overlay, with it on the rich effect overlay may take over
 * once it produced a first frame. Regressions here are exactly what made the "off" state draw the
 * effect overlay's randomised colours instead of normal danmaku, so the truth table is pinned.
 */
public class DanmakuRendererTest {

    @Test
    public void standardRendererOwnsTheOverlayWithAdvancedEffectsOff() {
        assertTrue(DanmakuRenderer.useStandardRenderer(true, false, false));
        // Even if the effect overlay already produced a frame, turning the switch off hands the
        // danmaku back to the standard renderer.
        assertTrue(DanmakuRenderer.useStandardRenderer(true, false, true));
        assertFalse(DanmakuRenderer.useRichOverlay(true, false, true));
    }

    @Test
    public void richOverlayWaitsForFirstFrameWhenAdvancedEffectsOn() {
        assertFalse(DanmakuRenderer.useRichOverlay(true, true, false));
        assertTrue(DanmakuRenderer.useStandardRenderer(true, true, false));
        assertTrue(DanmakuRenderer.useRichOverlay(true, true, true));
        assertFalse(DanmakuRenderer.useStandardRenderer(true, true, true));
    }

    @Test
    public void disablingDanmakuLeavesNobodyRendering() {
        for (boolean advanced : new boolean[]{false, true}) {
            for (boolean ready : new boolean[]{false, true}) {
                assertFalse(DanmakuRenderer.useRichOverlay(false, advanced, ready));
                assertFalse(DanmakuRenderer.useStandardRenderer(false, advanced, ready));
            }
        }
    }

    @Test
    public void exactlyOneRendererOwnsTheOverlay() {
        for (boolean enabled : new boolean[]{false, true}) {
            for (boolean advanced : new boolean[]{false, true}) {
                for (boolean ready : new boolean[]{false, true}) {
                    boolean rich = DanmakuRenderer.useRichOverlay(enabled, advanced, ready);
                    boolean standard = DanmakuRenderer.useStandardRenderer(enabled, advanced, ready);
                    assertFalse("both renderers active", rich && standard);
                    assertTrue("no renderer active", rich || standard || !enabled);
                }
            }
        }
    }
}
