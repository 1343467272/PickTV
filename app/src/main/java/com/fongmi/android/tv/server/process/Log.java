package com.fongmi.android.tv.server.process;

import static fi.iki.elonen.NanoHTTPD.newFixedLengthResponse;

import com.fongmi.android.tv.player.PlaybackLog;
import com.fongmi.android.tv.server.impl.Process;

import java.util.Map;

import fi.iki.elonen.NanoHTTPD.IHTTPSession;
import fi.iki.elonen.NanoHTTPD.Response;

/**
 * Serves the playback log to the LAN page, so a report can be pulled from a phone that cannot
 * conveniently open a file manager.
 *
 * <p>Only the sanitised report is exposed: no headers, no query strings. That is also why the
 * endpoint needs no token — everything in it is already fit to share.</p>
 */
public class Log implements Process {

    @Override
    public boolean isRequest(IHTTPSession session, String url) {
        return url.startsWith("/log");
    }

    @Override
    public Response doResponse(IHTTPSession session, String url, Map<String, String> files) {
        Response response = newFixedLengthResponse(Response.Status.OK, "text/plain; charset=utf-8", PlaybackLog.dump());
        response.addHeader("Content-Disposition", "inline; filename=\"playback-log.txt\"");
        return response;
    }
}
