package com.fongmi.android.tv.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

public class StreamSpeedTest {

    @Before
    public void setUp() {
        StreamSpeed.clear();
        SiteSpeed.clear();
    }

    @After
    public void tearDown() {
        StreamSpeed.clear();
        SiteSpeed.clear();
    }

    @Test
    public void fasterPlaybackRanksFirst() {
        StreamSpeed.record("fast", 5_000_000);
        StreamSpeed.record("slow", 500_000);
        assertTrue(StreamSpeed.compare("fast", "slow") < 0);
        assertTrue(StreamSpeed.compare("slow", "fast") > 0);
    }

    @Test
    public void measuredSiteRanksBeforeUnmeasuredOne() {
        StreamSpeed.record("measured", 100_000);
        assertFalse(StreamSpeed.isKnown("never"));
        assertEquals(StreamSpeed.UNKNOWN, StreamSpeed.get("never"));
        assertEquals(StreamSpeed.UNKNOWN, StreamSpeed.get(""));
        assertEquals(StreamSpeed.UNKNOWN, StreamSpeed.get(null));
        assertTrue(StreamSpeed.compare("measured", "never") < 0);
        assertTrue(StreamSpeed.compare("never", "measured") > 0);
    }

    @Test
    public void unmeasuredSitesFallBackToSearchSpeed() {
        SiteSpeed.record("quick", 100);
        SiteSpeed.record("sluggish", 900);
        List<String> keys = new ArrayList<>(List.of("sluggish", "quick"));
        keys.sort(StreamSpeed::compare);
        assertEquals(List.of("quick", "sluggish"), keys);
    }

    @Test
    public void repeatedMeasurementsAreSmoothed() {
        StreamSpeed.record("fox", 100_000);
        StreamSpeed.record("fox", 1_100_000);
        // 0.4 * 1_100_000 + 0.6 * 100_000 = 500_000, not the raw 1_100_000.
        assertEquals(500_000, StreamSpeed.get("fox"));
    }

    @Test
    public void freshnessWindowExpires() {
        StreamSpeed.markProbed("site", 1000);
        assertTrue(StreamSpeed.isFresh("site", 1500, 1000));
        assertFalse(StreamSpeed.isFresh("site", 2500, 1000));
        assertFalse(StreamSpeed.isFresh("other", 1000, 1000));
    }

    @Test
    public void ignoresInvalidSamples() {
        StreamSpeed.record("", 10);
        StreamSpeed.record(null, 10);
        StreamSpeed.record("negative", -1);
        StreamSpeed.record("zero", 0);
        assertEquals(0, StreamSpeed.size());
        assertFalse(StreamSpeed.isKnown("negative"));
    }
}
