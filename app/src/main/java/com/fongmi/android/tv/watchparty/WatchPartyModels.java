package com.fongmi.android.tv.watchparty;

import com.google.gson.annotations.SerializedName;

import java.util.ArrayList;
import java.util.List;

public final class WatchPartyModels {

    public static final String TOPIC = "picktv.watchparty.v1";
    public static final String ROOM_CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ0123456789";
    public static final int ROOM_CODE_LENGTH = 6;

    private WatchPartyModels() {
    }

    public static String normalizeRoomCode(String code) {
        return value(code).trim().toUpperCase(java.util.Locale.ROOT);
    }

    public static boolean isValidRoomCode(String code) {
        code = normalizeRoomCode(code);
        if (code.length() != ROOM_CODE_LENGTH) return false;
        for (int i = 0; i < code.length(); i++) if (ROOM_CODE_ALPHABET.indexOf(code.charAt(i)) < 0) return false;
        return true;
    }

    public static class MediaDescriptor {
        @SerializedName("siteKey")
        public String siteKey = "";
        @SerializedName("vodId")
        public String vodId = "";
        @SerializedName("vodName")
        public String vodName = "";
        @SerializedName("vodPic")
        public String vodPic = "";
        @SerializedName("flag")
        public String flag = "";
        @SerializedName("episodeName")
        public String episodeName = "";
        @SerializedName("episodeIndex")
        public int episodeIndex;

        public MediaDescriptor() {
        }

        public MediaDescriptor(String siteKey, String vodId, String vodName, String vodPic, String flag, String episodeName, int episodeIndex) {
            this.siteKey = siteKey;
            this.vodId = vodId;
            this.vodName = vodName;
            this.vodPic = vodPic;
            this.flag = flag;
            this.episodeName = episodeName;
            this.episodeIndex = episodeIndex;
        }

        public boolean sameEpisode(MediaDescriptor other) {
            if (other == null || !value(siteKey).equals(value(other.siteKey)) || !value(vodId).equals(value(other.vodId))
                    || !value(flag).equals(value(other.flag))) return false;
            String name = value(episodeName);
            return (!name.isEmpty() && name.equals(value(other.episodeName))) || episodeIndex == other.episodeIndex;
        }
    }

    public static class PlaybackState {
        @SerializedName("media")
        public MediaDescriptor media = new MediaDescriptor();
        @SerializedName("positionMs")
        public long positionMs;
        @SerializedName("durationMs")
        public long durationMs;
        @SerializedName("playing")
        public boolean playing;
        @SerializedName("idle")
        public boolean idle;
        @SerializedName("speed")
        public double speed = 1;
        @SerializedName("updatedAt")
        public long updatedAt;

        public PlaybackState normalize() {
            if (media == null) media = new MediaDescriptor();
            return this;
        }
    }

    public static class SourceBundle {
        @SerializedName("version")
        public int version = 1;
        @SerializedName("vodConfigUrl")
        public String vodConfigUrl = "";
        @SerializedName("liveConfigUrl")
        public String liveConfigUrl = "";

        public SourceBundle() {
        }

        public SourceBundle(String vodConfigUrl, String liveConfigUrl) {
            this.vodConfigUrl = value(vodConfigUrl);
            this.liveConfigUrl = value(liveConfigUrl);
        }

        public boolean isEmpty() {
            return value(vodConfigUrl).isEmpty() && value(liveConfigUrl).isEmpty();
        }

        public boolean sameAs(SourceBundle other) {
            if (other == null) return isEmpty();
            return version == other.version && value(vodConfigUrl).equals(value(other.vodConfigUrl)) && value(liveConfigUrl).equals(value(other.liveConfigUrl));
        }
    }

    public static class RoomState {
        @SerializedName("code")
        public String code = "";
        @SerializedName("hostId")
        public String hostId = "";
        @SerializedName("controllerId")
        public String controllerId = "";
        @SerializedName("sequence")
        public long sequence;
        @SerializedName("mediaEpoch")
        public long mediaEpoch;
        @SerializedName("playback")
        public PlaybackState playback = new PlaybackState();
        @SerializedName("sourceBundle")
        public SourceBundle sourceBundle;
        @SerializedName("createdAt")
        public long createdAt;
        @SerializedName("expiresAt")
        public long expiresAt;

        public RoomState normalize() {
            if (playback == null) playback = new PlaybackState();
            playback.normalize();
            if (sourceBundle != null && sourceBundle.isEmpty()) sourceBundle = null;
            return this;
        }
    }

    public static class Participant {
        @SerializedName("id")
        public String id = "";
        @SerializedName("nickname")
        public String nickname = "";
        @SerializedName("joinedAt")
        public long joinedAt;
        @SerializedName("active")
        public boolean active;
        @SerializedName("micBlocked")
        public boolean micBlocked;
        @SerializedName("canControl")
        public boolean canControl;
    }

    public static class ChatMessage {
        @SerializedName("id")
        public String id = "";
        @SerializedName("participantId")
        public String participantId = "";
        @SerializedName("nickname")
        public String nickname = "";
        @SerializedName("text")
        public String text = "";
        @SerializedName("createdAt")
        public long createdAt;
    }

    public static class Snapshot {
        @SerializedName("room")
        public RoomState room = new RoomState();
        @SerializedName("participants")
        public List<Participant> participants = new ArrayList<>();
        @SerializedName("messages")
        public List<ChatMessage> messages = new ArrayList<>();

        public Snapshot normalize() {
            if (room == null) room = new RoomState();
            room.normalize();
            if (participants == null) participants = new ArrayList<>();
            if (messages == null) messages = new ArrayList<>();
            return this;
        }
    }

    public static class SessionResponse {
        @SerializedName("roomCode")
        public String roomCode = "";
        @SerializedName("participantId")
        public String participantId = "";
        @SerializedName("sessionToken")
        public String sessionToken = "";
        @SerializedName("livekitUrl")
        public String livekitUrl = "";
        @SerializedName("livekitToken")
        public String livekitToken = "";
        @SerializedName("snapshot")
        public Snapshot snapshot = new Snapshot();

        public SessionResponse normalize() {
            if (snapshot == null) snapshot = new Snapshot();
            snapshot.normalize();
            return this;
        }

        /** True when the server returned a usable LiveKit endpoint and token. */
        public boolean hasLiveKit() {
            return livekitUrl != null && !livekitUrl.trim().isEmpty()
                    && livekitToken != null && !livekitToken.trim().isEmpty();
        }
    }

    public static class Envelope {
        @SerializedName("version")
        public int version;
        @SerializedName("type")
        public String type = "";
        @SerializedName("roomId")
        public String roomId = "";
        @SerializedName("mediaEpoch")
        public long mediaEpoch;
        @SerializedName("sequence")
        public long sequence;
        @SerializedName("serverTime")
        public long serverTime;
        @SerializedName("senderId")
        public String senderId = "";
        @SerializedName("payload")
        public Object payload;
    }

    public static class ApiError {
        @SerializedName("error")
        public ErrorBody error;
    }

    public static class ErrorBody {
        @SerializedName("code")
        public String code;
        @SerializedName("message")
        public String message;
    }

    public static class ServerTimeResponse {
        @SerializedName("serverTime")
        public long serverTime;
    }

    public static class RoomClosedPayload {
        @SerializedName("reason")
        public String reason;
    }

    static String value(String value) {
        return value == null ? "" : value;
    }
}
