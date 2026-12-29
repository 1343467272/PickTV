package com.fongmi.android.tv.watchparty;

import java.net.InetAddress;
import java.net.URI;
import java.util.Locale;

public final class WatchPartySourceUrls {

    public static final int MAX_LENGTH = 4096;

    private WatchPartySourceUrls() {
    }

    public static String normalize(String value) {
        String raw = value == null ? "" : value.trim();
        if (raw.isEmpty() || raw.length() > MAX_LENGTH) return "";
        try {
            URI uri = new URI(raw);
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            String host = uri.getHost();
            if (!(scheme.equals("http") || scheme.equals("https")) || host == null || host.isEmpty()) return "";
            if (uri.getUserInfo() != null || uri.getRawFragment() != null) return "";
            host = host.toLowerCase(Locale.ROOT);
            if (host.equals("localhost")) return "";
            if (isNumericHost(host)) {
                InetAddress address = InetAddress.getByName(host);
                if (address.isLoopbackAddress() || address.isAnyLocalAddress()) return "";
            }
            return raw;
        } catch (Exception ignored) {
            return "";
        }
    }

    public static WatchPartyModels.SourceBundle bundle(String vodUrl, String liveUrl) {
        WatchPartyModels.SourceBundle bundle = new WatchPartyModels.SourceBundle(normalize(vodUrl), normalize(liveUrl));
        return bundle.isEmpty() ? null : bundle;
    }

    private static boolean isNumericHost(String host) {
        if (host.indexOf(':') >= 0) return true;
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            if (c != '.' && (c < '0' || c > '9')) return false;
        }
        return true;
    }
}
