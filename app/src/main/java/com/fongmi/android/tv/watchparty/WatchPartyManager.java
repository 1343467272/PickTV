package com.fongmi.android.tv.watchparty;

import android.content.Context;
import android.content.Intent;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.api.config.LiveConfig;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.service.WatchPartyService;
import com.fongmi.android.tv.player.PlayerManager;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.Task;
import com.google.gson.JsonElement;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

public final class WatchPartyManager implements LiveKitRoomBridge.Listener {

    public interface Listener {
        default void onSessionChanged(@Nullable WatchPartyModels.Snapshot snapshot) {}
        default void onPlayback(WatchPartyModels.PlaybackState state, String type) {}
        default void onControllerChanged() {}
        default void onChat(WatchPartyModels.ChatMessage message) {}
        default void onChatPanelVisibilityChanged(boolean visible) {}
        default void onChatPopupSettingChanged(boolean enabled) {}
        default void onActiveSpeakers(List<String> participantIds) {}
        default void onMicrophoneChanged(boolean enabled) {}
        default void onMixChanged() {}
        default void onPartyError(String message) {}
    }

    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private final WatchPartyApi api = new WatchPartyApi();
    private final WatchPartySourceImporter sourceImporter = new WatchPartySourceImporter();
    private final Context context = App.get();
    private LiveKitRoomBridge liveKit;
    private volatile WatchPartyModels.SessionResponse session;
    private ScheduledFuture<?> heartbeat;
    private ScheduledFuture<?> tokenRefresh;
    private ScheduledFuture<?> reconnect;
    private long serverOffsetMs;
    private long lastPlaybackSequence;
    private volatile boolean connected;
    private boolean microphoneEnabled;
    private int unreadCount;
    private volatile long sessionGeneration;
    private boolean hostSourceSharingEnabled;
    private boolean chatPanelVisible;
    private String lastLiveKitNotice = "";

    private static class Loader { static final WatchPartyManager INSTANCE = new WatchPartyManager(); }
    public static WatchPartyManager get() { return Loader.INSTANCE; }
    private WatchPartyManager() {}

    public void addListener(Listener listener) { listeners.addIfAbsent(listener); }
    public void removeListener(Listener listener) { listeners.remove(listener); }
    public boolean isJoined() { return session != null; }
    public boolean isConnected() { return connected; }
    public boolean isMicrophoneEnabled() { return microphoneEnabled; }
    public int getUnreadCount() { return unreadCount; }
    public boolean isChatPanelVisible() { return chatPanelVisible; }
    public void markChatRead() { unreadCount = 0; }

    public void setChatPanelVisible(boolean visible) {
        if (chatPanelVisible == visible) return;
        chatPanelVisible = visible;
        listeners.forEach(listener -> listener.onChatPanelVisibilityChanged(visible));
    }

    public void setChatPopupsEnabled(boolean enabled) {
        WatchPartySetting.setChatPopupsEnabled(enabled);
        listeners.forEach(listener -> listener.onChatPopupSettingChanged(enabled));
    }
    public WatchPartyModels.Snapshot getSnapshot() { return session == null ? null : session.snapshot; }
    public String getRoomCode() { return session == null ? "" : session.roomCode; }
    public String getParticipantId() { return session == null ? "" : session.participantId; }
    public boolean isHost() { return isJoined() && session.participantId.equals(session.snapshot.room.hostId); }
    public boolean canControl() { return !isJoined() || hasPlaybackControl(session.snapshot, session.participantId); }
    public boolean isActiveController() { return isJoined() && session.participantId.equals(session.snapshot.room.controllerId); }
    public long serverNow() { return System.currentTimeMillis() + serverOffsetMs; }

