package com.fongmi.android.tv.player;

import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.Tracks;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.utils.ResUtil;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Reads what the current picture really is, instead of trusting the site's "1080P" label.
 *
 * <p>The source side is exact: media3 exposes the decoder input {@link Format}, so the resolution,
 * frame rate, bitrate, codec, bit depth and HDR transfer characteristics are the container's own
 * values. HDR is reported only as far as it can be proven - static metadata means HDR10, an HLG
 * transfer means HLG, and dynamic metadata (HDR10+) is not published by media3, so it is never
 * claimed.</p>
 *
 * <p>The output side compares the renderer's reported {@code VideoSize} against the source: when a
 * player or a decoder hands the display a smaller frame than the one it received, that difference is
 * exactly what a user means by "实际画质", so it is spelled out instead of hidden.</p>
 */
public final class VideoProbe {

    private VideoProbe() {
    }

    /** Two lines: what the stream carries, and what the renderer actually outputs. */
    public static String describe(Tracks tracks, int outWidth, int outHeight) {
        Format format = selected(tracks);
        if (format == null) return "";
        StringBuilder text = new StringBuilder();
        text.append(ResUtil.getString(R.string.video_info_source, detail(format)));
        text.append('\n').append(ResUtil.getString(R.string.video_info_output, output(format, outWidth, outHeight)));
        return text.toString();
    }

    /**
     * The row title: the site's own label when it has one, plus the measured height tag, so a
     * "蓝光" that is really 720p is visible at a glance.
     */
    public static String title(Format format, @Nullable String providerName) {
        String tag = quality(format);
        String name = providerName == null ? "" : providerName.trim();
        if (name.isEmpty() || isAutoName(name, format)) return tag.isEmpty() ? name : tag;
        if (tag.isEmpty() || statesHeight(name, tag)) return name;
        return name + " · " + tag;
    }

