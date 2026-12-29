package com.fongmi.android.tv.setting;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import androidx.media3.common.DolbyVisionOutputPolicy;

import org.junit.Test;

/** Pure-logic coverage for the Dolby Vision output policy cycle used by the settings UIs. */
public class DecodeSettingTest {

    @Test
    public void cyclesThroughEveryMode() {
        int first = DecodeSetting.cycleDolbyVisionOutputPolicy(DolbyVisionOutputPolicy.AUTO);
        assertEquals(DolbyVisionOutputPolicy.ASSUME_SUPPORTED, first);
        int second = DecodeSetting.cycleDolbyVisionOutputPolicy(first);
        assertEquals(DolbyVisionOutputPolicy.ASSUME_UNSUPPORTED, second);
        assertEquals(DolbyVisionOutputPolicy.AUTO, DecodeSetting.cycleDolbyVisionOutputPolicy(second));
    }

    @Test
    public void outOfRangeValueRestartsCycle() {
        assertEquals(DolbyVisionOutputPolicy.AUTO, DecodeSetting.cycleDolbyVisionOutputPolicy(-1));
        assertEquals(DolbyVisionOutputPolicy.AUTO, DecodeSetting.cycleDolbyVisionOutputPolicy(DolbyVisionOutputPolicy.ASSUME_UNSUPPORTED + 5));
    }

    @Test
    public void everyModeIsReachable() {
        boolean[] seen = new boolean[DolbyVisionOutputPolicy.ASSUME_UNSUPPORTED + 1];
        int mode = DolbyVisionOutputPolicy.AUTO;
        for (int i = 0; i < seen.length; i++) {
            seen[mode] = true;
            mode = DecodeSetting.cycleDolbyVisionOutputPolicy(mode);
        }
        for (boolean value : seen) assertTrue(value);
        assertEquals(DolbyVisionOutputPolicy.AUTO, mode);
    }
}
