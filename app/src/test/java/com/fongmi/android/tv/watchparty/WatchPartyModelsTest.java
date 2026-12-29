package com.fongmi.android.tv.watchparty;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.annotations.SerializedName;

import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Map;

public class WatchPartyModelsTest {

    @Test
    public void normalizeReplacesNullCollectionsFromJson() {
        WatchPartyModels.SessionResponse session = new Gson().fromJson("{\"snapshot\":{\"room\":null,\"participants\":null,\"messages\":null}}", WatchPartyModels.SessionResponse.class).normalize();

        assertNotNull(session.snapshot.room);
        assertNotNull(session.snapshot.room.playback);
        assertNotNull(session.snapshot.participants);
        assertNotNull(session.snapshot.messages);
        assertEquals(0, session.snapshot.messages.size());
    }

    @Test
    public void serializesOnlyPortableMediaIdentity() {
        WatchPartyModels.MediaDescriptor media = new WatchPartyModels.MediaDescriptor("site", "vod", "Movie", "poster", "line", "Episode 2", 1);
        String json = new Gson().toJson(media);

        assertTrue(json.contains("\"siteKey\":\"site\""));
        assertTrue(json.contains("\"episodeIndex\":1"));
        assertFalse(json.contains("cookie"));
        assertFalse(json.contains("headers"));
        assertFalse(json.contains("playUrl"));
    }

    @Test
    public void episodeIdentityIncludesSiteLineAndIndex() {
        WatchPartyModels.MediaDescriptor first = new WatchPartyModels.MediaDescriptor("site", "vod", "Movie", "", "line", "Episode 2", 1);
        WatchPartyModels.MediaDescriptor same = new WatchPartyModels.MediaDescriptor("site", "vod", "Localized", "other", "line", "Second", 1);
        WatchPartyModels.MediaDescriptor otherLine = new WatchPartyModels.MediaDescriptor("site", "vod", "Movie", "", "line-2", "Episode 2", 1);

        assertTrue(first.sameEpisode(same));
        assertFalse(first.sameEpisode(otherLine));
    }

    @Test
    public void envelopeRoundTrips() {
        WatchPartyModels.Envelope envelope = new WatchPartyModels.Envelope();
        envelope.version = 1;
        envelope.type = "PLAY";
        envelope.roomId = "ABC234";
        envelope.sequence = 42;

        WatchPartyModels.Envelope decoded = new Gson().fromJson(new Gson().toJson(envelope), WatchPartyModels.Envelope.class);
        assertEquals(1, decoded.version);
        assertEquals("PLAY", decoded.type);
        assertEquals("ABC234", decoded.roomId);
        assertEquals(42, decoded.sequence);
    }

    @Test
    public void sessionKeepsSakuraFrpWssEndpointWithCustomPort() {
        WatchPartyModels.SessionResponse session = new Gson().fromJson("{\"livekitUrl\":\"wss://party.example.com:23450\"}", WatchPartyModels.SessionResponse.class);

        assertEquals("wss://party.example.com:23450", session.livekitUrl);
    }

    @Test
    public void requiresBothLiveKitUrlAndToken() {
        WatchPartyModels.SessionResponse session = new WatchPartyModels.SessionResponse();
        assertFalse(session.hasLiveKit());

        session.livekitUrl = "ws://192.168.1.8:7880";
        assertFalse(session.hasLiveKit());

        session.livekitToken = "token";
        assertTrue(session.hasLiveKit());

        session.livekitUrl = "   ";
        assertFalse(session.hasLiveKit());
    }

    @Test
    public void playbackControlSupportsHostGrantAndLegacyController() {
        WatchPartyModels.Snapshot snapshot = new WatchPartyModels.Snapshot();
        snapshot.room.hostId = "host";
        snapshot.room.controllerId = "legacy";
        WatchPartyModels.Participant granted = new WatchPartyModels.Participant();
        granted.id = "granted";
        granted.canControl = true;
        WatchPartyModels.Participant follower = new WatchPartyModels.Participant();
        follower.id = "follower";
        snapshot.participants.add(granted);
        snapshot.participants.add(follower);

        assertTrue(WatchPartyManager.hasPlaybackControl(snapshot, "host"));
        assertTrue(WatchPartyManager.hasPlaybackControl(snapshot, "legacy"));
        assertTrue(WatchPartyManager.hasPlaybackControl(snapshot, "granted"));
        assertFalse(WatchPartyManager.hasPlaybackControl(snapshot, "follower"));
    }

