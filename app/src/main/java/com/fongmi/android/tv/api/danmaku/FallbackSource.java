package com.fongmi.android.tv.api.danmaku;

import java.util.List;

/**
 * Pure-Java port of the {@code fallback_server} branch in {@code uosc_danmaku/apis/dandanplay.lua}
 * ({@code get_danmaku_fallback} + {@code resolver_request_url} with mode {@code fallback}).
 *
 * <p>These community nodes answer {@code /?ac=dm&url=<playback url>} and mainly cover
 * B站/爱腾优 non-anime danmaku. They are tried in order, and the first one that yields data wins.
 */
public final class FallbackSource {

    static final String USER_AGENT = "mpv_danmaku/1.0";
    static final int CONNECT_TIMEOUT_MS = 4000;
    static final int READ_TIMEOUT_MS = 12000;

    private FallbackSource() {
    }

    public static DanmakuParser.Result fetch(DanmakuHttp http, String server, String query) throws Exception {
        DanmakuHttp.Response response = http.execute(call(server, query));
        if (response == null || !response.isSuccessful()) return new DanmakuParser.Result(new java.util.ArrayList<>(), "empty");
        return DanmakuParser.normalize(response.text());
    }

    /** The request for one fallback node; exposed so the "all sources" search can fan out. */
    public static DanmakuHttp.Call call(String server, String query) {
        String url = DanmakuServerPolicy.fallbackUrl(server, DanmakuRequests.urlEncode(query));
        return DanmakuHttp.Call.get(url)
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT)
                .timeouts(CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
    }

    /** Ordered fallback nodes, skipping the node that already failed. */
    public static List<String> servers(String rawFallbackOption, String skipServer) {
        return DanmakuServerPolicy.fallbackServers(rawFallbackOption, skipServer);
    }
}