    static boolean hasPlaybackControl(WatchPartyModels.Snapshot snapshot, String participantId) {
        if (snapshot == null || snapshot.room == null || participantId == null) return false;
        if (participantId.equals(snapshot.room.hostId) || participantId.equals(snapshot.room.controllerId)) return true;
        for (WatchPartyModels.Participant participant : snapshot.participants) {
            if (participantId.equals(participant.id)) return participant.canControl;
        }
        return false;
    }

    static int roomClosedMessage(String reason) {
        if ("playback_idle".equals(reason)) return com.fongmi.android.tv.R.string.party_closed_playback_idle;
        if ("host_closed".equals(reason)) return com.fongmi.android.tv.R.string.party_closed_host;
        return com.fongmi.android.tv.R.string.party_closed_generic;
    }

    public boolean rejectLocalPlaybackControl(PlayerManager player) {
        if (!isJoined() || canControl()) return false;
        Notify.show(com.fongmi.android.tv.R.string.party_control_denied);
        WatchPartyModels.PlaybackState state = session.snapshot.room.playback;
        if (state == null) return true;
        long target = state.positionMs;
        if (state.playing) target += (long) (Math.max(0, serverNow() - state.updatedAt) * state.speed);
        if (state.durationMs > 0) target = Math.min(target, state.durationMs);
        player.seekTo(Math.max(0, target));
        player.setSpeed((float) state.speed);
        if (state.playing) player.play(); else player.pause();
        return true;
    }

    public void create(String roomCode, WatchPartyModels.MediaDescriptor media, WatchPartyModels.PlaybackState playback, boolean shareSources, Consumer<Boolean> callback) {
        WatchPartyModels.SourceBundle sourceBundle = shareSources ? currentSourceBundle() : null;
        api.create(WatchPartyModels.normalizeRoomCode(roomCode), media, playback, sourceBundle, result -> acceptSession(result, shareSources, callback));
    }

    public void join(String code, Consumer<Boolean> callback) {
        api.join(code.trim().toUpperCase(), result -> acceptSession(result, false, callback));
    }

    private void acceptSession(WatchPartyApi.Result<WatchPartyModels.SessionResponse> result, boolean shareSources, Consumer<Boolean> callback) {
        if (!result.isSuccess()) { notifyError(result.error()); callback.accept(false); return; }
        leave(false);
        session = result.value().normalize();
        android.util.Log.i("WatchParty", "session setup server=" + WatchPartySetting.getServer() + " livekitUrl=" + session.livekitUrl + " hasToken=" + (session.livekitToken != null && !session.livekitToken.trim().isEmpty()));
        hostSourceSharingEnabled = shareSources;
        sessionGeneration++;
        unreadCount = 0;
        lastPlaybackSequence = session.snapshot.room.sequence;
        liveKit = new LiveKitRoomBridge(context, this);
        liveKit.setMixPercent(WatchPartySetting.getMix());
        lastLiveKitNotice = "";
        if (session.hasLiveKit()) liveKit.connect(session.livekitUrl, session.livekitToken);
        else notifyLiveKitOnce(context.getString(com.fongmi.android.tv.R.string.party_livekit_missing));
        calibrateClock();
        heartbeat = Task.scheduler().scheduleAtFixedRate(this::heartbeat, 0, 10, TimeUnit.SECONDS);
        tokenRefresh = Task.scheduler().scheduleAtFixedRate(this::refreshTokens, 60, 30, TimeUnit.MINUTES);
        startSessionService();
        notifySession();
        callback.accept(true);
    }

    public void refresh() {
        WatchPartyModels.SessionResponse current = session;
        long generation = sessionGeneration;
        if (current == null) return;
        api.snapshot(current.roomCode, current.sessionToken, result -> {
            if (generation != sessionGeneration || session == null) return;
            if (!result.isSuccess()) { notifyError(result.error()); return; }
            session.snapshot = WatchPartySnapshotMerger.merge(session.snapshot, result.value().normalize()).normalize();
            lastPlaybackSequence = Math.max(lastPlaybackSequence, session.snapshot.room.sequence);
            enforceMicrophonePermission();
            notifySession();
        });
    }

