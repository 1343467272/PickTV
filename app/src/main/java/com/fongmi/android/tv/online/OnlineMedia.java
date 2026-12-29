package com.fongmi.android.tv.online;

import androidx.annotation.Nullable;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.HttpUrl;

/**
 * Pure URL router for the external-link entry, ported from mpv-Yaozhi's
 * {@code online-media-router.lua}.
 *
 * <p>Only the home-page link dialog feeds URLs here (through the dedicated {@code online_agent}
 * site key); the ordinary spider / push playback paths never call this class, so their parsing and
 * playback behaviour is untouched.</p>
 */
public final class OnlineMedia {

    public static final String PLATFORM_YOUTUBE = "youtube";
    public static final String PLATFORM_BILIBILI = "bilibili";
    public static final String PLATFORM_DOUYIN = "douyin";
    public static final String PLATFORM_DOUYU = "douyu";
    public static final String PLATFORM_HUYA = "huya";

    public static final String KIND_YOUTUBE_VIDEO = "youtube-video";
    public static final String KIND_BILIBILI_VIDEO = "bilibili-video";
    public static final String KIND_BILIBILI_SHORT = "bilibili-short";
    public static final String KIND_BILIBILI_LIVE = "bilibili-live";
    public static final String KIND_DOUYIN_LIVE = "douyin-live";
    public static final String KIND_DOUYIN_SHARE = "douyin-share";
    public static final String KIND_DOUYU_LIVE = "douyu-live";
    public static final String KIND_HUYA_LIVE = "huya-live";

    private static final Set<String> YOUTUBE_HOSTS = Set.of(
            "youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com");
    private static final Set<String> BILIBILI_HOSTS = Set.of(
            "bilibili.com", "www.bilibili.com", "m.bilibili.com");
    private static final Set<String> DOUYU_HOSTS = Set.of(
            "douyu.com", "www.douyu.com", "m.douyu.com");
    private static final Set<String> HUYA_HOSTS = Set.of(
            "huya.com", "www.huya.com", "m.huya.com");
    private static final Set<String> HUYA_RESERVED = Set.of(
            "l", "live", "lives", "category", "g", "m", "search");

    private static final Pattern LIVE_ROOM = Pattern.compile("^/[A-Za-z0-9_-]+/?(?:.*)$");
    private static final Pattern YOUTUBE_ID = Pattern.compile("^[A-Za-z0-9_-]{11}$");
    private static final Pattern BILI_VIDEO = Pattern.compile("^/video/(?:[Bb][Vv][A-Za-z0-9]+|[Aa][Vv]\\d+)");
    private static final Pattern BILI_BANGUMI = Pattern.compile("^/bangumi/play/[eEsSmM][pSdD]\\d+", Pattern.CASE_INSENSITIVE);
    private static final Pattern DOUYU_ROOM = Pattern.compile("^/(?:topic/)?\\d+/?$");
    private static final Pattern HUYA_CHANNEL = Pattern.compile("^/([A-Za-z0-9_-]+)/?$");

    /** A recognised external link. */
    public static final class Route {

        public final String platform;
        public final String kind;
        /** {@code video} or {@code live}; live URLs are resolved lazily right before playback. */
        public final String contentType;
        /** Canonical page URL (scheme/host/path/query, fragment stripped). */
        public final String url;

        Route(String platform, String kind, String contentType, String url) {
            this.platform = platform;
            this.kind = kind;
            this.contentType = contentType;
            this.url = url;
        }

        public boolean isLive() {
            return "live".equals(contentType);
        }
    }

    private OnlineMedia() {
    }

