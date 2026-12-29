package com.fongmi.android.tv.watchparty;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public final class WatchPartyChatQueue {

    public static final int MAX_VISIBLE = 3;
    public static final long DISPLAY_MILLIS = 5_000L;
    private static final int MAX_SEEN_IDS = 200;

    public record Entry(String messageId, String nickname, String text, long expiresAt) {
    }

    private final List<Entry> entries = new ArrayList<>();
    private final Set<String> seenIds = new LinkedHashSet<>();

    public boolean add(WatchPartyModels.ChatMessage message, long now) {
        removeExpired(now);
        if (message == null || value(message.id).isEmpty() || !seenIds.add(message.id)) return false;
        trimSeenIds();
        entries.add(new Entry(message.id, value(message.nickname), value(message.text), now + DISPLAY_MILLIS));
        while (entries.size() > MAX_VISIBLE) entries.remove(0);
        return true;
    }

    public boolean removeExpired(long now) {
        return entries.removeIf(entry -> entry.expiresAt() <= now);
    }

    public List<Entry> snapshot() {
        return List.copyOf(entries);
    }

    public long nextExpiry() {
        return entries.isEmpty() ? 0 : entries.get(0).expiresAt();
    }

    public void clear() {
        entries.clear();
        seenIds.clear();
    }

    private void trimSeenIds() {
        while (seenIds.size() > MAX_SEEN_IDS) {
            String oldest = seenIds.iterator().next();
            seenIds.remove(oldest);
        }
    }

    private static String value(String value) {
        return value == null ? "" : value;
    }
}