    private void heartbeat() {
        WatchPartyModels.SessionResponse current = session;
        if (current != null) api.heartbeat(current.roomCode, current.sessionToken);
    }

    private void refreshTokens() {
        WatchPartyModels.SessionResponse current = session;
        long generation = sessionGeneration;
        if (current == null) return;
        api.refreshSession(current.roomCode, current.sessionToken, result -> {
            if (generation != sessionGeneration) return;
            if (!result.isSuccess()) {
                if (result.status() == 401 || result.status() == 404) leave(false);
                return;
            }
            WatchPartyModels.SessionResponse next = result.value().normalize();
            next.snapshot = WatchPartySnapshotMerger.merge(session == null ? null : session.snapshot, next.snapshot);
            session = next;
            lastPlaybackSequence = Math.max(lastPlaybackSequence, session.snapshot.room.sequence);
            enforceMicrophonePermission();
            calibrateClock();
            notifySession();
        });
    }

    private void calibrateClock() {
        long startedAt = System.currentTimeMillis();
        api.serverTime(result -> {
            if (!result.isSuccess()) return;
            long midpoint = startedAt + (System.currentTimeMillis() - startedAt) / 2;
            serverOffsetMs = result.value() - midpoint;
        });
    }

    public void leave() { leave(true); }

    private void leave(boolean notifyServer) {
        WatchPartyModels.SessionResponse old = session;
        sessionGeneration++;
        session = null;
        connected = false;
        microphoneEnabled = false;
        unreadCount = 0;
        hostSourceSharingEnabled = false;
        sourceImporter.cancel();
        if (heartbeat != null) heartbeat.cancel(false);
        if (tokenRefresh != null) tokenRefresh.cancel(false);
        if (reconnect != null) reconnect.cancel(false);
        heartbeat = null;
        tokenRefresh = null;
        reconnect = null;
        if (liveKit != null) liveKit.disconnect();
        liveKit = null;
        AudioRouteManager.reset(context);
        if (notifyServer && old != null) api.leave(old.roomCode, old.sessionToken);
        context.stopService(new Intent(context, WatchPartyService.class));
        notifySession();
    }

    public void closeRoom(Consumer<Boolean> callback) {
        if (!isHost()) { callback.accept(false); return; }
        api.close(session.roomCode, session.sessionToken, result -> {
            if (!result.isSuccess()) { notifyError(result.error()); callback.accept(false); return; }
            leave(false); callback.accept(true);
        });
    }

    public void sendPlayback(String type, WatchPartyModels.PlaybackState state, boolean snapshot) {
        if (!isJoined() || !canControl() || snapshot && !isActiveController()) return;
        WatchPartyModels.SessionResponse current = session;
        long generation = sessionGeneration;
        if (!snapshot && isHost() && hostSourceSharingEnabled && ("LOAD".equals(type) || "CHANGE_EPISODE".equals(type))) {
            WatchPartyModels.SourceBundle bundle = currentSourceBundle();
            WatchPartyModels.SourceBundle shared = current.snapshot.room.sourceBundle;
            if (bundle == null ? shared != null : !bundle.sameAs(shared)) {
                api.sources(current.roomCode, current.sessionToken, bundle, result -> {
                    if (generation != sessionGeneration || session == null) return;
                    if (!result.isSuccess()) {
                        notifyError(result.error());
                        return;
                    }
                    WatchPartyModels.RoomState updated = result.value().normalize();
                    if (updated.sequence >= session.snapshot.room.sequence) session.snapshot.room = updated;
                    lastPlaybackSequence = Math.max(lastPlaybackSequence, updated.sequence);
                    notifySession();
                    sendPlaybackNow(type, state, false, generation);
                });
                return;
            }
        }
        sendPlaybackNow(type, state, snapshot, generation);
    }

