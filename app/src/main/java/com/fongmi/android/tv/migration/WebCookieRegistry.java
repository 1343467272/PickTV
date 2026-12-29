package com.fongmi.android.tv.migration;

import android.net.Uri;
import android.text.TextUtils;

import com.fongmi.android.tv.App;
import com.github.catvod.utils.Prefers;
import com.google.gson.reflect.TypeToken;

import java.lang.reflect.Type;
import java.util.LinkedHashSet;
import java.util.Set;

public final class WebCookieRegistry {

    public static final String PREF_KEY = "migration_cookie_domains";
    private static final Type TYPE = new TypeToken<Set<String>>() {}.getType();

    private WebCookieRegistry() {
    }

    public static synchronized void register(String url) {
        String origin = origin(url);
        if (origin.isEmpty()) return;
        Set<String> values = get();
        if (values.add(origin)) Prefers.put(PREF_KEY, App.gson().toJson(values));
    }

    public static synchronized Set<String> get() {
        try {
            Set<String> values = App.gson().fromJson(Prefers.getString(PREF_KEY), TYPE);
            return values == null ? new LinkedHashSet<>() : new LinkedHashSet<>(values);
        } catch (Exception e) {
            return new LinkedHashSet<>();
        }
    }

    static String origin(String value) {
        if (TextUtils.isEmpty(value)) return "";
        try {
            Uri uri = Uri.parse(value);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (host == null || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) return "";
            int port = uri.getPort();
            return scheme.toLowerCase() + "://" + host.toLowerCase() + (port < 0 ? "" : ":" + port);
        } catch (Exception e) {
            return "";
        }
    }
}
