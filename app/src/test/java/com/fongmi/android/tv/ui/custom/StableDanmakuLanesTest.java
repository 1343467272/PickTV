package com.fongmi.android.tv.ui.custom;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class StableDanmakuLanesTest {
    @Test
    public void firstAssignmentAndRepeatedAssignmentAreStable() {
        StableDanmakuLanes lanes = new StableDanmakuLanes();
        int first = lanes.lane(StableDanmakuLanes.SCROLL, 1, 1000, "hello", 4);
        lanes.beginFrame();
        assertEquals(first, lanes.lane(StableDanmakuLanes.SCROLL, 1, 1000, "hello", 4));
        assertTrue(first >= 0 && first < 4);
    }

    @Test
    public void collisionsUseDeterministicAvailableLane() {
        StableDanmakuLanes left = new StableDanmakuLanes();
        StableDanmakuLanes right = new StableDanmakuLanes();
        int first = left.lane(StableDanmakuLanes.TOP, 1, 1000, "a", 2);
        int second = left.lane(StableDanmakuLanes.TOP, 2, 1000, "b", 2);
        assertEquals(first, right.lane(StableDanmakuLanes.TOP, 1, 1000, "a", 2));
        assertEquals(second, right.lane(StableDanmakuLanes.TOP, 2, 1000, "b", 2));
        assertTrue(second >= 0 && second < 2);
    }

    @Test
    public void nonMassiveModeDropsOverflowButReusesLaneNextFrame() {
        StableDanmakuLanes lanes = new StableDanmakuLanes();
        lanes.beginFrame();
        assertEquals(0, lanes.lane(StableDanmakuLanes.SCROLL, 1, 1000, "a", 1, false));
        assertEquals(-1, lanes.lane(StableDanmakuLanes.SCROLL, 2, 1000, "b", 1, false));
        lanes.beginFrame();
        assertEquals(0, lanes.lane(StableDanmakuLanes.SCROLL, 2, 1000, "b", 1, false));
    }

    @Test
    public void massiveModeAllowsSameLane() {
        StableDanmakuLanes lanes = new StableDanmakuLanes();
        lanes.beginFrame();
        assertEquals(0, lanes.lane(StableDanmakuLanes.SCROLL, 1, 1000, "a", 1, true));
        assertEquals(0, lanes.lane(StableDanmakuLanes.SCROLL, 2, 1000, "b", 1, true));
    }

    @Test
    public void tallItemsReserveEveryLaneTheyCover() {
        StableDanmakuLanes lanes = new StableDanmakuLanes();
        int first = lanes.lane(StableDanmakuLanes.SCROLL, 1, 1000, "tall", 4, 2, false);
        int second = lanes.lane(StableDanmakuLanes.SCROLL, 2, 1000, "other", 4, 2, false);
        assertTrue(first >= 0 && first + 2 <= 4);
        assertTrue(second >= 0 && second + 2 <= 4);
        assertTrue(first + 2 <= second || second + 2 <= first);
    }
}
