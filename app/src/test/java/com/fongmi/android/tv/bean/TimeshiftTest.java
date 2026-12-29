package com.fongmi.android.tv.bean;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.Gson;

import org.junit.Test;

/** Window maths and URL templating for source-provided live rewind. */
public class TimeshiftTest {

    private static final long NOW = 1_700_000_000_000L;

    private static Timeshift create(String template, long start, long window) {
        String json = String.format("{\"url\":\"%s\",\"start\":%d,\"window\":%d}", template, start, window);
        return new Gson().fromJson(json, Timeshift.class);
    }

    @Test
    public void detectsTemplateAndFillsEpochSeconds() {
        Timeshift timeshift = create("https://host/live.m3u8?start={time}", 0, 7_200_000);
        assertTrue(timeshift.hasTemplate());
        assertEquals("https://host/live.m3u8?start=1700000000", timeshift.getUrl(NOW));
    }

    @Test
    public void acceptsUrlEncodedPlaceholder() {
        Timeshift timeshift = create("https://host/live.m3u8?start=%7Btime%7D", 0, 3_600_000);
        assertEquals("https://host/live.m3u8?start=1700000000", timeshift.getUrl(NOW));
    }

    @Test
    public void rejectsWithoutWindowOrTemplate() {
        assertFalse(create("https://host/live.m3u8", 0, 7_200_000).isAvailable(NOW));
        assertFalse(create("https://host/live.m3u8?start={time}", 0, 0).isAvailable(NOW));
        assertNull(create("https://host/live.m3u8", 0, 7_200_000).getUrl(NOW));
    }

    @Test
    public void windowShrinksWhenSourceStartsLate() {
        Timeshift timeshift = create("https://host/live.m3u8?start={time}", NOW / 1000 - 60, 7_200_000);
        assertEquals(NOW - 60_000, timeshift.getEarliest(NOW));
    }

    @Test
    public void windowIsBoundedByConfiguredSize() {
        Timeshift timeshift = create("https://host/live.m3u8?start={time}", 0, 600_000);
        assertEquals(NOW - 600_000, timeshift.getEarliest(NOW));
    }

    @Test
    public void clampKeepsRequestsInsideTheWindow() {
        Timeshift timeshift = create("https://host/live.m3u8?start={time}", 0, 600_000);
        assertEquals(NOW - 600_000, timeshift.clamp(0, NOW));
        assertEquals(NOW, timeshift.clamp(NOW + 60_000, NOW));
        assertEquals(NOW - 300_000, timeshift.clamp(NOW - 300_000, NOW));
    }
}
