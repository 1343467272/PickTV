package com.fongmi.android.tv.watchparty;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class WatchPartyChatPopupPolicyTest {

    @Test
    public void showsOnlyRemoteMessagesWhilePlaybackIsVisible() {
        WatchPartyModels.ChatMessage remote = message("other");
        assertTrue(WatchPartyChatPopupPolicy.shouldShow(remote, "me", true, true, false, false));
        assertFalse(WatchPartyChatPopupPolicy.shouldShow(message("me"), "me", true, true, false, false));
    }

    @Test
    public void suppressesDisabledBackgroundPipAndPanelStates() {
        WatchPartyModels.ChatMessage remote = message("other");
        assertFalse(WatchPartyChatPopupPolicy.shouldShow(remote, "me", false, true, false, false));
        assertFalse(WatchPartyChatPopupPolicy.shouldShow(remote, "me", true, false, false, false));
        assertFalse(WatchPartyChatPopupPolicy.shouldShow(remote, "me", true, true, true, false));
        assertFalse(WatchPartyChatPopupPolicy.shouldShow(remote, "me", true, true, false, true));
    }

    private WatchPartyModels.ChatMessage message(String participantId) {
        WatchPartyModels.ChatMessage message = new WatchPartyModels.ChatMessage();
        message.participantId = participantId;
        return message;
    }
}