    private void sendPlaybackNow(String type, WatchPartyModels.PlaybackState state, boolean snapshot, long generation) {
        WatchPartyModels.SessionResponse current = session;
        if (current == null) return;
        api.playback(current.roomCode, current.sessionToken, type, state, snapshot, result -> {
            if (generation != sessionGeneration || session == null) return;
            if (!result.isSuccess()) {
                refresh();
                if (!snapshot) notifyError(result.error());
                return;
            }
            acceptPlaybackEnvelope(result.value(), false);
        });
    }

    public void ensureMediaSource(WatchPartyModels.MediaDescriptor media, Consumer<Boolean> callback) {
        WatchPartyModels.SessionResponse current = session;
        if (current == null) {
            callback.accept(false);
            return;
        }
        long generation = sessionGeneration;
        sourceImporter.ensure(media, current.snapshot.room.sourceBundle, result -> {
            if (generation != sessionGeneration || session == null) {
                callback.accept(false);
                return;
            }
            if (!result.success()) notifyError(result.error());
            callback.accept(result.success());
        });
    }

    public static WatchPartyModels.SourceBundle currentSourceBundle() {
        return WatchPartySourceUrls.bundle(VodConfig.getUrl(), LiveConfig.getUrl());
    }

    public void sendChat(String text, Consumer<Boolean> callback) {
        if (!isJoined()) { callback.accept(false); return; }
        text = text == null ? "" : text.trim();
        if (text.isEmpty() || text.length() > 500) { callback.accept(false); return; }
        api.chat(session.roomCode, session.sessionToken, text, result -> {
            if (!result.isSuccess()) { notifyError(result.error()); callback.accept(false); return; }
            callback.accept(true);
        });
    }

    public void transferControl(String participantId) {
        if (!isHost()) return;
        api.controller(session.roomCode, session.sessionToken, participantId, result -> {
            if (!result.isSuccess()) { notifyError(result.error()); return; }
            session.snapshot.room = result.value().normalize();
            lastPlaybackSequence = Math.max(lastPlaybackSequence, session.snapshot.room.sequence);
            notifySession();
        });
    }

    public void setPlaybackControl(String participantId, boolean granted) {
        if (!isHost()) return;
        api.playbackControl(session.roomCode, session.sessionToken, participantId, granted, result -> {
            if (!result.isSuccess()) { notifyError(result.error()); return; }
            refresh();
        });
    }

    public void requestControl() {
        if (!isJoined()) return;
        api.requestControl(session.roomCode, session.sessionToken, result -> { if (!result.isSuccess()) notifyError(result.error()); });
    }

    public void moderate(String participantId, String action) {
        if (!isHost()) return;
        api.moderate(session.roomCode, session.sessionToken, participantId, action, result -> { if (!result.isSuccess()) notifyError(result.error()); });
    }

    public void setMicrophoneEnabled(boolean enabled) {
        if (liveKit != null) liveKit.setMicrophoneEnabled(enabled);
    }

    /** Per-participant software gain for the remote voice track; 1.0 is unity, 2.0 is the 200% cap. */
    public float getRemoteVolume(String participantId) {
        LiveKitRoomBridge bridge = liveKit;
        return bridge == null || participantId == null ? WatchPartyRemoteVolume.DEFAULT : (float) bridge.getRemoteVolume(participantId);
    }

    public void setRemoteVolume(String participantId, float volume) {
        LiveKitRoomBridge bridge = liveKit;
        if (bridge == null || participantId == null) return;
        bridge.setRemoteVolume(participantId, WatchPartyRemoteVolume.clamp(volume));
    }

    /** The voice/video balance edited by the mix button; shared by every party surface. */
    public int getMix() {
        return WatchPartySetting.getMix();
    }

    public void setMix(int percent) {
        int value = WatchPartyMix.clamp(percent);
        WatchPartySetting.setMix(value);
        LiveKitRoomBridge bridge = liveKit;
        if (bridge != null) bridge.setMixPercent(value);
        listeners.forEach(Listener::onMixChanged);
    }

