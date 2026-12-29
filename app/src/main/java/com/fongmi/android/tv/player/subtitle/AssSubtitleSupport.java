package com.fongmi.android.tv.player.subtitle;

import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;

/** Capability and format helpers shared by a future Media3 ASS renderer. */
public final class AssSubtitleSupport {
    public static final int MAX_DIMENSION = 8192;
    /** Caps RGBA/frame storage to keep native and Java allocations bounded. */
    public static final long MAX_PIXELS = 16L * 1024L * 1024L;
    public static final int MAX_SCRIPT_BYTES = 16 * 1024 * 1024;
    public static final int MAX_SAMPLE_BYTES = 1024 * 1024;
    public static final int MAX_TRACK_ID_LENGTH = 256;
    private AssSubtitleSupport() {}

    public static boolean isAss(Format format) {
        if (format == null || format.sampleMimeType == null) return false;
        return MimeTypes.TEXT_SSA.equals(format.sampleMimeType)
                || "text/x-ass".equals(format.sampleMimeType)
                || "text/x-ssa".equals(format.sampleMimeType);
    }

    public static boolean canUseNative(Format format) {
        return isAss(format) && LibassBridge.isAvailable();
    }

    public static boolean isValidDimensions(int width, int height) {
        return width > 0 && height > 0 && width <= MAX_DIMENSION && height <= MAX_DIMENSION
                && (long) width * height <= MAX_PIXELS;
    }

    public static boolean isValidTrackId(String trackId) {
        return trackId != null && !trackId.isEmpty() && trackId.length() <= MAX_TRACK_ID_LENGTH;
    }

    public static boolean isValidPayload(byte[] payload, boolean allowEmpty) {
        return payload != null && (allowEmpty || payload.length > 0) &&
                payload.length <= MAX_SCRIPT_BYTES;
    }
}
