package com.fongmi.android.tv.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.fongmi.android.tv.bean.Episode;
import com.fongmi.android.tv.bean.Flag;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/** Pure-logic coverage for parallel-line startup (no Android / network dependencies). */
public class StartupRaceTest {

    private static Flag flag(String name, String... episodes) {
        Flag flag = new Flag(name);
        for (String episode : episodes) {
            flag.getEpisodes().add(Episode.create(episode, "http://cdn/" + name + "/" + episode));
        }
        return flag;
    }

    @Test
    public void matchFindsSameEpisodeByName() {
        Flag other = flag("line2", "第01集", "第02集");
        Episode target = Episode.create("第02集", "http://cdn/line1/2");
        Episode match = StartupRace.match(other, target);
        assertEquals("第02集", match.getName());
        assertEquals("http://cdn/line2/第02集", match.getUrl());
    }

    @Test
    public void matchFallsBackToEpisodeNumber() {
        Flag other = flag("line2", "Ep 01", "Ep 02");
        Episode target = Episode.create("第02集", "http://cdn/line1/2");
        Episode match = StartupRace.match(other, target);
        assertEquals("Ep 02", match.getName());
    }

    @Test
    public void matchReturnsNullWhenEpisodeMissing() {
        Flag other = flag("line2", "第01集");
        Episode target = Episode.create("第09集", "http://cdn/line1/9");
        assertNull(StartupRace.match(other, target));
    }

    @Test
    public void buildCandidatesKeepsSelectedFirstAndSkipsMissingEpisodes() {
        Flag selected = flag("line1", "第01集", "第02集");
        Flag matching = flag("line2", "第01集", "第02集");
        Flag missing = flag("line3", "第01集");
        Episode target = selected.getEpisodes().get(1);
        List<Flag> flags = new ArrayList<>(List.of(selected, matching, missing));

        List<StartupRace.Candidate> candidates = StartupRace.buildCandidates(selected, target, flags, 3);

        assertEquals(2, candidates.size());
        assertEquals("line1", candidates.get(0).flag().getFlag());
        assertEquals("line2", candidates.get(1).flag().getFlag());
    }

    @Test
    public void buildCandidatesRespectsMaxLines() {
        Flag selected = flag("line1", "第01集");
        Flag second = flag("line2", "第01集");
        Flag third = flag("line3", "第01集");
        Episode target = selected.getEpisodes().get(0);
        List<Flag> flags = new ArrayList<>(List.of(selected, second, third));

        List<StartupRace.Candidate> candidates = StartupRace.buildCandidates(selected, target, flags, 2);

        assertEquals(2, candidates.size());
        assertEquals("line1", candidates.get(0).flag().getFlag());
        assertEquals("line2", candidates.get(1).flag().getFlag());
    }

    @Test
    public void isHlsDetectsPlaylistByExtensionAndFormat() {
        assertTrue(StartupProbe.isHls("http://cdn/a/index.m3u8", null));
        assertTrue(StartupProbe.isHls("http://cdn/a/index.m3u8?token=1", null));
        assertTrue(StartupProbe.isHls("http://cdn/a/stream", "application/x-mpegURL"));
        assertTrue(StartupProbe.isHls("http://cdn/a/video.mp4", "application/vnd.apple.mpegurl"));
        assertFalse(StartupProbe.isHls("http://cdn/a/video.mp4", null));
        assertFalse(StartupProbe.isHls("http://cdn/a/segment.ts", "video/mp2t"));
    }
}