    @Nullable
    public static Route classify(@Nullable String raw) {
        if (raw == null) return null;
        String value = raw.trim();
        // OkHttp keeps '#' in the query string, so drop the fragment before parsing.
        int hash = value.indexOf('#');
        if (hash >= 0) value = value.substring(0, hash);
        HttpUrl parsed = HttpUrl.parse(value);
        if (parsed == null) return null;
        String scheme = parsed.scheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) return null;
        if (!parsed.username().isEmpty() || !parsed.password().isEmpty()) return null;
        // mpv-Yaozhi deliberately keeps non-default ports out of the page allowlist.
        if (parsed.port() != HttpUrl.defaultPort(scheme)) return null;

        String host = parsed.host().toLowerCase(Locale.ROOT);
        while (host.endsWith(".")) host = host.substring(0, host.length() - 1);
        String path = parsed.encodedPath();
        String url = parsed.newBuilder().build().toString();

        String youtubeId = null;
        if ("youtu.be".equals(host)) {
            youtubeId = firstSegment(path);
        } else if (YOUTUBE_HOSTS.contains(host)) {
            if ("/watch".equals(path) || "/watch/".equals(path)) {
                youtubeId = parsed.queryParameter("v");
            } else {
                youtubeId = segmentAfter(path, "/shorts/");
                if (youtubeId == null) youtubeId = segmentAfter(path, "/live/");
                if (youtubeId == null) youtubeId = segmentAfter(path, "/embed/");
            }
        }
        if (youtubeId != null && YOUTUBE_ID.matcher(youtubeId).matches()) {
            return new Route(PLATFORM_YOUTUBE, KIND_YOUTUBE_VIDEO, "video", url);
        }

        if ("live.bilibili.com".equals(host) && LIVE_ROOM.matcher(path).matches()) {
            return new Route(PLATFORM_BILIBILI, KIND_BILIBILI_LIVE, "live", url);
        }
        if ("b23.tv".equals(host) && !"/".equals(path)) {
            return new Route(PLATFORM_BILIBILI, KIND_BILIBILI_SHORT, "video", url);
        }
        if (BILIBILI_HOSTS.contains(host) && (BILI_VIDEO.matcher(path).find() || BILI_BANGUMI.matcher(path).find())) {
            return new Route(PLATFORM_BILIBILI, KIND_BILIBILI_VIDEO, "video", url);
        }

        if ("live.douyin.com".equals(host) && LIVE_ROOM.matcher(path).matches()) {
            return new Route(PLATFORM_DOUYIN, KIND_DOUYIN_LIVE, "live", url);
        }
        if (("v.douyin.com".equals(host) && !"/".equals(path))
                || ("www.iesdouyin.com".equals(host) && path.startsWith("/share/live/"))) {
            return new Route(PLATFORM_DOUYIN, KIND_DOUYIN_SHARE, "live", url);
        }

        if (DOUYU_HOSTS.contains(host) && DOUYU_ROOM.matcher(path).matches()) {
            return new Route(PLATFORM_DOUYU, KIND_DOUYU_LIVE, "live", url);
        }

        if (HUYA_HOSTS.contains(host)) {
            Matcher channel = HUYA_CHANNEL.matcher(path);
            if (channel.matches() && !HUYA_RESERVED.contains(channel.group(1).toLowerCase(Locale.ROOT))) {
                return new Route(PLATFORM_HUYA, KIND_HUYA_LIVE, "live", url);
            }
        }
        return null;
    }

    public static boolean isSupported(@Nullable String url) {
        return classify(url) != null;
    }

    private static String firstSegment(String path) {
        if (path == null || path.length() < 2) return null;
        String value = path.substring(1);
        int slash = value.indexOf('/');
        return slash < 0 ? value : value.substring(0, slash);
    }

    /** Matches {@code prefix} + one segment + optional trailing slash, exactly like the Lua router. */
    private static String segmentAfter(String path, String prefix) {
        if (path == null || !path.startsWith(prefix)) return null;
        String value = path.substring(prefix.length());
        if (value.isEmpty()) return null;
        int slash = value.indexOf('/');
        if (slash >= 0 && slash != value.length() - 1) return null;
        return slash < 0 ? value : value.substring(0, slash);
    }
}
