package com.fongmi.android.tv.offline;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure range arithmetic for "cache episodes N..M".
 *
 * <p>Indices are 1-based (matching the episode number the user sees); a reversed range is
 * normalised rather than rejected, and both ends are clamped to {@code [1, count]} so a stale UI
 * can never produce an out-of-bounds download plan.</p>
 */
public final class OfflineSelection {

    private OfflineSelection() {
    }

    public static int[] all(int count) {
        if (count <= 0) return new int[0];
        return range(count, 1, count);
    }

    public static int[] single(int index, int count) {
        if (count <= 0) return new int[0];
        return range(count, index, index);
    }

    /** Inclusive 1-based range, clamped and ordered ascending; empty when {@code count <= 0}. */
    public static int[] range(int count, int from, int to) {
        if (count <= 0) return new int[0];
        int start = Math.max(1, Math.min(count, from));
        int end = Math.max(1, Math.min(count, to));
        if (start > end) {
            int swap = start;
            start = end;
            end = swap;
        }
        int[] result = new int[end - start + 1];
        for (int i = 0; i < result.length; i++) result[i] = start + i;
        return result;
    }

    /** 0-based indices into a Java list, derived from an inclusive 1-based range. */
    public static List<Integer> indices(int count, int from, int to) {
        int[] range = range(count, from, to);
        List<Integer> result = new ArrayList<>(range.length);
        for (int value : range) result.add(value - 1);
        return result;
    }

    public static boolean contains(int[] range, int index) {
        if (range == null) return false;
        for (int value : range) if (value == index) return true;
        return false;
    }
}