    /** True when the label already names this height ("1080p", "4K"), so the tag would repeat it. */
    private static boolean statesHeight(String name, String tag) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.contains(tag.replace("P", ""))) return true;
        return switch (tag) {
            case "2160P" -> lower.contains("4k") || lower.contains("uhd");
            case "1440P" -> lower.contains("2k");
            case "4320P" -> lower.contains("8k");
            default -> false;
        };
    }

    /** The row's second line: "3840×2160 · 23.976 fps · HEVC · 10-bit HDR10 · 15.6 Mbps". */
    public static String detail(Format format) {
        List<String> parts = new ArrayList<>();
        String size = resolution(format);
        if (!size.isEmpty()) parts.add(size);
        String fps = fps(format.frameRate);
        if (!fps.isEmpty()) parts.add(fps);
        String codec = codec(format);
        if (!codec.isEmpty()) parts.add(codec);
        String color = color(format);
        if (!color.isEmpty()) parts.add(color);
        String bitrate = bitrateText(bitrate(format));
        if (!bitrate.isEmpty()) parts.add(bitrate);
        return String.join(" · ", parts);
    }

    /**
     * Whether the container declares any bitrate at all. Single-rendition HLS and remuxed files
     * served through a cloud-drive proxy usually declare none, which is why the dialog can end up
     * with a resolution but no bitrate.
     */
    public static boolean hasBitrate(@Nullable Tracks tracks) {
        Format format = selected(tracks);
        return format != null && bitrate(format) > 0;
    }

    /**
     * The bitrate the container declares. Sources disagree on which field they fill, so all three
     * are tried before giving up: a lone {@code BANDWIDTH} in a master playlist lands in
     * {@code averageBitrate}, some extractors only set {@code bitrate}, and a peak-only stream
     * still tells the user how heavy the file is.
     */
    private static int bitrate(Format format) {
        if (format.averageBitrate > 0) return format.averageBitrate;
        if (format.bitrate > 0) return format.bitrate;
        if (format.peakBitrate > 0) return format.peakBitrate;
        return 0;
    }

    /** The measured height as a familiar tag ("2160P", "1080P", ...), or "" when unknown. */
    public static String quality(Format format) {
        int height = Math.max(format.height, 0);
        if (height >= 4000) return "4320P";
        if (height >= 2000) return "2160P";
        if (height >= 1400) return "1440P";
        if (height >= 1000) return "1080P";
        if (height >= 700) return "720P";
        if (height >= 500) return "576P";
        if (height >= 400) return "480P";
        return "";
    }

    /** The selected video track, or the first one the renderer supports while selection settles. */
    @Nullable
    private static Format selected(@Nullable Tracks tracks) {
        if (tracks == null) return null;
        for (Tracks.Group group : tracks.getGroups()) {
            if (group.getType() != C.TRACK_TYPE_VIDEO) continue;
            for (int i = 0; i < group.length; i++) if (group.isTrackSelected(i)) return group.getTrackFormat(i);
        }
        for (Tracks.Group group : tracks.getGroups()) {
            if (group.getType() != C.TRACK_TYPE_VIDEO || !group.isSupported()) continue;
            return group.getTrackFormat(0);
        }
        return null;
    }

    private static String output(Format format, int outWidth, int outHeight) {
        if (outWidth <= 0 || outHeight <= 0) return ResUtil.getString(R.string.video_info_output_unknown);
        String size = outWidth + "×" + outHeight;
        int width = format.width;
        int height = format.height;
        if (width <= 0 || height <= 0) return ResUtil.getString(R.string.video_info_native, size);
        // The renderer may report the frame already rotated, so both orientations are "native".
        boolean nativeOutput = (width == outWidth && height == outHeight) || (width == outHeight && height == outWidth);
        return ResUtil.getString(nativeOutput ? R.string.video_info_native : R.string.video_info_scaled, size);
    }

    private static String resolution(Format format) {
        return format.width > 0 && format.height > 0 ? format.width + "×" + format.height : "";
    }

    /**
     * Frame rate, keeping the film/ATSC values exact: 23.976 must not be rounded to 24, because that
     * is how a 24p stream being played at the wrong rate is spotted.
     */
    private static String fps(float rate) {
        if (rate <= 0) return "";
        if (near(rate, 23.976f)) return "23.976 fps";
        if (near(rate, 29.97f)) return "29.97 fps";
        if (near(rate, 59.94f)) return "59.94 fps";
        if (Math.abs(rate - Math.round(rate)) < 0.01f) return Math.round(rate) + " fps";
        return String.format(Locale.US, "%.2f fps", rate);
    }

    private static boolean near(float value, float target) {
        return Math.abs(value - target) < 0.01f;
    }

    private static String codec(Format format) {
        String mime = format.sampleMimeType;
        if (MimeTypes.VIDEO_DOLBY_VISION.equals(mime)) return "Dolby Vision";
        if (MimeTypes.VIDEO_H264.equals(mime)) return "H.264";
        if (MimeTypes.VIDEO_H265.equals(mime)) return "HEVC";
        if (MimeTypes.VIDEO_H266.equals(mime)) return "VVC";
        if (MimeTypes.VIDEO_AV1.equals(mime)) return "AV1";
        if (MimeTypes.VIDEO_VP9.equals(mime)) return "VP9";
        if (MimeTypes.VIDEO_VP8.equals(mime)) return "VP8";
        if (MimeTypes.VIDEO_MPEG2.equals(mime)) return "MPEG-2";
        if (MimeTypes.VIDEO_MP4V.equals(mime)) return "MPEG-4";
        if (MimeTypes.VIDEO_VC1.equals(mime)) return "VC-1";
        if (MimeTypes.VIDEO_DIVX.equals(mime)) return "DivX";
        if (format.codecs != null && !format.codecs.isEmpty()) return format.codecs;
        if (mime == null) return "";
        int slash = mime.indexOf('/');
        return slash >= 0 && slash < mime.length() - 1 ? mime.substring(slash + 1) : mime;
    }

    /**
     * Bit depth plus whatever colour information the container declares. Only provable facts are
     * printed: PQ transfer is HDR10 when static metadata accompanies it, HLG stands for itself, and
     * a wide-gamut BT.2020 stream without an HDR transfer is reported as such rather than as HDR.
     */
    private static String color(Format format) {
        List<String> tags = new ArrayList<>();
        ColorInfo info = format.colorInfo;
        if (info != null && info.isBitdepthValid() && info.lumaBitdepth > 0) tags.add(info.lumaBitdepth + "-bit");
        if (info == null) return String.join(" ", tags);
        // Dolby Vision is already named by the codec, only its bit depth is added here.
        if (MimeTypes.VIDEO_DOLBY_VISION.equals(format.sampleMimeType)) return String.join(" ", tags);
        switch (info.colorTransfer) {
            case C.COLOR_TRANSFER_ST2084 -> tags.add(info.hdrStaticInfo != null ? "HDR10" : "PQ");
            case C.COLOR_TRANSFER_HLG -> tags.add("HLG");
            default -> {
                if (info.colorSpace == C.COLOR_SPACE_BT2020) tags.add("BT.2020");
            }
        }
        return String.join(" ", tags);
    }

    /** "8.4 Mbps" / "820 kbps" for a bitrate in bits per second, or "" when unknown. */
    public static String bitrateText(int bitsPerSecond) {
        if (bitsPerSecond <= 0) return "";
        if (bitsPerSecond >= 1_000_000) return String.format(Locale.US, "%.1f Mbps", bitsPerSecond / 1_000_000f);
        return Math.max(1, bitsPerSecond / 1000) + " kbps";
    }

    /** True when the provider's name is its own "1920x1080@30" fallback and adds nothing. */
    private static boolean isAutoName(String name, Format format) {
        if (format.width <= 0 || format.height <= 0) return false;
        return name.toLowerCase(Locale.ROOT).contains(format.width + "x" + format.height);
    }
}
