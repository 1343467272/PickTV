package com.fongmi.android.tv.ui.custom;

import java.util.HashMap;
import java.util.Map;
import java.util.HashSet;
import java.util.Set;

/** Deterministic, sticky lane assignment for the lifetime of an overlay. */
public final class StableDanmakuLanes {
    public static final int SCROLL = 0;
    public static final int TOP = 1;
    public static final int BOTTOM = 2;
    private final Map<String, Integer>[] assigned = new Map[]{new HashMap<>(), new HashMap<>(), new HashMap<>()};
    private final Set<Integer>[] occupied = new Set[]{new HashSet<>(), new HashSet<>(), new HashSet<>()};

    public void beginFrame() {
        for (Set<Integer> lanes : occupied) lanes.clear();
    }

    public int lane(int kind, int sequence, long timeMs, String text, int limit) {
        return lane(kind, sequence, timeMs, text, limit, false);
    }

    public int lane(int kind, int sequence, long timeMs, String text, int limit, boolean allowOverlap) {
        return lane(kind, sequence, timeMs, text, limit, 1, allowOverlap);
    }

    public int lane(int kind, int sequence, long timeMs, String text, int limit, int span, boolean allowOverlap) {
        if (kind < 0 || kind >= assigned.length) kind = SCROLL;
        limit = Math.max(1, limit);
        span = Math.max(1, Math.min(limit, span));
        String key = sequence + "|" + timeMs + "|" + (text == null ? "" : text);
        Integer existing = assigned[kind].get(key);
        if (existing != null && existing + span <= limit && (allowOverlap || occupy(kind, existing, span))) return existing;
        int start = floorMod(hash(key), limit);
        int selected = -1;
        for (int n = 0; n < limit * 2 - 1; n++) {
            int distance = (n + 1) / 2;
            int candidate = n == 0 ? start : n % 2 == 1 ? start + distance : start - distance;
            if (candidate >= 0 && candidate + span <= limit && (allowOverlap || isFree(kind, candidate, span))) {
                selected = candidate;
                break;
            }
        }
        if (selected < 0) return -1;
        if (!allowOverlap) occupy(kind, selected, span);
        assigned[kind].put(key, selected);
        return selected;
    }

    private boolean isFree(int kind, int start, int span) {
        for (int lane = start; lane < start + span; lane++) if (occupied[kind].contains(lane)) return false;
        return true;
    }

    private boolean occupy(int kind, int start, int span) {
        if (!isFree(kind, start, span)) return false;
        for (int lane = start; lane < start + span; lane++) occupied[kind].add(lane);
        return true;
    }

    private static int hash(String value) {
        int hash = 0x811c9dc5;
        for (int i = 0; i < value.length(); i++) hash = (hash ^ value.charAt(i)) * 0x01000193;
        return hash & 0x7fffffff;
    }
    private static int floorMod(int value, int divisor) { return value % divisor; }
}
