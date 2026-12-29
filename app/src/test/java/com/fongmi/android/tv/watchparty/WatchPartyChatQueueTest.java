package com.fongmi.android.tv.watchparty;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class WatchPartyChatQueueTest {

    @Test
    public void keepsOnlyThreeNewestMessages() {
        WatchPartyChatQueue queue = new WatchPartyChatQueue();
        for (int i = 1; i <= 4; i++) assertTrue(queue.add(message("m" + i), i));

        assertEquals(3, queue.snapshot().size());
        assertEquals("m2", queue.snapshot().get(0).messageId());
        assertEquals("m4", queue.snapshot().get(2).messageId());
    }

    @Test
    public void rejectsDuplicateMessageIds() {
        WatchPartyChatQueue queue = new WatchPartyChatQueue();
        assertTrue(queue.add(message("same"), 10));
        assertFalse(queue.add(message("same"), 20));
        assertEquals(1, queue.snapshot().size());
    }

    @Test
    public void expiresMessagesAfterFiveSeconds() {
        WatchPartyChatQueue queue = new WatchPartyChatQueue();
        queue.add(message("m1"), 100);

        assertFalse(queue.removeExpired(5_099));
        assertEquals(1, queue.snapshot().size());
        assertTrue(queue.removeExpired(5_100));
        assertTrue(queue.snapshot().isEmpty());
    }

    @Test
    public void clearRemovesEntriesAndDedupeHistory() {
        WatchPartyChatQueue queue = new WatchPartyChatQueue();
        queue.add(message("m1"), 0);
        queue.clear();

        assertTrue(queue.snapshot().isEmpty());
        assertTrue(queue.add(message("m1"), 1));
    }

    private WatchPartyModels.ChatMessage message(String id) {
        WatchPartyModels.ChatMessage message = new WatchPartyModels.ChatMessage();
        message.id = id;
        message.nickname = "Member";
        message.text = "Message";
        return message;
    }
}
