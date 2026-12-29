package com.fongmi.android.tv.watchparty;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class WatchPartySnapshotMerger {

    private static final int MAX_MESSAGES = 100;

    private WatchPartySnapshotMerger() {
    }

    public static WatchPartyModels.Snapshot merge(WatchPartyModels.Snapshot current, WatchPartyModels.Snapshot incoming) {
        if (current == null) return incoming;
        if (incoming == null) return current;
        if (current.room != null && incoming.room != null && incoming.room.sequence < current.room.sequence) {
            incoming.room.playback = current.room.playback;
            incoming.room.hostId = current.room.hostId;
            incoming.room.controllerId = current.room.controllerId;
            incoming.room.sequence = current.room.sequence;
            incoming.room.mediaEpoch = current.room.mediaEpoch;
            incoming.room.sourceBundle = current.room.sourceBundle;
            incoming.participants = current.participants;
        }
        incoming.messages = mergeMessages(current.messages, incoming.messages);
        return incoming;
    }

    private static List<WatchPartyModels.ChatMessage> mergeMessages(List<WatchPartyModels.ChatMessage> current, List<WatchPartyModels.ChatMessage> incoming) {
        Map<String, WatchPartyModels.ChatMessage> byId = new LinkedHashMap<>();
        addMessages(byId, current);
        addMessages(byId, incoming);
        List<WatchPartyModels.ChatMessage> result = new ArrayList<>(byId.values());
        result.sort(Comparator.comparingLong((WatchPartyModels.ChatMessage message) -> message.createdAt).thenComparing(message -> message.id));
        if (result.size() > MAX_MESSAGES) return new ArrayList<>(result.subList(result.size() - MAX_MESSAGES, result.size()));
        return result;
    }

    private static void addMessages(Map<String, WatchPartyModels.ChatMessage> result, List<WatchPartyModels.ChatMessage> messages) {
        if (messages == null) return;
        for (WatchPartyModels.ChatMessage message : messages) {
            if (message != null && message.id != null && !message.id.isEmpty()) result.put(message.id, message);
        }
    }
}