    @Override
    public void onConnected(LiveKitRoomBridge source) {
        if (source != liveKit) return;
        connected = true;
        lastLiveKitNotice = "";
        if (reconnect != null) reconnect.cancel(false);
        reconnect = null;
        listeners.forEach(listener -> listener.onSessionChanged(getSnapshot()));
    }

    @Override
    public void onDisconnected(LiveKitRoomBridge source, String error) {
        if (source != liveKit) return;
        connected = false;
        if (error != null && isJoined()) notifyLiveKitError(error);
        scheduleReconnect();
    }

    /** Turns an opaque native error into an actionable message with the LiveKit URL. */
    private void notifyLiveKitError(String error) {
        WatchPartyModels.SessionResponse current = session;
        String url = current == null || current.livekitUrl == null ? "" : current.livekitUrl.trim();
        String detail = error == null ? "" : error.trim();
        android.util.Log.w("WatchParty", "LiveKit connect failed url=" + url + " error=" + detail);
        if (url.isEmpty()) notifyLiveKitOnce(context.getString(com.fongmi.android.tv.R.string.party_livekit_missing));
        else notifyLiveKitOnce(context.getString(com.fongmi.android.tv.R.string.party_livekit_unreachable, url, detail));
    }

    /** Avoids repeating the same LiveKit failure toast on every reconnect attempt. */
    private void notifyLiveKitOnce(String message) {
        if (message == null || message.isEmpty() || message.equals(lastLiveKitNotice)) return;
        lastLiveKitNotice = message;
        notifyError(message);
    }

    private void scheduleReconnect() {
        if (!isJoined() || reconnect != null && !reconnect.isDone()) return;
        reconnect = Task.scheduler().schedule(this::reconnect, 3, TimeUnit.SECONDS);
    }

    private void reconnect() {
        WatchPartyModels.SessionResponse current = session;
        long generation = sessionGeneration;
        if (current == null || connected) return;
        api.refreshSession(current.roomCode, current.sessionToken, result -> {
            if (generation != sessionGeneration || connected) return;
            if (!result.isSuccess()) {
                if (result.status() == 401 || result.status() == 404) { leave(false); return; }
                reconnect = null;
                scheduleReconnect();
                return;
            }
            WatchPartyModels.SessionResponse next = result.value().normalize();
            next.snapshot = WatchPartySnapshotMerger.merge(session == null ? null : session.snapshot, next.snapshot);
            session = next;
            lastPlaybackSequence = Math.max(lastPlaybackSequence, session.snapshot.room.sequence);
            enforceMicrophonePermission();
            calibrateClock();
            if (liveKit != null && session.hasLiveKit()) liveKit.connect(session.livekitUrl, session.livekitToken);
            notifySession();
        });
    }

