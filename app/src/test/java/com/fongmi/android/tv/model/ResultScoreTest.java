package com.fongmi.android.tv.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

public class ResultScoreTest {

    private static final long FAST = 4_000_000L;
    private static final long SLOW = 200_000L;

    @Before
    public void setUp() {
        ResultScore.clear();
    }

    @After
    public void tearDown() {
        ResultScore.clear();
    }

    @Test
    public void qualityModeRanksHigherResolutionFirst() {
        ResultScore.record("4k", SLOW, 2160);
        ResultScore.record("1080", FAST, 1080);
        assertTrue(ResultScore.compare(ResultScore.Mode.QUALITY, "4k", "1080") < 0);
        assertTrue(ResultScore.compare(ResultScore.Mode.QUALITY, "1080", "4k") > 0);
    }

    @Test
    public void qualityModeUsesBitrateWhenResolutionMatches() {
        // Same 1080P, one copy backed by twice the data per second.
        ResultScore.record("rich", SLOW, 1080, 8_000_000);
        ResultScore.record("thin", FAST, 1080, 3_000_000);
        assertTrue(ResultScore.compare(ResultScore.Mode.QUALITY, "rich", "thin") < 0);
        assertTrue(ResultScore.compare(ResultScore.Mode.QUALITY, "thin", "rich") > 0);
        assertEquals(8_000_000, ResultScore.bitrate("rich"));
    }

    @Test
    public void qualityModeFallsBackToThroughputWhenBitrateIsMissing() {
        // Cloud-drive streams declare no bitrate at all: the measured throughput decides instead.
        ResultScore.record("quick", FAST, 1080);
        ResultScore.record("lazy", SLOW, 1080);
        assertEquals(ResultScore.UNKNOWN_BITRATE, ResultScore.bitrate("quick"));
        assertTrue(ResultScore.compare(ResultScore.Mode.QUALITY, "quick", "lazy") < 0);
    }

    @Test
    public void starvedUhdLosesToSolidFullHd() {
        // 4K at 3 Mbps is 0.36 bit per pixel; 1080P at 12 Mbps is 5.8 - the 4K is the thinner copy.
        ResultScore.record("thin-4k", FAST, 3840, 2160, 3_000_000);
        ResultScore.record("rich-1080", FAST, 1920, 1080, 12_000_000);
        assertTrue(ResultScore.compare(ResultScore.Mode.QUALITY, "rich-1080", "thin-4k") < 0);
        assertTrue(ResultScore.compare(ResultScore.Mode.QUALITY, "thin-4k", "rich-1080") > 0);
        assertTrue(ResultScore.picture(3840, 2160, 3_000_000) < ResultScore.picture(1920, 1080, 12_000_000));
    }

    @Test
    public void wellFedUhdStillWins() {
        ResultScore.record("solid-4k", FAST, 3840, 2160, 8_000_000);
        ResultScore.record("rich-1080", FAST, 1920, 1080, 12_000_000);
        assertTrue(ResultScore.compare(ResultScore.Mode.QUALITY, "solid-4k", "rich-1080") < 0);
    }

    @Test
    public void bitrateCannotLiftALowerResolutionOverAHigherOne() {
        ResultScore.record("1080-thin", FAST, 1920, 1080, 4_000_000);
        ResultScore.record("720-rich", FAST, 1280, 720, 6_000_000);
        assertTrue(ResultScore.compare(ResultScore.Mode.QUALITY, "1080-thin", "720-rich") < 0);
    }

    @Test
    public void resolutionScoreIsScaledByBitrateDensity() {
        // A starved encode keeps half its resolution score, a rich one gains 15%, nothing more.
        assertEquals(50d, ResultScore.picture(3840, 2160, 1_000_000), 0.01);
        assertEquals(100d, ResultScore.picture(3840, 2160, 15_000_000), 0.01);
        // 1080P at 2 Mbps sits exactly at the reference density.
        assertEquals(50d, ResultScore.picture(1920, 1080, 2_073_600), 0.01);
    }

    @Test
    public void unknownBitrateTakesTheNeutralMiddle() {
        double unknown = ResultScore.picture(3840, 2160, ResultScore.UNKNOWN_BITRATE);
        assertTrue(unknown < ResultScore.picture(3840, 2160, 8_000_000));
        assertTrue(unknown > ResultScore.picture(3840, 2160, 1_000_000));
    }

    @Test
    public void speedModeIgnoresBitrate() {
        ResultScore.record("rich-but-slow", SLOW, 1080, 20_000_000);
        ResultScore.record("thin-but-fast", FAST, 1080, 2_000_000);
        assertTrue(ResultScore.compare(ResultScore.Mode.SPEED, "thin-but-fast", "rich-but-slow") < 0);
    }

