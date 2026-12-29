package com.fongmi.android.tv.player;

import android.os.Build;
import android.os.SystemClock;

import androidx.annotation.Nullable;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.BuildConfig;
import com.fongmi.android.tv.bean.SkipSegment;
import com.fongmi.android.tv.bean.Sub;
import com.fongmi.android.tv.player.engine.PlaySpec;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Deque;
import java.util.List;
import java.util.Locale;

/**
 * Bounded, sanitised timeline of what the player did, so a user report can be diagnosed without a
 * full logcat capture.
 *
 * <p>Everything that ends up here is meant to be shareable: URLs are reduced to scheme/host/path,
 * query strings and headers (which carry tokens) are dropped, and media titles are the only
 * user-visible text. The buffer keeps the most recent {@value #CAPACITY} lines.</p>
 */
public final class PlaybackLog {

    private static final int CAPACITY = 400;
    private static final String DIR = "playback-log";

    private static final Deque<String> LINES = new ArrayDeque<>();
    private static final long START = SystemClock.elapsedRealtime();
    private static String session = "";

    private PlaybackLog() {
    }

    /** Starts a new session, keeping the previous lines for context. */
    public static synchronized void begin(String title, PlaySpec spec) {
        session = title == null ? "" : title;
        add("session", "title=" + session + " ua=" + BuildConfig.VERSION_NAME + "/" + BuildConfig.VERSION_CODE);
        if (spec == null) return;
        add("media", "url=" + sanitizeUrl(spec.getUrl()) + " format=" + spec.getFormat() + " drm=" + scheme(spec));
        List<Sub> subs = spec.getSubs();
        List<SkipSegment> skips = spec.getSkips();
        add("tracks", "subs=" + (subs == null ? 0 : subs.size()) + " danmaku=" + (spec.getDanmakus() == null ? 0 : spec.getDanmakus().size()) + " skips=" + (skips == null ? 0 : skips.size()));
    }

    public static synchronized void add(String event, @Nullable String detail) {
        long elapsed = SystemClock.elapsedRealtime() - START;
        String line = String.format(Locale.US, "%8.1fs  %-12s %s", elapsed / 1000f, event, detail == null ? "" : detail);
        LINES.addLast(line);
        while (LINES.size() > CAPACITY) LINES.removeFirst();
    }

    /** The exportable report: device header plus every retained line, oldest first. */
    public static synchronized String dump() {
        StringBuilder builder = new StringBuilder();
        builder.append("# PickTV playback log\n");
        builder.append("version: ").append(BuildConfig.VERSION_NAME).append(" (").append(BuildConfig.VERSION_CODE).append(")\n");
        builder.append("device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append(" / Android ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
        builder.append("session: ").append(session).append('\n');
        builder.append("generated: ").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date())).append("\n\n");
        for (String line : LINES) builder.append(line).append('\n');
        return builder.toString();
    }

    /** Writes the report into the cache directory and returns the file, or null when it cannot. */
    @Nullable
    public static synchronized File writeFile() {
        try {
            File dir = new File(App.get().getCacheDir(), DIR);
            if (!dir.isDirectory() && !dir.mkdirs()) return null;
            File file = new File(dir, "playback-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date()) + ".txt");
            try (OutputStreamWriter writer = new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8)) {
                writer.write(dump());
            }
            return file;
        } catch (Exception e) {
            return null;
        }
    }

    public static synchronized void clear() {
        LINES.clear();
        session = "";
    }

    /**
     * Keeps the endpoint and the media container only: query strings carry signed tokens and the
     * user info part may carry credentials.
     */
    static String sanitizeUrl(@Nullable String url) {
        if (url == null || url.isEmpty()) return "";
        try {
            int schemeEnd = url.indexOf("://");
            if (schemeEnd < 0) return url.length() > 120 ? url.substring(0, 120) + "…" : url;
            String scheme = url.substring(0, schemeEnd);
            String rest = url.substring(schemeEnd + 3);
            int at = rest.indexOf('@');
            if (at >= 0) rest = rest.substring(at + 1);
            int cut = rest.length();
            int query = rest.indexOf('?');
            if (query >= 0) cut = query;
            int fragment = rest.indexOf('#');
            if (fragment >= 0 && fragment < cut) cut = fragment;
            String clean = scheme + "://" + rest.substring(0, cut);
            return clean.length() > 160 ? clean.substring(0, 160) + "…" : clean;
        } catch (Exception e) {
            return "";
        }
    }

    private static String scheme(PlaySpec spec) {
        if (spec.getDrm() == null) return "none";
        String type = spec.getDrm().getType();
        return type.isEmpty() ? spec.getDrm().getUUID().toString() : type;
    }
}
