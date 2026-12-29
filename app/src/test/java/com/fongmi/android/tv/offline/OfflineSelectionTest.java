package com.fongmi.android.tv.offline;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

public class OfflineSelectionTest {

    @Test
    public void allCoversEveryEpisode() {
        assertArrayEquals(new int[]{1, 2, 3, 4, 5}, OfflineSelection.all(5));
        assertArrayEquals(new int[0], OfflineSelection.all(0));
    }

    @Test
    public void singleClampsToBounds() {
        assertArrayEquals(new int[]{3}, OfflineSelection.single(3, 5));
        assertArrayEquals(new int[]{1}, OfflineSelection.single(0, 5));
        assertArrayEquals(new int[]{5}, OfflineSelection.single(99, 5));
    }

    @Test
    public void rangeIsInclusiveAndNormalised() {
        assertArrayEquals(new int[]{2, 3, 4}, OfflineSelection.range(10, 2, 4));
        // Reversed range is normalised instead of rejected.
        assertArrayEquals(new int[]{2, 3, 4}, OfflineSelection.range(10, 4, 2));
    }

    @Test
    public void rangeClampsBothEnds() {
        assertArrayEquals(new int[]{1, 2, 3}, OfflineSelection.range(3, -5, 99));
        assertArrayEquals(new int[]{1}, OfflineSelection.range(1, 0, 4));
        assertArrayEquals(new int[0], OfflineSelection.range(0, 1, 2));
    }

    @Test
    public void indicesAreZeroBased() {
        List<Integer> indices = OfflineSelection.indices(5, 2, 4);
        assertEquals(List.of(1, 2, 3), indices);
    }

    @Test
    public void containsChecksMembership() {
        int[] range = OfflineSelection.range(5, 2, 3);
        assertTrue(OfflineSelection.contains(range, 2));
        assertTrue(OfflineSelection.contains(range, 3));
        assertFalse(OfflineSelection.contains(range, 1));
        assertFalse(OfflineSelection.contains(null, 1));
    }
}