    @Test
    public void roomCloseReasonUsesSpecificAndFallbackMessages() {
        assertEquals(com.fongmi.android.tv.R.string.party_closed_playback_idle, WatchPartyManager.roomClosedMessage("playback_idle"));
        assertEquals(com.fongmi.android.tv.R.string.party_closed_host, WatchPartyManager.roomClosedMessage("host_closed"));
        assertEquals(com.fongmi.android.tv.R.string.party_closed_generic, WatchPartyManager.roomClosedMessage("future_reason"));
        assertEquals(com.fongmi.android.tv.R.string.party_closed_generic, WatchPartyManager.roomClosedMessage(null));
    }

    @Test
    public void everyProtocolFieldHasStableSerializedName() {
        Class<?>[] protocolTypes = {
                WatchPartyModels.MediaDescriptor.class,
                WatchPartyModels.PlaybackState.class,
                WatchPartyModels.SourceBundle.class,
                WatchPartyModels.RoomState.class,
                WatchPartyModels.Participant.class,
                WatchPartyModels.ChatMessage.class,
                WatchPartyModels.Snapshot.class,
                WatchPartyModels.SessionResponse.class,
                WatchPartyModels.Envelope.class,
                WatchPartyModels.ApiError.class,
                WatchPartyModels.ErrorBody.class,
                WatchPartyModels.ServerTimeResponse.class,
                WatchPartyModels.RoomClosedPayload.class,
        };
        for (Class<?> type : protocolTypes) {
            for (Field field : type.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) || field.isSynthetic()) continue;
                SerializedName annotation = field.getAnnotation(SerializedName.class);
                assertNotNull(type.getSimpleName() + "." + field.getName(), annotation);
                assertEquals(field.getName(), annotation.value());
            }
        }
    }

    @Test
    public void createRequestKeepsProtocolFieldNames() {
        WatchPartyModels.MediaDescriptor media = new WatchPartyModels.MediaDescriptor("site", "vod", "Movie", "", "line", "Episode 1", 0);
        WatchPartyModels.PlaybackState playback = new WatchPartyModels.PlaybackState();
        playback.media = media;
        playback.playing = true;
        WatchPartyModels.SourceBundle sourceBundle = new WatchPartyModels.SourceBundle("https://source.example/vod.json?token=abc", "http://192.168.1.8/live.m3u");
        Map<String, Object> body = WatchPartyApi.createBody("a10b0c", "key", "Host", "device", media, playback, sourceBundle);
        String json = new Gson().toJson(body);
        JsonObject sources = JsonParser.parseString(json).getAsJsonObject().getAsJsonObject("sourceBundle");

        assertTrue(json.contains("\"roomCode\":\"A10B0C\""));
        assertTrue(json.contains("\"siteKey\":\"site\""));
        assertTrue(json.contains("\"vodId\":\"vod\""));
        assertTrue(json.contains("\"playing\":true"));
        assertEquals("https://source.example/vod.json?token=abc", sources.get("vodConfigUrl").getAsString());
        assertEquals("http://192.168.1.8/live.m3u", sources.get("liveConfigUrl").getAsString());
    }

    @Test
    public void apiErrorUsesMessageAndBoundedFallbackBody() {
        assertEquals("siteKey and vodId are required", WatchPartyApi.errorMessage("{\"error\":{\"message\":\"siteKey and vodId are required\"}}", 400));
        assertEquals("HTTP 400: proxy rejected request", WatchPartyApi.errorMessage("  proxy  rejected\nrequest  ", 400));
        assertEquals("HTTP 400", WatchPartyApi.errorMessage("", 400));
        String fallback = WatchPartyApi.errorMessage("x".repeat(300), 400);
        assertTrue(fallback.endsWith("..."));
        assertTrue(fallback.length() <= "HTTP 400: ".length() + 203);
    }
}