    @Override
    public void onData(LiveKitRoomBridge source, byte[] data, String eventTopic) {
        if (source != liveKit || !WatchPartyModels.TOPIC.equals(eventTopic) || session == null) return;
        try {
            String json = new String(data, StandardCharsets.UTF_8);
            WatchPartyModels.Envelope envelope = App.gson().fromJson(json, WatchPartyModels.Envelope.class);
            if (envelope.version != 1 || !session.roomCode.equals(envelope.roomId)) return;
            JsonElement payload = App.gson().toJsonTree(envelope.payload);
            switch (envelope.type) {
                case "PLAY", "PAUSE", "SEEK", "SET_SPEED", "LOAD", "CHANGE_EPISODE", "SNAPSHOT" -> {
                    acceptPlaybackEnvelope(envelope, true);
                }
                case "CHAT" -> {
                    WatchPartyModels.ChatMessage message = App.gson().fromJson(payload, WatchPartyModels.ChatMessage.class);
                    if (session.snapshot.messages.stream().anyMatch(item -> item.id.equals(message.id))) return;
                    session.snapshot.messages.add(message);
                    while (session.snapshot.messages.size() > 100) session.snapshot.messages.remove(0);
                    if (!message.participantId.equals(session.participantId)) unreadCount++;
                    listeners.forEach(listener -> listener.onChat(message));
                }
                case "PARTICIPANTS" -> { refresh(); }
                case "AUTHORITY" -> { refresh(); }
                case "SOURCE_BUNDLE" -> {
                    if (envelope.sequence <= lastPlaybackSequence) return;
                    WatchPartyModels.SourceBundle bundle = App.gson().fromJson(payload, WatchPartyModels.SourceBundle.class);
                    session.snapshot.room.sourceBundle = bundle == null || bundle.isEmpty() ? null : bundle;
                    session.snapshot.room.sequence = envelope.sequence;
                    lastPlaybackSequence = envelope.sequence;
                    notifySession();
                }
                case "ROOM_CLOSED" -> {
                    WatchPartyModels.RoomClosedPayload closed = App.gson().fromJson(payload, WatchPartyModels.RoomClosedPayload.class);
                    notifyError(context.getString(roomClosedMessage(closed == null ? null : closed.reason)));
                    leave(false);
                }
                case "CONTROL_REQUEST" -> {
                    WatchPartyModels.Participant p = App.gson().fromJson(payload, WatchPartyModels.Participant.class);
                    if (isHost()) notifyError(p.nickname + " 请求控制播放");
                }
            }
        } catch (Exception e) {
            notifyError("共同观影消息格式错误");
        }
    }

    @Override
    public void onActiveSpeakers(LiveKitRoomBridge source, List<String> participantIds) {
        if (source == liveKit) listeners.forEach(listener -> listener.onActiveSpeakers(participantIds));
    }

    @Override
    public void onMicrophoneChanged(LiveKitRoomBridge source, boolean enabled, String error) {
        if (source != liveKit) return;
        microphoneEnabled = enabled;
        if (error != null) notifyError(error);
        listeners.forEach(listener -> listener.onMicrophoneChanged(enabled));
        WatchPartyService.update(context);
    }

    private void notifySession() { listeners.forEach(listener -> listener.onSessionChanged(getSnapshot())); }

    private void startSessionService() {
        ContextCompat.startForegroundService(context, new Intent(context, WatchPartyService.class));
    }

    private void acceptPlaybackEnvelope(WatchPartyModels.Envelope envelope, boolean notifyRemote) {
        if (envelope == null || session == null || envelope.sequence <= lastPlaybackSequence) return;
        lastPlaybackSequence = envelope.sequence;
        WatchPartyModels.PlaybackState state = App.gson().fromJson(App.gson().toJsonTree(envelope.payload), WatchPartyModels.PlaybackState.class).normalize();
        session.snapshot.room.playback = state;
        session.snapshot.room.controllerId = envelope.senderId;
        session.snapshot.room.sequence = envelope.sequence;
        session.snapshot.room.mediaEpoch = envelope.mediaEpoch;
        if (notifyRemote && !session.participantId.equals(envelope.senderId)) listeners.forEach(listener -> listener.onPlayback(state, envelope.type));
        listeners.forEach(Listener::onControllerChanged);
    }
    private void notifyError(String message) { if (message == null || message.isEmpty()) return; Notify.show(message); listeners.forEach(listener -> listener.onPartyError(message)); }

    public List<WatchPartyModels.Participant> participants() {
        return session == null ? List.of() : new ArrayList<>(session.snapshot.participants);
    }

    private void enforceMicrophonePermission() {
        if (!microphoneEnabled || session == null || liveKit == null) return;
        for (WatchPartyModels.Participant participant : session.snapshot.participants) {
            if (participant.id.equals(session.participantId) && participant.micBlocked) {
                liveKit.setMicrophoneEnabled(false);
                return;
            }
        }
    }
}
