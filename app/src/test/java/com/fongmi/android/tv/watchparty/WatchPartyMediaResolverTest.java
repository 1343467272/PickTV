package com.fongmi.android.tv.watchparty;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;

public class WatchPartyMediaResolverTest {

    private final WatchPartyMediaResolver resolver = new WatchPartyMediaResolver();
    private final List<WatchPartyMediaResolver.LocalLine> lines = List.of(
            new WatchPartyMediaResolver.LocalLine("line-a", List.of("Episode 1", "Episode 2")),
            new WatchPartyMediaResolver.LocalLine("line-b", List.of("One", "Two", "Three")));

    @Test
    public void exactEpisodeNameTakesPriorityOverIndex() {
        resolver.update(media("line-a", "Episode 2", 0));

        WatchPartyMediaResolver.Match match = resolver.resolve("site", "vod", lines);

        assertTrue(match.matched());
        assertEquals(0, match.lineIndex());
        assertEquals(1, match.episodeIndex());
    }

    @Test
    public void fallsBackToClampedEpisodeIndex() {
        resolver.update(media("line-b", "Localized name", 99));

        WatchPartyMediaResolver.Match match = resolver.resolve("site", "vod", lines);

        assertTrue(match.matched());
        assertEquals(2, match.episodeIndex());
    }

    @Test
    public void episodeNameMatchIsExactAndCaseSensitive() {
        resolver.update(media("line-a", "episode 2", 0));

        WatchPartyMediaResolver.Match match = resolver.resolve("site", "vod", lines);

        assertTrue(match.matched());
        assertEquals(0, match.episodeIndex());
    }

    @Test
    public void mediaDescriptorUsesNameBeforeIndex() {
        WatchPartyModels.MediaDescriptor local = media("line-a", "Episode 2", 1);

        assertTrue(local.sameEpisode(media("line-a", "Episode 2", 0)));
        assertTrue(local.sameEpisode(media("line-a", "Localized name", 1)));
        assertFalse(local.sameEpisode(media("line-a", "Localized name", 0)));
    }

    @Test
    public void reportsMediaLineAndEpisodeFailures() {
        resolver.update(media("line-a", "Episode 1", 0));
        assertEquals(WatchPartyMediaResolver.Status.MEDIA_MISMATCH, resolver.resolve("other", "vod", lines).status());

        resolver.update(media("missing", "Episode 1", 0));
        assertEquals(WatchPartyMediaResolver.Status.LINE_MISSING, resolver.resolve("site", "vod", lines).status());

        resolver.update(media("empty", "Episode 1", 0));
        List<WatchPartyMediaResolver.LocalLine> empty = List.of(new WatchPartyMediaResolver.LocalLine("empty", List.of()));
        assertEquals(WatchPartyMediaResolver.Status.EPISODE_MISSING, resolver.resolve("site", "vod", empty).status());
    }

    @Test
    public void newestTargetReplacesPendingTarget() {
        WatchPartyModels.MediaDescriptor first = media("line-a", "Episode 1", 0);
        WatchPartyModels.MediaDescriptor latest = media("line-b", "Two", 1);
        resolver.update(first);
        resolver.update(latest);

        WatchPartyMediaResolver.Match match = resolver.resolve("site", "vod", lines);

        assertEquals(latest, match.target());
        assertEquals(1, match.lineIndex());
        assertEquals(1, match.episodeIndex());
        resolver.consume(first);
        assertTrue(resolver.hasPending());
        resolver.consume(latest);
        assertFalse(resolver.hasPending());
    }

    private WatchPartyModels.MediaDescriptor media(String flag, String episodeName, int episodeIndex) {
        return new WatchPartyModels.MediaDescriptor("site", "vod", "Movie", "", flag, episodeName, episodeIndex);
    }
}
