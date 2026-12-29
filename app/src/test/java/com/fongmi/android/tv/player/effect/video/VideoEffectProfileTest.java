package com.fongmi.android.tv.player.effect.video;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Pure-logic coverage for the video quality presets ported from upstream FongMi/TV. */
public class VideoEffectProfileTest {

    @Test
    public void offProfileIsNoOp() {
        assertTrue(VideoEffectProfile.off().isNoOp());
        assertTrue(VideoEffectProfile.of(VideoEffectPreset.OFF).isNoOp());
    }

    @Test
    public void everyExposedPresetChangesSomething() {
        for (int preset = VideoEffectPreset.NATURAL; preset <= VideoEffectPreset.GAME; preset++) {
            assertFalse("preset " + preset + " must not be a no-op", VideoEffectProfile.of(preset).isNoOp());
        }
    }

    @Test
    public void unknownPresetFallsBackToOff() {
        assertTrue(VideoEffectProfile.of(999).isNoOp());
        assertTrue(VideoEffectProfile.of(-3).isNoOp());
        assertTrue(VideoEffectProfile.of(VideoEffectPreset.CUSTOM).isNoOp());
    }

    @Test
    public void customProfileRoundTripsValues() {
        VideoEffectProfile profile = VideoEffectProfile.custom(1.2f, 1.1f, 0.05f, 0.3f, 0.04f, 1.02f, 12f, 30f);
        assertEquals(1.2f, profile.getSaturation(), 0f);
        assertEquals(1.1f, profile.getContrast(), 0f);
        assertEquals(0.05f, profile.getBrightness(), 0f);
        assertEquals(0.3f, profile.getSharpness(), 0f);
        assertEquals(0.04f, profile.getShadowLift(), 0f);
        assertEquals(1.02f, profile.getGamma(), 0f);
        assertEquals(12f, profile.getHue(), 0f);
        assertEquals(30f, profile.getTemperature(), 0f);
        assertFalse(profile.isNoOp());
    }

    @Test
    public void temperatureMovesRedAndBlueInOppositeDirections() {
        VideoEffectProfile warm = VideoEffectProfile.of(VideoEffectPreset.WARM);
        VideoEffectProfile cool = VideoEffectProfile.of(VideoEffectPreset.COOL);
        assertTrue(warm.redGain() > 1f);
        assertTrue(warm.blueGain() < 1f);
        assertTrue(cool.redGain() < 1f);
        assertTrue(cool.blueGain() > 1f);
    }
}
