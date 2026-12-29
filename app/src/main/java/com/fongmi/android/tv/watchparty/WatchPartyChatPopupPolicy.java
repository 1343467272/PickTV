package com.fongmi.android.tv.watchparty;

public final class WatchPartyChatPopupPolicy {

    private WatchPartyChatPopupPolicy() {
    }

    public static boolean shouldShow(WatchPartyModels.ChatMessage message, String participantId, boolean enabled, boolean foreground, boolean pictureInPicture, boolean panelVisible) {
        if (message == null || !enabled || !foreground || pictureInPicture || panelVisible) return false;
        String senderId = message.participantId == null ? "" : message.participantId;
        String ownId = participantId == null ? "" : participantId;
        return !senderId.equals(ownId);
    }
}