    @Test
    public void speedModeRanksHigherThroughputFirst() {
        ResultScore.record("4k", SLOW, 2160);
        ResultScore.record("1080", FAST, 1080);
        assertTrue(ResultScore.compare(ResultScore.Mode.SPEED, "1080", "4k") < 0);
        assertTrue(ResultScore.compare(ResultScore.Mode.SPEED, "4k", "1080") > 0);
    }

    @Test
    public void compositePrefersGoodQualityAtPlayableSpeed() {
        ResultScore.record("4k-slow", SLOW, 3840, 2160, 15_000_000);
        ResultScore.record("1080-fast", FAST, 1920, 1080, 8_000_000);
        // A rich 4K stream at 200 KB/s cannot be watched; a smooth 1080P wins the blend.
        assertTrue(ResultScore.composite(FAST, ResultScore.picture(1920, 1080, 8_000_000)) > ResultScore.composite(SLOW, ResultScore.picture(3840, 2160, 15_000_000)));
        assertTrue(ResultScore.compare(ResultScore.Mode.COMPOSITE, "1080-fast", "4k-slow") < 0);
    }

    @Test
    public void compositeStillPrefersMoreResolutionWhenSpeedIsSimilar() {
        ResultScore.record("1080", 2_000_000L, 1080);
        ResultScore.record("2160", 2_000_000L, 2160);
        assertTrue(ResultScore.compare(ResultScore.Mode.COMPOSITE, "2160", "1080") < 0);
    }

    @Test
    public void probedResultRanksBeforeUnprobedOne() {
        ResultScore.record(ResultScore.key("qq", "1"), SLOW, 480);
        String unprobed = ResultScore.key("qq", "2");
        assertFalse(ResultScore.isKnown(unprobed));
        for (ResultScore.Mode mode : ResultScore.Mode.values()) {
            assertTrue(mode.name(), ResultScore.compare(mode, ResultScore.key("qq", "1"), unprobed) < 0);
            assertTrue(mode.name(), ResultScore.compare(mode, unprobed, ResultScore.key("qq", "1")) > 0);
        }
    }

    @Test
    public void twoUnprobedResultsTieSoTheSortStaysStable() {
        assertEquals(0, ResultScore.compare(ResultScore.Mode.COMPOSITE, "a|1", "b|2"));
    }

    @Test
    public void equalThroughputFallsBackToResolution() {
        ResultScore.record("a", FAST, 1080);
        ResultScore.record("b", FAST, 2160);
        // Same bytes per second: the taller stream is the better pick in SPEED too.
        assertTrue(ResultScore.compare(ResultScore.Mode.SPEED, "a", "b") > 0);
        assertTrue(ResultScore.compare(ResultScore.Mode.QUALITY, "b", "a") < 0);
    }

    @Test
    public void sortingAListPutsTheBestFirst() {
        ResultScore.record("2160", 2_500_000L, 2160);
        ResultScore.record("1080", 2_500_000L, 1080);
        ResultScore.record("720", 2_500_000L, 720);
        List<String> keys = new ArrayList<>(List.of("720", "1080", "2160"));
        keys.sort((left, right) -> ResultScore.compare(ResultScore.Mode.QUALITY, left, right));
        assertEquals(List.of("2160", "1080", "720"), keys);
        keys.sort((left, right) -> ResultScore.compare(ResultScore.Mode.SPEED, left, right));
        // Throughput is identical, so SPEED keeps the quality order via its tie-break.
        assertEquals(List.of("2160", "1080", "720"), keys);
    }

    @Test
    public void unknownResolutionKeepsAPreviouslyKnownOne() {
        ResultScore.record("key", FAST, 1080);
        ResultScore.record("key", FAST, 0);
        assertEquals(1080, ResultScore.height("key"));
    }

    @Test
    public void axesAreClampedToTheirRange() {
        assertEquals(0d, ResultScore.speed(100_000L), 0.0001);
        assertEquals(100d, ResultScore.speed(50_000_000L), 0.0001);
        assertEquals(100d, ResultScore.quality(4320), 0.0001);
        assertEquals(50d, ResultScore.quality(1080), 0.0001);
    }

    @Test
    public void freshnessWindowExpires() {
        String key = ResultScore.key("qq", "9");
        ResultScore.markProbed(key, 1000);
        assertTrue(ResultScore.isFresh(key, 1500, 1000));
        assertFalse(ResultScore.isFresh(key, 2500, 1000));
        assertFalse(ResultScore.isFresh(ResultScore.key("qq", "10"), 1000, 1000));
    }

    @Test
    public void modeOrdinalsRoundTrip() {
        for (ResultScore.Mode mode : ResultScore.Mode.values()) {
            assertEquals(mode, ResultScore.Mode.of(mode.ordinal()));
        }
        assertEquals(ResultScore.Mode.COMPOSITE, ResultScore.Mode.of(-1));
        assertEquals(ResultScore.Mode.COMPOSITE, ResultScore.Mode.of(99));
    }
}
