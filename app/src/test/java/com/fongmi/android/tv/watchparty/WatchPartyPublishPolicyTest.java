package com.fongmi.android.tv.watchparty;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class WatchPartyPublishPolicyTest {

    @Test
    public void keepsSnapshotsAndExplicitMediaCommandsUnchanged() {
        assertEquals("SNAPSHOT", WatchPartyPublishPolicy.effectiveType("SNAPSHOT", true, media("site", "vod", "line", "Episode 1", 0), media("site", "other", "line", "Episode 1", 0)));
        assertEquals("LOAD", WatchPartyPublishPolicy.effectiveType("LOAD", false, media("site", "vod", "line", "Episode 1", 0), null));
        assertEquals("CHANGE_EPISODE", WatchPartyPublishPolicy.effectiveType("CHANGE_EPISODE", false, media("site", "vod", "line", "Episode 1", 0), null));
    }

    @Test
    public void keepsCommandWhenLocalMediaIsUnknown() {
        assertEquals("PLAY", WatchPartyPublishPolicy.effectiveType("PLAY", false, null, null));
    }

    @Test
    public void upgradesToLoadWhenRoomHasNoMediaOrDifferentEpisode() {
        WatchPartyModels.MediaDescriptor local = media("site", "vod", "line", "Episode 1", 0);
        assertEquals("LOAD", WatchPartyPublishPolicy.effectiveType("PLAY", false, local, null));
        assertEquals("LOAD", WatchPartyPublishPolicy.effectiveType("PLAY", false, local, media("site", "vod", "line", "Episode 2", 1)));
        assertEquals("LOAD", WatchPartyPublishPolicy.effectiveType("SEEK", false, local, media("site", "vod", "line-2", "Episode 1", 0)));
    }

    @Test
    public void keepsCommandWhenMediaMatches() {
        assertEquals("PLAY", WatchPartyPublishPolicy.effectiveType("PLAY", false, media("site", "vod", "line", "Episode 1", 0), media("site", "vod", "line", "Episode 1", 0)));
    }

    @Test
    public void activeControllerOwnsMediaAndNeverAdoptsRoomMedia() {
        WatchPartyModels.MediaDescriptor room = media("site", "vod-a", "line", "Episode 1", 0);
        WatchPartyModels.MediaDescriptor local = media("site", "vod-b", "line", "Episode 1", 0);
        assertFalse(WatchPartyPublishPolicy.shouldAdoptRoomMedia(true, local, room));
        assertFalse(WatchPartyPublishPolicy.shouldAdoptRoomMedia(true, null, room));
    }

    @Test
    public void followerAdoptsRoomMediaWhenUnknownOrDifferent() {
        WatchPartyModels.MediaDescriptor room = media("site", "vod-a", "line", "Episode 1", 0);
        WatchPartyModels.MediaDescriptor local = media("site", "vod-b", "line", "Episode 1", 0);
        assertTrue(WatchPartyPublishPolicy.shouldAdoptRoomMedia(false, null, room));
        assertTrue(WatchPartyPublishPolicy.shouldAdoptRoomMedia(false, local, room));
        assertFalse(WatchPartyPublishPolicy.shouldAdoptRoomMedia(false, room, room));
        assertFalse(WatchPartyPublishPolicy.shouldAdoptRoomMedia(false, local, null));
    }

    private WatchPartyModels.MediaDescriptor media(String siteKey, String vodId, String flag, String episodeName, int episodeIndex) {
        return new WatchPartyModels.MediaDescriptor(siteKey, vodId, "Movie", "", flag, episodeName, episodeIndex);
    }
}
