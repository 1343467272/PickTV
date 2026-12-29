package com.fongmi.android.tv.watchparty;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.github.catvod.utils.Prefers;

import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class WatchPartySettingTest {

    @Test
    public void chatPopupsDefaultOnAndPersist() {
        Prefers.remove("watch_party_chat_popups");
        assertTrue(WatchPartySetting.isChatPopupsEnabled());
        WatchPartySetting.setChatPopupsEnabled(false);
        assertFalse(WatchPartySetting.isChatPopupsEnabled());
        WatchPartySetting.setChatPopupsEnabled(true);
    }

    @Test
    public void mixDefaultsToNeutralAndPersistsClamped() {
        Prefers.remove("watch_party_mix");
        assertEquals(WatchPartyMix.NEUTRAL, WatchPartySetting.getMix());
        WatchPartySetting.setMix(75);
        assertEquals(75, WatchPartySetting.getMix());
        WatchPartySetting.setMix(140);
        assertEquals(WatchPartyMix.VOICE_ONLY, WatchPartySetting.getMix());
        WatchPartySetting.setMix(WatchPartyMix.NEUTRAL);
    }

    @Test
    public void cleanupRemovesOnlyLegacyP2PPreferences() {
        WatchPartySetting.setServer("https://party.example.com");
        WatchPartySetting.setNickname("Tester");
        Prefers.put(WatchPartySetting.REMOVED_P2P_COORDINATOR, "https://old.example.com");
        Prefers.put(WatchPartySetting.REMOVED_P2P_CREATE_KEY, "old-secret");

        WatchPartySetting.cleanupRemovedSettings();

        assertEquals("", Prefers.getString(WatchPartySetting.REMOVED_P2P_COORDINATOR));
        assertEquals("", Prefers.getString(WatchPartySetting.REMOVED_P2P_CREATE_KEY));
        assertEquals("https://party.example.com", WatchPartySetting.getServer());
        assertEquals("Tester", WatchPartySetting.getNickname());
    }
}
