package com.fongmi.android.tv.watchparty;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

public final class InviteCode {

    public static final String SCHEME = "picktv";
    public static final String AUTHORITY = "party";

    private InviteCode() {
    }

    public static String uri(String server, String room) {
        return new Uri.Builder().scheme(SCHEME).authority(AUTHORITY).appendQueryParameter("server", server).appendQueryParameter("room", room).build().toString();
    }

    /**
     * Parses a shared invite string. Used for both the system deep link and the
     * clipboard quick-join flow, so the parser is deliberately Android-free and
     * lenient about percent-encoding, extra path segments and trailing slashes.
     * Returns null when the text is not a complete, valid invite.
     */
    public static Invite parse(String text) {
        if (text == null) return null;
        String value = text.trim();
        if (value.isEmpty()) return null;
        int schemeEnd = value.indexOf("://");
        if (schemeEnd <= 0 || !SCHEME.equalsIgnoreCase(value.substring(0, schemeEnd))) return null;
        String rest = value.substring(schemeEnd + 3);
        int queryStart = rest.indexOf('?');
        if (queryStart < 0) return null;
        String authority = rest.substring(0, queryStart);
        int pathStart = authority.indexOf('/');
        if (pathStart >= 0) authority = authority.substring(0, pathStart);
        if (!AUTHORITY.equalsIgnoreCase(authority)) return null;
        String query = rest.substring(queryStart + 1);
        int fragmentStart = query.indexOf('#');
        if (fragmentStart >= 0) query = query.substring(0, fragmentStart);
        String server = null;
        String room = null;
        for (String pair : query.split("&")) {
            if (pair.isEmpty()) continue;
            int equals = pair.indexOf('=');
            String key = decode(equals < 0 ? pair : pair.substring(0, equals));
            String val = equals < 0 ? "" : decode(pair.substring(equals + 1));
            if ("server".equals(key)) server = val;
            else if ("room".equals(key)) room = val;
        }
        if (server == null || server.trim().isEmpty()) return null;
        if (room == null || !WatchPartyModels.isValidRoomCode(room)) return null;
        return new Invite(server.trim().replaceAll("/+$", ""), WatchPartyModels.normalizeRoomCode(room));
    }

    private static String decode(String value) {
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8.name());
        } catch (Exception e) {
            return value;
        }
    }

    public static final class Invite {
        public final String server;
        public final String room;

        Invite(String server, String room) {
            this.server = server;
            this.room = room;
        }
    }

    public static Bitmap bitmap(String text, int size) {
        try {
            BitMatrix matrix = new QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size);
            Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            for (int y = 0; y < size; y++) for (int x = 0; x < size; x++) bitmap.setPixel(x, y, matrix.get(x, y) ? Color.BLACK : Color.WHITE);
            return bitmap;
        } catch (Exception e) {
            return null;
        }
    }
}
