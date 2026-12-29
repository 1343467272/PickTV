package com.fongmi.android.tv.api.danmaku;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** Test transport: routes a request to a canned response by url substring and records every call. */
final class FakeDanmakuHttp implements DanmakuHttp {

    /** Concurrent because the source chain fans requests out; every call must still be recorded. */
    final List<Call> calls = new CopyOnWriteArrayList<>();
    private final List<Object[]> routes = new ArrayList<>();
    private final List<String> throwing = new ArrayList<>();

    FakeDanmakuHttp on(String urlPart, String body) {
        return on(urlPart, 200, body);
    }

    FakeDanmakuHttp on(String urlPart, int code, String body) {
        routes.add(new Object[]{urlPart, code, body, null});
        return this;
    }

    FakeDanmakuHttp on(String urlPart, int code, String body, java.util.Map<String, java.util.List<String>> headers) {
        routes.add(new Object[]{urlPart, code, body, headers});
        return this;
    }

    /** Makes matching requests fail at the transport level, like a timeout or DNS error. */
    FakeDanmakuHttp throwingOn(String urlPart) {
        throwing.add(urlPart);
        return this;
    }

    @Override
    public Response execute(Call call) throws Exception {
        calls.add(call);
        for (String urlPart : throwing) {
            if (call.url.contains(urlPart)) throw new java.io.IOException("fake transport failure: " + urlPart);
        }
        for (Object[] route : routes) {
            if (call.url.contains((String) route[0])) {
                @SuppressWarnings("unchecked")
                java.util.Map<String, java.util.List<String>> headers =
                        (java.util.Map<String, java.util.List<String>>) route[3];
                return new Response((Integer) route[1], ((String) route[2]).getBytes(StandardCharsets.UTF_8), headers);
            }
        }
        return new Response(404, new byte[0]);
    }
}
