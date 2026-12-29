package com.fongmi.android.tv.player;

import android.text.TextUtils;
import android.util.Log;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.setting.Setting;
import com.fongmi.android.tv.setting.WindowsFetchSetting;
import com.github.catvod.net.OkHttp;
import com.github.catvod.utils.Util;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.json.JSONObject;

import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * Talks to the Windows transcode service: creates one session per episode and returns the local
 * HLS playlist to play instead of the direct source URL.
 *
 * <p>The client keeps at most one playing session alive: every successful create retires the sessions
 * of earlier attempts, so a reload, a duplicate push or two players racing on the network cannot
 * leave a second encoder running on the host. Sessions left behind by a killed process are still
 * reclaimed by the service's own idle timeout.</p>
 *
 * <p>It can also create one <em>waiting</em> session for the next episode ({@link #preload}). That
 * session is asked for under its own client id, so the host keeps it beside the playing one; when the
 * user advances, {@link #open} adopts it instead of asking the host to start over. A waiting session
 * is touched periodically because the host reaps a session nobody has fetched media from.</p>
 *
 * <p>{@link #open} is synchronous and must run off the main thread; it reports a failure as
 * {@link Outcome#FAILED} so the caller can fall back to playing the source directly.
 * {@link #preload} returns immediately and does its work on a background thread, and closing a
 * session runs in the background too, so it is safe to call from {@code onDestroy}.</p>
 */
public final class WindowsFetchClient {

    /** What one attempt to get a stream from the host produced. */
    public enum Outcome {
        /** The host is transcoding this source: play {@link FetchResult#playlist}. */
        PLAY,
        /** A newer attempt took this playback over; it starts playback itself, so stay quiet. */
        SUPERSEDED,
        /** The host could not be reached, refused, or answered with something unusable. */
        FAILED,
    }

    /** Result of one attempt, including whether it is even worth telling the user about. */
    public static final class FetchResult {

        public final Outcome outcome;
        public final String playlist;
        /** Real length of the source in milliseconds, 0 while the host has not reported it yet. */
        public final long durationMs;

        private FetchResult(Outcome outcome, String playlist, long durationMs) {
            this.outcome = outcome;
            this.playlist = playlist;
            this.durationMs = durationMs;
        }

        static FetchResult play(String playlist, long durationMs) {
            return new FetchResult(Outcome.PLAY, playlist, durationMs);
        }

        static FetchResult superseded() {
            return new FetchResult(Outcome.SUPERSEDED, null, 0);
        }

        static FetchResult failed() {
            return new FetchResult(Outcome.FAILED, null, 0);
        }
    }

    private static final String TAG = "WindowsFetch";
    private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");
    private static final long TIMEOUT_MS = TimeUnit.SECONDS.toMillis(20);

    /** Session bookkeeping: keeps at most one session alive across restarts and races. */
    private static final WindowsFetchSessions sessions = new WindowsFetchSessions(WindowsFetchClient::delete);

    /** Daemon thread for stopping sessions; see {@link #delete(String)}. */
    private static final ExecutorService retire = Executors.newSingleThreadExecutor(daemon("windows-fetch-retire"));

    /** The waiting next-episode session; at most one, so a paused player cannot stack encoders. */
    private static final WindowsPreloads preloads = new WindowsPreloads();

    /** Serialises preload creation, which blocks on the host for a couple of seconds. */
    private static final ExecutorService preloadExecutor = Executors.newSingleThreadExecutor(daemon("windows-fetch-preload"));

    /** Keeps the waiting preload from being reaped by the host's idle timeout. */
    private static final ScheduledExecutorService heartbeat = Executors.newSingleThreadScheduledExecutor(daemon("windows-fetch-heartbeat"));

    private static final AtomicReference<ScheduledFuture<?>> heartbeatTask = new AtomicReference<>();

    /** Bumped on every preload request or cancellation, so a late reply cannot install a stale session. */
    private static final AtomicInteger preloadGeneration = new AtomicInteger();

    /** Episode id of the preload being created or waiting, or ""; lets {@link #open} spot a duplicate. */
    private static volatile String preloadTarget = "";

    /** Episode id the next {@link #open} should try to adopt a preload for; see {@link #setExpectedEpisode}. */
    private static volatile String expectedEpisode = "";

    /** How often a waiting preload is touched; the host reaps it after 90 seconds without a fetch. */
    private static final long HEARTBEAT_INTERVAL_MS = TimeUnit.SECONDS.toMillis(40);

    private static ThreadFactory daemon(String name) {
        return runnable -> {
            Thread thread = new Thread(runnable, name);
            thread.setDaemon(true);
            return thread;
        };
    }

    private WindowsFetchClient() {
    }

    /**
     * Tells {@link #open} which episode the next playback belongs to, so a session pre-created by
     * {@link #preload} can be adopted even though the signed source URL differs between resolutions.
     *
     * <p>Set from the screen that selects the episode ({@code PreloadCache.key(...)}); {@link #open}
     * consumes it and clears it, so a later retry or seek starts from a fresh session.</p>
     */
    public static void setExpectedEpisode(String episode) {
        expectedEpisode = episode == null ? "" : episode;
    }

    /**
     * Asks the host to start transcoding {@code url}, adopting a session {@link #preload} made ahead
     * of time when one is waiting for the episode {@link #setExpectedEpisode} named.
     *
     * <p>{@link Outcome#SUPERSEDED} is not a failure: the app often prepares the same episode twice
     * (the stream is re-resolved, or two players race), and reporting that as a failure used to show
     * "fetch failed, fell back to a direct connection" while the newer attempt was playing through
     * the host perfectly well.</p>
     */
    public static FetchResult open(String url, Map<String, String> headers, double startSeconds) {
        String base = WindowsFetchSetting.baseUrl();
        if (base.isEmpty() || TextUtils.isEmpty(url)) return FetchResult.failed();

        String episode = expectedEpisode;
        expectedEpisode = "";
        WindowsPreloads.Entry waiting = episode.isEmpty() ? null : preloads.remove(episode);
        if (waiting != null) {
            preloadTarget = "";
            stopHeartbeat();
            if (WindowsPreloads.adoptable(waiting, WindowsFetchSetting.getEffectiveProfile(), startSeconds, System.currentTimeMillis())) {
                long attempt = sessions.nextAttempt();
                closeCurrent();
                sessions.establish(waiting.id, attempt);
                Log.i(TAG, "adopted preloaded session " + waiting.id + " for " + sourceHostForLog(url));
                return FetchResult.play(waiting.playlist, waiting.durationMs);
            }
            // The preload is for this episode but not this position (a resume, say) or another profile,
            // so it cannot serve; close it instead of leaving a third session behind.
            Log.i(TAG, "discarding preload " + waiting.id + " start=" + startSeconds + " profile=" + WindowsFetchSetting.getEffectiveProfile());
            delete(waiting.id);
        } else if (!episode.isEmpty() && episode.equals(preloadTarget)) {
            // A preload for this episode is still being created; stop it so it cannot install a second
            // session after this one takes over. An anonymous open (a seek, a retry) leaves a preload
            // for a *different* episode alone, so seeking does not throw the next episode away.
            cancelPreload();
        }

        long attempt = sessions.nextAttempt();
        // Free the host's encoder slot before asking for another session; the host only allows a
        // couple of concurrent sessions, so a leftover one can make this create fail.
        closeCurrent();
        Session created = request(url, headers, startSeconds, WindowsFetchSetting.getClientId());
        if (created == null) return FetchResult.failed();
        if (!sessions.establish(created.id, attempt)) {
            // Log.w, not Log.i: R8 keeps warnings but strips info, and this branch used to
            // be invisible exactly when it mattered.
            Log.w(TAG, "session " + created.id + " superseded by a newer attempt");
            return FetchResult.superseded();
        }
        return FetchResult.play(created.playlist, created.durationMs);
    }

    /**
     * Creates, on a background thread, a session for the next episode so advancing to it can adopt a
     * stream the host has already started producing.
     *
     * <p>Only the caller decides when this is worthwhile (「仅转码」, so the host is not running the
     * GPU shaders); an empty URL or no host makes it a no-op. The request uses its own client id so it
     * does not replace the playing session, and the previous waiting session is closed first so the
     * host's free slot is available.</p>
     *
     * @param episode identity of the episode, matching {@link #setExpectedEpisode}
     */
    public static void preload(String episode, String url, Map<String, String> headers) {
        String base = WindowsFetchSetting.baseUrl();
        if (base.isEmpty() || TextUtils.isEmpty(episode) || TextUtils.isEmpty(url)) return;
        WindowsPreloads.Entry installed = preloads.current();
        if ((installed != null && installed.key.equals(episode)) || episode.equals(preloadTarget)) {
            Log.i(TAG, "preload skip: already waiting for " + sourceHostForLog(url));
            return;
        }
        final int generation = preloadGeneration.incrementAndGet();
        final String target = reachableFromHost(url);
        final String profile = WindowsFetchSetting.getEffectiveProfile();
        final String client = WindowsFetchSetting.getClientId() + "-preload-" + generation;
        final Map<String, String> requestHeaders = withUserAgent(headers);
        preloadTarget = episode;
        stopHeartbeat();
        preloadExecutor.execute(() -> {
            if (generation != preloadGeneration.get()) return;
            // Free the slot of an older waiting preload synchronously: the host refuses a create when
            // both of its sessions are taken, and an asynchronous delete could still be in flight.
            WindowsPreloads.Entry stale = preloads.remove();
            if (stale != null) deleteNow(stale.id);
            if (generation != preloadGeneration.get()) return;
            Session created = request(target, requestHeaders, 0, client);
            if (created == null) {
                Log.w(TAG, "preload failed for " + sourceHostForLog(target));
                if (generation == preloadGeneration.get()) preloadTarget = "";
                return;
            }
            if (generation != preloadGeneration.get()) {
                deleteNow(created.id);
                return;
            }
            preloads.put(new WindowsPreloads.Entry(episode, profile, created.id, created.playlist, created.durationMs, System.currentTimeMillis()));
            startHeartbeat(generation);
            Log.i(TAG, "preloaded session " + created.id + " for " + sourceHostForLog(target));
        });
    }

    /** Drops the waiting preload, if any, and closes its session on the host. */
    public static void cancelPreload() {
        preloadGeneration.incrementAndGet();
        preloadTarget = "";
        expectedEpisode = "";
        stopHeartbeat();
        WindowsPreloads.Entry entry = preloads.remove();
        if (entry != null) delete(entry.id);
    }

    /** Stops the playing session this client owns (playback ended, episode switched, retry). */
    public static void closeCurrent() {
        sessions.closeAll();
    }

    /** Stops every session this client owns: the playing one and a waiting preload. */
    public static void closeAll() {
        cancelPreload();
        closeCurrent();
    }

    /**
     * Touches the waiting preload regularly.
     *
     * <p>The host reaps a session nobody has fetched media from for 90 seconds, so a preload created
     * well before the user advances would be gone unless the client keeps refetching its playlist.
     * The heartbeat also gives up after {@link WindowsPreloads#MAX_AGE_MS}, so a player left paused
     * cannot pin a host encoder forever.</p>
     */
    private static void startHeartbeat(int generation) {
        stopHeartbeat();
        final long deadline = System.currentTimeMillis() + WindowsPreloads.MAX_AGE_MS;
        heartbeatTask.set(heartbeat.scheduleAtFixedRate(() -> {
            if (generation != preloadGeneration.get()) {
                stopHeartbeat();
                return;
            }
            WindowsPreloads.Entry entry = preloads.current();
            if (entry == null) {
                stopHeartbeat();
                return;
            }
            if (System.currentTimeMillis() > deadline) {
                Log.i(TAG, "preload expired; closing " + entry.id);
                cancelPreload();
                return;
            }
            touch(entry);
        }, HEARTBEAT_INTERVAL_MS, HEARTBEAT_INTERVAL_MS, TimeUnit.MILLISECONDS));
    }

    private static void stopHeartbeat() {
        ScheduledFuture<?> task = heartbeatTask.getAndSet(null);
        if (task != null) task.cancel(false);
    }

    /** One keepalive fetch of the preload's playlist; it is also how a dead session is noticed. */
    private static void touch(WindowsPreloads.Entry entry) {
        try {
            OkHttpClient client = OkHttp.client(TIMEOUT_MS);
            Request request = new Request.Builder().url(entry.playlist).get().build();
            try (Response response = client.newCall(request).execute()) {
                if (response.code() == 404 && preloads.remove(entry.key) != null) {
                    Log.i(TAG, "preload session " + entry.id + " is gone");
                    stopHeartbeat();
                }
            }
        } catch (Throwable e) {
            // A failed touch only risks the host reaping the session; the next tick tries again.
        }
    }

    /** Host and port of a source, for logs only: a full address can carry tokens. */
    private static String sourceHostForLog(String url) {
        try {
            HttpUrl parsed = HttpUrl.parse(url);
            return parsed == null ? "?" : parsed.host() + ":" + parsed.port();
        } catch (Throwable e) {
            return "?";
        }
    }

    /** Best-effort DELETE, off the caller's thread so playback teardown never waits on the network. */
    private static void delete(String id) {
        retire.execute(() -> deleteNow(id));
    }

    /**
     * The DELETE itself.
     *
     * <p>Called directly by a preload that replaces another waiting session, because that path has to
     * be sure the host's slot is free before it sends the create (an asynchronous delete could still
     * be in flight and make the host answer "too many sessions").</p>
     */
    private static void deleteNow(String id) {
        String base = WindowsFetchSetting.baseUrl();
        if (base.isEmpty()) {
            Log.w(TAG, "cannot close session " + id + ": no host configured");
            return;
        }
        try {
            OkHttpClient client = OkHttp.client(TIMEOUT_MS);
            Request request = new Request.Builder().url(base + "/v1/sessions/" + id).delete().build();
            try (Response response = client.newCall(request).execute()) {
                if (response.isSuccessful()) {
                    Log.i(TAG, "closed session " + id);
                } else {
                    Log.w(TAG, "closing session " + id + " returned HTTP " + response.code());
                }
            }
        } catch (Throwable e) {
            Log.w(TAG, "close session error: " + e.getMessage());
        }
    }

    /** POSTs one create request; returns {@code null} on any failure. Runs off the main thread. */
    private static Session request(String url, Map<String, String> headers, double startSeconds, String clientId) {
        String base = WindowsFetchSetting.baseUrl();
        if (base.isEmpty() || TextUtils.isEmpty(url)) return null;
        try {
            Map<String, Object> body = new HashMap<>();
            body.put("url", reachableFromHost(url));
            body.put("profile", WindowsFetchSetting.getEffectiveProfile());
            body.put("client", clientId);
            if (startSeconds > 0) body.put("startSeconds", startSeconds);
            String headerBlock = headerBlock(withUserAgent(headers));
            if (!headerBlock.isEmpty()) body.put("headers", headerBlock);

            OkHttpClient client = OkHttp.client(TIMEOUT_MS);
            Request request = new Request.Builder()
                    .url(base + "/v1/sessions")
                    .post(RequestBody.create(App.gson().toJson(body), JSON))
                    .build();
            try (Response response = client.newCall(request).execute()) {
                if (!response.isSuccessful() || response.body() == null) {
                    Log.w(TAG, "create session failed: HTTP " + response.code());
                    return null;
                }
                return parse(response.body().string());
            }
        } catch (Throwable e) {
            Log.w(TAG, "create session error: " + e.getMessage());
            return null;
        }
    }

    /**
     * Rewrites a loopback source host to the phone's LAN address.
     *
     * <p>Many sources resolve to the app's own proxy on {@code 127.0.0.1:<port>} (spiders that need
     * custom headers or that decrypt the stream hand back such an address). The Windows host cannot
     * follow a loopback address — it would look for the proxy on itself — so the host is replaced
     * with the phone's LAN address, which the proxy accepts (the same address the remote-control
     * page uses). Anything that is not a loopback address is passed through untouched.</p>
     */
    private static String reachableFromHost(String url) {
        return reachableFromHost(url, Util.getIp());
    }

    /** Testable core of {@link #reachableFromHost(String)}: the LAN address is passed in. */
    static String reachableFromHost(String url, String lanAddress) {
        if (lanAddress == null || lanAddress.isEmpty()) return url;
        HttpUrl parsed = HttpUrl.parse(url);
        if (parsed == null || !isLoopbackHost(parsed.host())) return url;
        return parsed.newBuilder().host(lanAddress).build().toString();
    }

    private static boolean isLoopbackHost(String host) {
        return "localhost".equalsIgnoreCase(host) || host.startsWith("127.") || "::1".equals(host) || "[::1]".equals(host);
    }

    /**
     * Reads {@code {id, playlist}} out of a create response.
     *
     * <p>Deliberately hand-parsed rather than deserialised: R8 is free to make a small model class
     * abstract or to drop its constructor, and Gson then throws "Abstract classes can't be
     * instantiated" at runtime — in a release build that turned every successful create into a
     * client-side failure ("Windows 取流失败，已回退直连") while the host was transcoding happily.</p>
     *
     * @return the session, or {@code null} when the response does not carry one
     */
    private static Session parse(String body) {
        try {
            JSONObject json = new JSONObject(body);
            String id = json.optString("id", "");
            String playlist = json.optString("playlist", "");
            if (id.isEmpty() || playlist.isEmpty()) {
                Log.w(TAG, "create session returned no playlist: " + body);
                return null;
            }
            return new Session(id, playlist, json.optLong("durationMs", 0));
        } catch (Throwable e) {
            Log.w(TAG, "create session response not understood: " + e.getMessage());
            return null;
        }
    }

    /**
     * Adds the User-Agent the app's own playback would send.
     *
     * <p>The player always sends one — {@code PlaySpec.checkUa} fills it in just before playback
     * starts, which is after this request is built — and providers do check it: one source answered
     * the host with 403 for every segment while playing on the phone. Only a missing agent is filled
     * in, so a site that names its own keeps it.</p>
     */
    private static Map<String, String> withUserAgent(Map<String, String> headers) {
        Map<String, String> merged = headers == null ? new HashMap<>() : new HashMap<>(headers);
        for (String key : merged.keySet()) if (key != null && key.equalsIgnoreCase("User-Agent")) return merged;
        String ua = Setting.getUa();
        merged.put("User-Agent", TextUtils.isEmpty(ua) ? PlayerHelper.getDefaultUa() : ua);
        return merged;
    }

    private static String headerBlock(Map<String, String> headers) {
        if (headers == null || headers.isEmpty()) return "";
        StringBuilder builder = new StringBuilder();
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (TextUtils.isEmpty(entry.getKey()) || TextUtils.isEmpty(entry.getValue())) continue;
            builder.append(entry.getKey()).append(": ").append(entry.getValue()).append("\r\n");
        }
        return builder.toString();
    }

    /** Asks the host for the real length of the session's source, retrying while ffprobe runs.
     *
     * <p>The host probes in parallel with the transcode, so the answer usually arrives a second or
     * two after playback starts. Returns 0 when the host cannot tell, in which case callers fall
     * back to the duration the growing playlist reports.</p>
     */
    public static long fetchDurationMs() {
        String id = sessions.newest();
        String base = WindowsFetchSetting.baseUrl();
        if (id == null || base.isEmpty()) return 0;
        for (int attempt = 0; attempt < 8; attempt++) {
            long ms = requestDurationMs(base, id);
            if (ms > 0) return ms;
            try {
                Thread.sleep(400);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return 0;
            }
        }
        return 0;
    }

    private static long requestDurationMs(String base, String id) {
        try {
            OkHttpClient client = OkHttp.client(TIMEOUT_MS);
            Request request = new Request.Builder().url(base + "/v1/sessions/" + id).build();
            try (Response response = client.newCall(request).execute()) {
                if (!response.isSuccessful() || response.body() == null) return 0;
                return new JSONObject(response.body().string()).optLong("durationMs", 0);
            }
        } catch (Throwable e) {
            Log.w(TAG, "duration fetch failed: " + e.getMessage());
            return 0;
        }
    }

    private static final class Session {

        final String id;
        final String playlist;
        final long durationMs;

        Session(String id, String playlist, long durationMs) {
            this.id = id;
            this.playlist = playlist;
            this.durationMs = durationMs;
        }
    }
}
