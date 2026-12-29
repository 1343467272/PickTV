package com.fongmi.android.tv.setting;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * The 「仅转码」 switch overrides the quality tier without discarding it: the host gets
 * {@code profile=off} (re-encode, no picture processing) while the picked tier stays stored for
 * when the switch is turned back off. It also decides whether the local preload/precache still has
 * a point: a GPU tier does, a plain re-encode does not suppress it.
 */
public class WindowsFetchSettingTest {

    @Test
    public void transcodeOnlyForcesTheOffProfile() {
        assertEquals(WindowsFetchSetting.PROFILE_OFF,
                WindowsFetchSetting.effectiveProfile(WindowsFetchSetting.PROFILE_ANIME4K_STRONG, true));
        assertEquals(WindowsFetchSetting.PROFILE_OFF,
                WindowsFetchSetting.effectiveProfile(WindowsFetchSetting.PROFILE_ANIME4K_UPSCALE, true));
    }

    @Test
    public void selectedTierIsKeptWhenTranscodeOnlyIsOff() {
        String[] profiles = {
                WindowsFetchSetting.PROFILE_OFF,
                WindowsFetchSetting.PROFILE_SHARP,
                WindowsFetchSetting.PROFILE_ANIME4K_LITE,
                WindowsFetchSetting.PROFILE_ANIME4K_RESTORE,
                WindowsFetchSetting.PROFILE_ANIME4K_STRONG,
                WindowsFetchSetting.PROFILE_ANIME4K_UPSCALE,
        };
        for (String profile : profiles) {
            assertEquals(profile, WindowsFetchSetting.effectiveProfile(profile, false));
        }
    }

    /**
     * Only the GPU tiers suppress the local preload: they put a stream that shares nothing with the
     * source on screen, so pre-warming the direct URL would be wasted. 「仅转码」 re-encodes the source,
     * so the next-episode link and the pre-cached bytes stay useful.
     */
    @Test
    public void transcodeOnlyKeepsLocalPreloading() {
        assertTrue(WindowsFetchSetting.localPreloadSuppressed(true, false));
        assertFalse(WindowsFetchSetting.localPreloadSuppressed(true, true));
    }

    @Test
    public void noHostNeverSuppressesLocalPreloading() {
        assertFalse(WindowsFetchSetting.localPreloadSuppressed(false, false));
        assertFalse(WindowsFetchSetting.localPreloadSuppressed(false, true));
    }

    @Test
    public void offProfileKeepsTheNameTheServerUnderstands() {
        // transcode-server's profile table documents "off" as 只转码，不加滤镜; the wire value must
        // never drift from it.
        assertEquals("off", WindowsFetchSetting.PROFILE_OFF);
        assertEquals("off", WindowsFetchSetting.effectiveProfile(WindowsFetchSetting.PROFILE_SHARP, true));
    }
}
