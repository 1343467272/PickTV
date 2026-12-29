package com.fongmi.android.tv.watchparty;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class WatchPartyRemoteVolumeTest {

    @Test
    public void allowsBoostingUpToTwoHundredPercent() {
        assertEquals(2f, WatchPartyRemoteVolume.clamp(2f), 0.0001f);
        assertEquals(1.5f, WatchPartyRemoteVolume.clamp(1.5f), 0.0001f);
    }

    @Test
    public void clampsOutOfRangeValues() {
        assertEquals(2f, WatchPartyRemoteVolume.clamp(5f), 0.0001f);
        assertEquals(0f, WatchPartyRemoteVolume.clamp(-1f), 0.0001f);
    }

    @Test
    public void defaultsToUnityGain() {
        assertEquals(1f, WatchPartyRemoteVolume.DEFAULT, 0.0001f);
    }
}
