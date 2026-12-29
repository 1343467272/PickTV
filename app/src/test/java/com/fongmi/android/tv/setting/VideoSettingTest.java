package com.fongmi.android.tv.setting;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.fongmi.android.tv.player.effect.video.VideoEffectPreset;

import org.junit.Test;

/** Pure-logic coverage for the video quality preset cycle exposed by both settings UIs. */
public class VideoSettingTest {

    @Test
    public void cyclesThroughEveryExposedPreset() {
        boolean[] seen = new boolean[VideoEffectPreset.GAME + 1];
        int preset = VideoEffectPreset.OFF;
        for (int i = 0; i < seen.length; i++) {
            seen[preset] = true;
            preset = VideoSetting.cyclePreset(preset);
        }
        for (boolean value : seen) assertTrue(value);
        assertEquals(VideoEffectPreset.OFF, preset);
    }

    @Test
    public void neverReachesCustomWithoutAnEditor() {
        int preset = VideoEffectPreset.OFF;
        for (int i = 0; i < 40; i++) {
            preset = VideoSetting.cyclePreset(preset);
            assertTrue(preset >= VideoEffectPreset.OFF);
            assertTrue(preset <= VideoEffectPreset.GAME);
        }
    }

    @Test
    public void outOfRangeValueRestartsCycle() {
        assertEquals(VideoEffectPreset.OFF, VideoSetting.cyclePreset(-1));
        assertEquals(VideoEffectPreset.OFF, VideoSetting.cyclePreset(VideoEffectPreset.CUSTOM));
        assertEquals(VideoEffectPreset.OFF, VideoSetting.cyclePreset(VideoEffectPreset.GAME + 10));
    }
}
