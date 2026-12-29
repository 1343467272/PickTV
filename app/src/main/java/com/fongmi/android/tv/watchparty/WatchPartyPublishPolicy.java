package com.fongmi.android.tv.watchparty;

/**
 * Pure rule for upgrading a reliable playback command to LOAD when the local media no longer matches
 * the room media, so the room follows a host that starts a different VOD instead of staying on the old one.
 */
public final class WatchPartyPublishPolicy {

    private WatchPartyPublishPolicy() {
    }

    public static String effectiveType(String type, boolean snapshot, WatchPartyModels.MediaDescriptor local, WatchPartyModels.MediaDescriptor room) {
        if (snapshot || type == null) return type;
        if ("LOAD".equals(type) || "CHANGE_EPISODE".equals(type)) return type;
        if (local == null) return type;
        if (room == null || !room.sameEpisode(local)) return "LOAD";
        return type;
    }

    /**
     * Decides whether an incoming room state should change this device's local media.
     * Followers adopt the room media; the active controller owns the media choice, so an echoed
     * room state must not drag it back to the previous title while it switches to a new one.
     */
    public static boolean shouldAdoptRoomMedia(boolean activeController, WatchPartyModels.MediaDescriptor local, WatchPartyModels.MediaDescriptor room) {
        if (activeController) return false;
        if (room == null) return false;
        if (local == null) return true;
        return !local.sameEpisode(room);
    }
}
