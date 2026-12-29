package com.fongmi.android.tv.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

public class SiteSpeedTest {

    @Before
    public void setUp() {
        SiteSpeed.clear();
    }

    @After
    public void tearDown() {
        SiteSpeed.clear();
    }

    @Test
    public void unknownSiteRanksAfterMeasuredOnes() {
        SiteSpeed.record("slow", 4000);
        assertFalse(SiteSpeed.isKnown("never"));
        assertTrue(SiteSpeed.compare("slow", "never") < 0);
        assertTrue(SiteSpeed.compare("never", "slow") > 0);
        assertEquals(SiteSpeed.UNKNOWN, SiteSpeed.get("never"));
        assertEquals(SiteSpeed.UNKNOWN, SiteSpeed.get(""));
        assertEquals(SiteSpeed.UNKNOWN, SiteSpeed.get(null));
    }

    @Test
    public void sortsFastestFirstAndKeepsUnmeasuredLast() {
        SiteSpeed.record("mid", 500);
        SiteSpeed.record("fast", 100);
        SiteSpeed.record("slow", 900);
        List<String> keys = new ArrayList<>(List.of("slow", "never-b", "mid", "never-a", "fast"));
        keys.sort(SiteSpeed::compare);
        assertEquals(List.of("fast", "mid", "slow", "never-b", "never-a"), keys);
    }

    @Test
    public void repeatedMeasurementsAreSmoothed() {
        SiteSpeed.record("fox", 100);
        SiteSpeed.record("fox", 1100);
        // 0.4 * 1100 + 0.6 * 100 = 500, not the raw 1100.
        assertEquals(500, SiteSpeed.get("fox"));
        // Equal speed keeps the existing order (stable sort).
        SiteSpeed.record("hound", 500);
        List<String> keys = new ArrayList<>(List.of("hound", "fox"));
        keys.sort(SiteSpeed::compare);
        assertEquals(List.of("hound", "fox"), keys);
    }

    @Test
    public void ignoresInvalidSamples() {
        SiteSpeed.record("", 10);
        SiteSpeed.record(null, 10);
        SiteSpeed.record("ok", -1);
        assertEquals(0, SiteSpeed.size());
        SiteSpeed.record("ok", 0);
        assertTrue(SiteSpeed.isKnown("ok"));
        assertEquals(0, SiteSpeed.get("ok"));
    }
}
