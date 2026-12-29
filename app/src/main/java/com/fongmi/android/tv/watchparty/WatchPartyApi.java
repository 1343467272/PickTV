package com.fongmi.android.tv.watchparty;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.utils.Task;
import com.github.catvod.net.OkHttp;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

final class WatchPartyApi {

    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    private static final int MAX_ERROR_BODY_LENGTH = 200;

    record Result<T>(T value, String error, int status) {
        boolean isSuccess() { return error == null; }
    }

    private String baseUrl() {
        return WatchPartySetting.getServer();
    }

    void create(String roomCode, WatchPartyModels.MediaDescriptor media, WatchPartyModels.PlaybackState playback, WatchPartyModels.SourceBundle sourceBundle, Consumer<Result<WatchPartyModels.SessionResponse>> callback) {
        execute("POST", "/v1/rooms", "", createBody(roomCode, WatchPartySetting.getCreateKey(App.get()), WatchPartySetting.getNickname(),
                WatchPartySetting.getDeviceId(), media, playback, sourceBundle), WatchPartyModels.SessionResponse.class, callback);
    }

    static Map<String, Object> createBody(String roomCode, String createKey, String nickname, String deviceID, WatchPartyModels.MediaDescriptor media, WatchPartyModels.PlaybackState playback, WatchPartyModels.SourceBundle sourceBundle) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("createKey", createKey);
        body.put("nickname", nickname);
        body.put("deviceID", deviceID);
        body.put("media", media);
        if (playback != null) body.put("playback", playback);
        if (sourceBundle != null && !sourceBundle.isEmpty()) body.put("sourceBundle", sourceBundle);
        String code = WatchPartyModels.normalizeRoomCode(roomCode);
        if (!code.isEmpty()) body.put("roomCode", code);
        return body;
    }

    static Map<String, Object> createBody(String roomCode, String createKey, String nickname, String deviceID, WatchPartyModels.MediaDescriptor media, WatchPartyModels.PlaybackState playback) {
        return createBody(roomCode, createKey, nickname, deviceID, media, playback, null);
    }

    void sources(String code, String token, WatchPartyModels.SourceBundle sourceBundle, Consumer<Result<WatchPartyModels.RoomState>> callback) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("sourceBundle", sourceBundle);
        execute("PUT", "/v1/rooms/" + code + "/sources", token, body, WatchPartyModels.RoomState.class, callback);
    }

    void join(String code, Consumer<Result<WatchPartyModels.SessionResponse>> callback) {
        execute("POST", "/v1/rooms/" + code.toUpperCase() + "/join", "", Map.of("nickname", WatchPartySetting.getNickname(),
                "deviceID", WatchPartySetting.getDeviceId()), WatchPartyModels.SessionResponse.class, callback);
    }

    void snapshot(String code, String token, Consumer<Result<WatchPartyModels.Snapshot>> callback) {
        execute("GET", "/v1/rooms/" + code, token, null, WatchPartyModels.Snapshot.class, callback);
    }

    void refreshSession(String code, String token, Consumer<Result<WatchPartyModels.SessionResponse>> callback) {
        execute("POST", "/v1/rooms/" + code + "/refresh", token, Map.of(), WatchPartyModels.SessionResponse.class, callback);
    }

    void heartbeat(String code, String token) {
        execute("POST", "/v1/rooms/" + code + "/heartbeat", token, Map.of(), Void.class, ignored -> {});
    }

    void leave(String code, String token) {
        execute("POST", "/v1/rooms/" + code + "/leave", token, Map.of(), Void.class, ignored -> {});
    }

    void close(String code, String token, Consumer<Result<Void>> callback) {
        execute("DELETE", "/v1/rooms/" + code, token, null, Void.class, callback);
    }

    void playback(String code, String token, String type, WatchPartyModels.PlaybackState state, boolean snapshot, Consumer<Result<WatchPartyModels.Envelope>> callback) {
        execute("POST", "/v1/rooms/" + code + (snapshot ? "/snapshot" : "/playback"), token, Map.of("type", type, "state", state), WatchPartyModels.Envelope.class, callback);
    }

    void chat(String code, String token, String text, Consumer<Result<WatchPartyModels.ChatMessage>> callback) {
        execute("POST", "/v1/rooms/" + code + "/chat", token, Map.of("text", text), WatchPartyModels.ChatMessage.class, callback);
    }

    void controller(String code, String token, String participantId, Consumer<Result<WatchPartyModels.RoomState>> callback) {
        execute("POST", "/v1/rooms/" + code + "/controller", token, Map.of("participantId", participantId), WatchPartyModels.RoomState.class, callback);
    }

    void playbackControl(String code, String token, String participantId, boolean granted, Consumer<Result<Void>> callback) {
        execute(granted ? "PUT" : "DELETE", "/v1/rooms/" + code + "/controllers/" + participantId, token, granted ? Map.of() : null, Void.class, callback);
    }

    void requestControl(String code, String token, Consumer<Result<Void>> callback) {
        execute("POST", "/v1/rooms/" + code + "/controller/request", token, Map.of(), Void.class, callback);
    }

    void moderate(String code, String token, String participantId, String action, Consumer<Result<Void>> callback) {
        execute("POST", "/v1/rooms/" + code + "/moderation", token, Map.of("participantId", participantId, "action", action), Void.class, callback);
    }

    void serverTime(Consumer<Result<Long>> callback) {
        execute("GET", "/v1/time", "", null, WatchPartyModels.ServerTimeResponse.class, result -> callback.accept(result.isSuccess() ? new Result<>(result.value.serverTime, null, result.status) : new Result<>(null, result.error, result.status)));
    }

    private <T> void execute(String method, String path, String token, Object body, Class<T> type, Consumer<Result<T>> callback) {
        Task.execute(() -> {
            Result<T> result;
            try {
                if (baseUrl().isEmpty()) throw new IOException("请先配置共同观影服务器地址");
                Request.Builder builder = new Request.Builder().url(baseUrl() + path).header("Accept", "application/json");
                if (!token.isEmpty()) builder.header("Authorization", "Bearer " + token);
                RequestBody requestBody = body == null ? null : RequestBody.create(App.gson().toJson(body), JSON);
                android.util.Log.i("WatchParty", method + " " + baseUrl() + path + " bodyBytes=" + (requestBody == null ? 0 : requestBody.contentLength()));
                builder.method(method, requestBody);
                try (Response response = OkHttp.client(TimeUnit.SECONDS.toMillis(15)).newCall(builder.build()).execute()) {
                    String text = response.body() == null ? "" : response.body().string();
                    if (!response.isSuccessful()) result = new Result<>(null, errorMessage(text, response.code()), response.code());
                    else {
                        T value = type == Void.class || text.isEmpty() ? null : App.gson().fromJson(text, type);
                        result = new Result<>(value, null, response.code());
                    }
                }
            } catch (Exception e) {
                result = new Result<>(null, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(), 0);
                android.util.Log.w("WatchParty", method + " " + baseUrl() + path + " failed: " + result.error, e);
            }
            if (!result.isSuccess() && result.status() != 0) android.util.Log.w("WatchParty", method + " " + path + " -> HTTP " + result.status() + ": " + result.error);
            Result<T> finalResult = result;
            App.post(() -> callback.accept(finalResult));
        });
    }

    static String errorMessage(String text, int code) {
        try {
            WatchPartyModels.ApiError parsed = new com.google.gson.Gson().fromJson(text, WatchPartyModels.ApiError.class);
            if (parsed != null && parsed.error != null && parsed.error.message != null && !parsed.error.message.isBlank()) return parsed.error.message;
        } catch (Exception ignored) {
        }
        String detail = text == null ? "" : text.replaceAll("\\s+", " ").trim();
        if (detail.length() > MAX_ERROR_BODY_LENGTH) detail = detail.substring(0, MAX_ERROR_BODY_LENGTH) + "...";
        return detail.isEmpty() ? "HTTP " + code : "HTTP " + code + ": " + detail;
    }
}
