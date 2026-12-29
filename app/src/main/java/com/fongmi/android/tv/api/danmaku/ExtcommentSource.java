package com.fongmi.android.tv.api.danmaku;

import java.util.List;

/**
 * Pure-Java port of the extcomment branch in {@code uosc_danmaku/apis/dandanplay.lua}
 * ({@code get_extcomment_server_list}, {@code resolver_request_url} with mode {@code api}).
 *
 * <p>Every configured {@code api_server} that is not the official dandanplay host exposes
 * {@code /api/v2/extcomment?url=<playback url>} and can extract danmaku for non-anime pages. Nodes
 * are tried in order; a node that answered before (resolver affinity) is probed first with a
 * shorter timeout.
 */
public final class ExtcommentSource {

    static final String USER_AGENT = "mpv_danmaku/1.0";
    static final int CONNECT_TIMEOUT_MS = 4000;
    static final int READ_TIMEOUT_MS = 12000;
    /** The affinity probe is abandoned quickly so the full chain can take over. */
    static final int PROBE_CONNECT_TIMEOUT_MS = 3000;
    static final int PROBE_READ_TIMEOUT_MS = 6000;

    private ExtcommentSource() {
    }

    public static DanmakuParser.Result fetch(DanmakuHttp http, String server, String query) throws Exception {
        return request(http, server, query, false);
    }

    /** Short-timeout attempt against the node remembered by scheduler affinity. */
    public static DanmakuParser.Result probe(DanmakuHttp http, String server, String query) throws Exception {
        return request(http, server, query, true);
    }

    private static DanmakuParser.Result request(DanmakuHttp http, String server, String query, boolean probe) throws Exception {
        DanmakuHttp.Response response = http.execute(call(server, query, probe));
        if (response == null || !response.isSuccessful()) return new DanmakuParser.Result(new java.util.ArrayList<>(), "empty");
        return DanmakuParser.normalize(response.text());
    }

    /** The request for one extcomment node; exposed so the "all sources" search can fan out. */
    public static DanmakuHttp.Call call(String server, String query, boolean probe) {
        String url = DanmakuServerPolicy.extcommentUrl(server, DanmakuRequests.urlEncode(query));
        return DanmakuHttp.Call.get(url)
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT)
                .timeouts(probe ? PROBE_CONNECT_TIMEOUT_MS : CONNECT_TIMEOUT_MS,
                        probe ? PROBE_READ_TIMEOUT_MS : READ_TIMEOUT_MS);
    }

    /** Ordered candidates from the configured api_server list, skipping dandanplay and the failed node. */
    public static List<String> servers(List<String> apiServers, String skipServer) {
        return DanmakuServerPolicy.extcommentServers(apiServers, skipServer);
    }
}
