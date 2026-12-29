package com.fongmi.android.tv.player.exo;

import androidx.annotation.Nullable;
import androidx.media3.common.C;

import java.util.List;
import java.util.Locale;

/**
 * Pure decision logic for multi-connection streaming (多连接加速).
 *
 * <p>Parallel byte ranges only make sense when the upstream really is one progressive file whose
 * ranges can be fetched independently. Playlists/manifests (HLS/DASH) and every small read must
 * stay on a single connection, and a server that ignores {@code Range} must fall back. All of
 * that is decided here from strings and numbers so it can be unit-tested without Android, a
 * player or a network.</p>
 */
public final class MultiConnPolicy {

    /** Nothing below this is worth splitting; the extra requests would cost more than they save. */
    public static final long MIN_PARALLEL_BYTES = 2L * 1024 * 1024;

    /** Every connection should carry at least this much, so a short file is not over-split. */
    public static final long MIN_SEGMENT_BYTES = 1024L * 1024;

    /** Manifest / playlist suffixes that must never be fetched in parallel. */
    private static final List<String> PLAYLIST_SUFFIXES = List.of(".m3u8", ".m3u", ".mpd", ".ism", ".ismc", ".f4m");

    private MultiConnPolicy() {
    }

    /**
     * Whether the media item itself is a manifest-driven (streaming) source. Such a source is
     * fetched as many small segments; parallelising those would hammer the CDN for no gain, so
     * every read of it stays on one connection.
     */
    public static boolean isStreamingSource(@Nullable String mimeType, @Nullable String url) {
        return isManifestMime(mimeType) || isPlaylistUrl(firstUrl(url));
    }

    /** Manifest MIME types as they are stored on a MediaItem / PlaySpec format. */
    public static boolean isManifestMime(@Nullable String mimeType) {
        if (mimeType == null || mimeType.isEmpty()) return false;
        String lower = mimeType.toLowerCase(Locale.ROOT);
        return lower.contains("mpegurl") || lower.contains("m3u8") || lower.contains("dash+xml") || lower.contains("ms-sstr");
    }

    /** A playlist URL (query string and fragment ignored) is never parallelised. */
    public static boolean isPlaylistUrl(@Nullable String url) {
        if (url == null || url.isEmpty()) return false;
        String path = stripQuery(url).toLowerCase(Locale.ROOT);
        for (String suffix : PLAYLIST_SUFFIXES) if (path.endsWith(suffix)) return true;
        return false;
    }

    /**
     * Per-open gate. A read that carries an explicit length is a segment, a download chunk or an
     * extractor seek window; only a whole-file read (length unset) is a parallel candidate.
     */
    public static boolean isParallelCandidate(long position, long length) {
        if (position < 0) return false;
        return length == C.LENGTH_UNSET;
    }

    /**
     * Response gate, evaluated on the byte-range probe: the server must have honoured the range
     * (206), must have told us the total size, and the answer must not itself be a manifest.
     */
    public static boolean shouldParallelize(int responseCode, long totalBytes, long position, @Nullable String contentType) {
        if (responseCode != 206) return false;
        if (totalBytes <= 0 || position >= totalBytes) return false;
        if (isManifestContentType(contentType)) return false;
        return totalBytes - position >= MIN_PARALLEL_BYTES;
    }

    /** The probe's own {@code Content-Type} may reveal a playlist that the URL did not. */
    public static boolean isManifestContentType(@Nullable String contentType) {
        if (contentType == null || contentType.isEmpty()) return false;
        String lower = contentType.toLowerCase(Locale.ROOT);
        return lower.contains("mpegurl") || lower.contains("dash+xml") || lower.contains("ms-sstr");
    }

    /**
     * Total size of the resource from a {@code Content-Range} header ({@code bytes 0-0/12345}),
     * falling back to {@code Content-Length}. Returns {@code -1} when the size is unknown.
     */
    public static long parseTotalLength(@Nullable String contentRange, @Nullable String contentLength) {
        if (contentRange != null) {
            int slash = contentRange.lastIndexOf('/');
            if (slash >= 0) return parsePositive(contentRange.substring(slash + 1));
        }
        return parsePositive(contentLength);
    }

    /**
     * How many connections to actually use: at most {@code requested}, never more than the
     * remaining bytes can keep busy, never fewer than one.
     */
    public static int planSegmentCount(long remainingBytes, int requestedConnections, long minSegmentBytes) {
        if (remainingBytes <= 0 || minSegmentBytes <= 0) return 0;
        int requested = Math.max(1, requestedConnections);
        long affordable = remainingBytes / minSegmentBytes;
        int count = (int) Math.min(requested, Math.max(1, affordable));
        return Math.max(1, Math.min(requested, count));
    }

    /** Byte offset of segment {@code index} within a window of {@code remainingBytes}, split {@code count} ways. */
    public static long segmentStart(long remainingBytes, int index, int count) {
        if (count <= 0 || index <= 0) return 0;
        long base = remainingBytes / count;
        long extra = remainingBytes % count;
        return base * index + Math.min(index, extra);
    }

    /** Byte length of segment {@code index}; the first {@code remainingBytes % count} segments are one byte longer. */
    public static long segmentLength(long remainingBytes, int index, int count) {
        if (count <= 0 || index < 0 || index >= count) return 0;
        long base = remainingBytes / count;
        return index < remainingBytes % count ? base + 1 : base;
    }

    private static long parsePositive(@Nullable String raw) {
        if (raw == null) return -1;
        String value = raw.trim();
        if (value.isEmpty() || "*".equals(value)) return -1;
        try {
            long parsed = Long.parseLong(value);
            return parsed > 0 ? parsed : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    @Nullable
    private static String firstUrl(@Nullable String url) {
        if (url == null || url.isEmpty()) return url;
        int split = url.indexOf("***");
        if (split >= 0) url = url.substring(0, split);
        int duration = url.indexOf("|||");
        if (duration >= 0) url = url.substring(0, duration);
        return url;
    }

    private static String stripQuery(String url) {
        int cut = url.length();
        int query = url.indexOf('?');
        if (query >= 0) cut = Math.min(cut, query);
        int fragment = url.indexOf('#');
        if (fragment >= 0) cut = Math.min(cut, fragment);
        return url.substring(0, cut);
    }
}
