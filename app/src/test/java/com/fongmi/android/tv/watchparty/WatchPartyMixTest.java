package com.fongmi.android.tv.watchparty;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class WatchPartyMixTest {

    @Test
    public void midpointKeepsBothSidesAtTheirNormalLevel() {
        assertEquals(1f, WatchPartyMix.voiceGain(WatchPartyMix.NEUTRAL), 0.0001f);
        assertEquals(1f, WatchPartyMix.videoGain(WatchPartyMix.NEUTRAL), 0.0001f);
        assertEquals(100, WatchPartyMix.voicePercent(WatchPartyMix.NEUTRAL));
        assertEquals(100, WatchPartyMix.videoPercent(WatchPartyMix.NEUTRAL));
    }

    @Test
    public void voiceOnlyEndMutesTheMovieAndBoostsVoicesToTheCap() {
        assertEquals(WatchPartyRemoteVolume.MAX, WatchPartyMix.voiceGain(WatchPartyMix.VOICE_ONLY), 0.0001f);
        assertEquals(0f, WatchPartyMix.videoGain(WatchPartyMix.VOICE_ONLY), 0.0001f);
        assertEquals(200, WatchPartyMix.voicePercent(WatchPartyMix.VOICE_ONLY));
        assertEquals(0, WatchPartyMix.videoPercent(WatchPartyMix.VOICE_ONLY));
    }

    @Test
    public void videoOnlyEndMutesVoicesAndKeepsTheMovie() {
        assertEquals(0f, WatchPartyMix.voiceGain(WatchPartyMix.VIDEO_ONLY), 0.0001f);
        assertEquals(1f, WatchPartyMix.videoGain(WatchPartyMix.VIDEO_ONLY), 0.0001f);
        assertEquals(0, WatchPartyMix.voicePercent(WatchPartyMix.VIDEO_ONLY));
        assertEquals(100, WatchPartyMix.videoPercent(WatchPartyMix.VIDEO_ONLY));
    }

    @Test
    public void movieIsNeverBoostedAboveTheUserVolume() {
        for (int percent = WatchPartyMix.VIDEO_ONLY; percent <= WatchPartyMix.NEUTRAL; percent++) {
            assertEquals(1f, WatchPartyMix.videoGain(percent), 0.0001f);
        }
        for (int percent = WatchPartyMix.NEUTRAL; percent <= WatchPartyMix.VOICE_ONLY; percent++) {
            assertTrue(WatchPartyMix.videoGain(percent) <= 1f);
        }
    }

    @Test
    public void mixIsMonotonicInBothDirections() {
        for (int percent = WatchPartyMix.VIDEO_ONLY; percent < WatchPartyMix.VOICE_ONLY; percent++) {
            assertTrue(WatchPartyMix.voiceGain(percent) <= WatchPartyMix.voiceGain(percent + 1));
            assertTrue(WatchPartyMix.videoGain(percent) >= WatchPartyMix.videoGain(percent + 1));
        }
    }

    @Test
    public void outOfRangeValuesAreClamped() {
        assertEquals(WatchPartyMix.VIDEO_ONLY, WatchPartyMix.clamp(-20));
        assertEquals(WatchPartyMix.VOICE_ONLY, WatchPartyMix.clamp(140));
        assertEquals(WatchPartyMix.voiceGain(-20), WatchPartyMix.voiceGain(WatchPartyMix.VIDEO_ONLY), 0.0001f);
        assertEquals(WatchPartyMix.videoGain(140), WatchPartyMix.videoGain(WatchPartyMix.VOICE_ONLY), 0.0001f);
    }

    @Test
    public void perMemberVolumeIsMultipliedWithTheMixAndCapped() {
        assertEquals(1f, WatchPartyMix.effectiveRemoteGain(1f, WatchPartyMix.NEUTRAL), 0.0001f);
        assertEquals(1.5f, WatchPartyMix.effectiveRemoteGain(1f, 75), 0.0001f);
        assertEquals(1.5f, WatchPartyMix.effectiveRemoteGain(1.5f, WatchPartyMix.NEUTRAL), 0.0001f);
        // The per-member 200% slider and the 200% voice end together must not exceed the cap.
        assertEquals(WatchPartyRemoteVolume.MAX, WatchPartyMix.effectiveRemoteGain(WatchPartyRemoteVolume.MAX, WatchPartyMix.VOICE_ONLY), 0.0001f);
        assertEquals(0f, WatchPartyMix.effectiveRemoteGain(1.5f, WatchPartyMix.VIDEO_ONLY), 0.0001f);
    }
}
