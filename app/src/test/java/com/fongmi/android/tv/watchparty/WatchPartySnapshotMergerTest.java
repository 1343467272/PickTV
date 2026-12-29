package com.fongmi.android.tv.watchparty;

import static org.junit.Assert.assertEquals;

import java.util.ArrayList;

import org.junit.Test;

public class WatchPartySnapshotMergerTest {

    @Test
    public void staleSnapshotCannotReplaceNewerPlayback() {
        WatchPartyModels.Snapshot current = snapshot(8, 8000);
        current.room.controllerId = "new-controller";
        current.room.sourceBundle = new WatchPartyModels.SourceBundle("https://new.example/config.json", "");
        WatchPartyModels.Participant granted = new WatchPartyModels.Participant();
        granted.id = "granted";
        granted.canControl = true;
        current.participants.add(granted);
        WatchPartyModels.Snapshot incoming = snapshot(7, 7000);
        incoming.room.controllerId = "old-controller";
        incoming.room.sourceBundle = new WatchPartyModels.SourceBundle("https://old.example/config.json", "");

        WatchPartyModels.Snapshot merged = WatchPartySnapshotMerger.merge(current, incoming);

        assertEquals(8, merged.room.sequence);
        assertEquals(8000, merged.room.playback.positionMs);
        assertEquals("new-controller", merged.room.controllerId);
        assertEquals("https://new.example/config.json", merged.room.sourceBundle.vodConfigUrl);
        assertEquals("granted", merged.participants.get(0).id);
    }

    @Test
    public void keepsChatReceivedWhileSnapshotWasInFlight() {
        WatchPartyModels.Snapshot current = snapshot(8, 8000);
        current.messages.add(message("new", 20));
        WatchPartyModels.Snapshot incoming = snapshot(8, 8000);
        incoming.messages.add(message("old", 10));

        WatchPartyModels.Snapshot merged = WatchPartySnapshotMerger.merge(current, incoming);

        assertEquals(2, merged.messages.size());
        assertEquals("old", merged.messages.get(0).id);
        assertEquals("new", merged.messages.get(1).id);
    }

    private WatchPartyModels.Snapshot snapshot(long sequence, long position) {
        WatchPartyModels.Snapshot snapshot = new WatchPartyModels.Snapshot();
        snapshot.room.sequence = sequence;
        snapshot.room.playback.positionMs = position;
        snapshot.messages = new ArrayList<>();
        return snapshot;
    }

    private WatchPartyModels.ChatMessage message(String id, long createdAt) {
        WatchPartyModels.ChatMessage message = new WatchPartyModels.ChatMessage();
        message.id = id;
        message.createdAt = createdAt;
        return message;
    }
}
