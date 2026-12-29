package com.fongmi.android.tv.api.danmaku;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class DanmakuColorTest {

    @Test
    public void normalizesEverySpellingTheSiteExtractorsEmit() {
        assertEquals(Integer.valueOf(0xFF1964), DanmakuColor.normalize("#FF1964"));
        assertEquals(Integer.valueOf(0xFF1964), DanmakuColor.normalize("FF1964", true));
        // A bare token containing a-f is read as hex even without the hint (color.lua rule).
        assertEquals(Integer.valueOf(0xFF1964), DanmakuColor.normalize("FF1964"));
        assertEquals(Integer.valueOf(0xFFFFFF), DanmakuColor.normalize("#fff"));
        assertEquals(Integer.valueOf(0xFF1964), DanmakuColor.normalize("rgb(255,25,100)"));
        assertEquals(Integer.valueOf(0xFFFFFF), DanmakuColor.normalize("16777215"));
        assertEquals(Integer.valueOf(0xFFFFFF), DanmakuColor.normalize(Integer.valueOf(0xFFFFFF)));
        assertNull(DanmakuColor.normalize(""));
        assertNull(DanmakuColor.normalize((Object) null));
        assertNull(DanmakuColor.normalize("xyz"));
    }

    @Test
    public void readsAssBgrColours() {
        assertEquals(Integer.valueOf(0xFF1964), DanmakuColor.normalize("&H6419FF&"));
        assertEquals(Integer.valueOf(0xFFFFFF), DanmakuColor.normalize("&HFFFFFF"));
    }

    @Test
    public void supplementIsDeterministicAndInsideThePalette() {
        DanmakuColor.Supplement first = DanmakuColor.supplement("测试弹幕");
        DanmakuColor.Supplement second = DanmakuColor.supplement("测试弹幕");
        assertEquals(first.rank, second.rank);
        assertEquals(first.color, second.color);
        assertNotEquals(DanmakuColor.WHITE, first.color);
    }

    @Test
    public void resolveKeepsAuthoredColoursAndOnlyFillsWhiteOrMissingOnes() {
        assertEquals(0x123456, DanmakuColor.resolve(0x123456, true, 100, "hi"));
        assertEquals(DanmakuColor.WHITE, DanmakuColor.resolve(0xFFFFFF, false, 100, "hi"));
        assertEquals(DanmakuColor.WHITE, DanmakuColor.resolve(null, false, 100, "hi"));
        assertNotEquals(DanmakuColor.WHITE, DanmakuColor.resolve(0xFFFFFF, true, 100, "hi"));
        assertEquals(DanmakuColor.WHITE, DanmakuColor.resolve(0xFFFFFF, true, 0, "hi"));
    }

    @Test
    public void distanceUsesRgbSpace() {
        assertEquals(0.0, DanmakuColor.distance(0xFFFFFF, 0xFFFFFF), 0.0001);
        assertEquals(255.0, DanmakuColor.distance(0x000000, 0xFF0000), 0.0001);
    }
}
