package com.fongmi.android.tv.player;

import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Build;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.Tracks;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.utils.ResUtil;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Reads what the current audio source really is, and what the current output route can carry.
 *
 * <p>The source side is exact: media3 exposes the decoder input {@link Format}, so the codec,
 * sample rate, channel count and bitrate are the real values. The bit depth is only known when the
 * container declares a PCM encoding - lossy codecs never do, and media3 does not publish the
 * decoder's output format.</p>
 *
 * <p>The output side can only ever be an upper bound. Android's public API exposes the audio port
 * capabilities of the connected sink ({@link AudioDeviceInfo#getSampleRates()} and friends) plus
 * the system mix rate, but never the active Bluetooth codec: {@code BluetoothA2dp#getCodecStatus}
 * is a system API gated by {@code BLUETOOTH_PRIVILEGED}. So LHDC 5.0 / LDAC can be inferred from a
 * &gt;= 96 kHz link, never confirmed - and the text below says exactly that.</p>
 */
public final class AudioProbe {

    private static final int GRADE_UNKNOWN = 0;
    private static final int GRADE_COMPRESSED = 1;
    private static final int GRADE_LOSSLESS = 2;
    private static final int GRADE_HI_RES = 3;

    /** Hi-Res is conventionally 96 kHz+ or 24 bit+, either of which needs a high-bitrate codec. */
    private static final int HI_RES_RATE = 96000;

    private AudioProbe() {
    }

    /**
     * Two or three lines describing the source and the output route, or an empty string when the
     * player has no audio track to describe yet.
     */
    public static String describe(Tracks tracks) {
        Format format = selected(tracks);
        if (format == null) return "";
        int grade = grade(format);
        Route route = route();
        StringBuilder text = new StringBuilder();
        text.append(ResUtil.getString(R.string.audio_info_source, codec(format), detail(format), gradeLabel(grade)));
        text.append('\n').append(ResUtil.getString(R.string.audio_info_output, route.name(), route.detail()));
        String note = note(grade, route);
        if (!note.isEmpty()) text.append('\n').append(note);
        return text.toString();
    }

    /** True when the source is lossless and Hi-Res, i.e. the only case where a high-bitrate link pays off. */
    public static boolean isHighResolution(Tracks tracks) {
        Format format = selected(tracks);
        return format != null && grade(format) == GRADE_HI_RES;
    }

    private static Format selected(Tracks tracks) {
        if (tracks == null) return null;
        for (Tracks.Group group : tracks.getGroups()) {
            if (group.getType() != C.TRACK_TYPE_AUDIO) continue;
            for (int i = 0; i < group.length; i++) if (group.isTrackSelected(i)) return group.getTrackFormat(i);
        }
        // Right after a rebuild the selection is not resolved yet; fall back to the first group the
        // renderer supports so the dialog still has something to report.
        for (Tracks.Group group : tracks.getGroups()) {
            if (group.getType() != C.TRACK_TYPE_AUDIO || !group.isSupported()) continue;
            return group.getTrackFormat(0);
        }
        return null;
    }

    private static String codec(Format format) {
        String mime = format.sampleMimeType;
        if (mime == null) return format.codecs != null ? format.codecs : ResUtil.getString(R.string.audio_info_grade_unknown);
        if (MimeTypes.AUDIO_AAC.equals(mime)) return "AAC";
        if (MimeTypes.AUDIO_AC3.equals(mime)) return "AC-3";
        if (MimeTypes.AUDIO_E_AC3.equals(mime)) return "E-AC-3";
        if (MimeTypes.AUDIO_E_AC3_JOC.equals(mime)) return "E-AC-3 JOC";
        if (MimeTypes.AUDIO_AC4.equals(mime)) return "AC-4";
        if (MimeTypes.AUDIO_TRUEHD.equals(mime)) return "TrueHD";
        if (MimeTypes.AUDIO_DTS.equals(mime)) return "DTS";
        if (MimeTypes.AUDIO_DTS_HD.equals(mime)) return "DTS-HD";
        if (MimeTypes.AUDIO_DTS_EXPRESS.equals(mime)) return "DTS Express";
        if (MimeTypes.AUDIO_FLAC.equals(mime)) return "FLAC";
        if (MimeTypes.AUDIO_ALAC.equals(mime)) return "ALAC";
        if (MimeTypes.AUDIO_OPUS.equals(mime)) return "Opus";
        if (MimeTypes.AUDIO_VORBIS.equals(mime)) return "Vorbis";
        if (MimeTypes.AUDIO_MPEG.equals(mime)) return "MP3";
        if (MimeTypes.AUDIO_RAW.equals(mime)) return "PCM";
        if (MimeTypes.AUDIO_AMR_NB.equals(mime)) return "AMR-NB";
        if (MimeTypes.AUDIO_AMR_WB.equals(mime)) return "AMR-WB";
        int slash = mime.indexOf('/');
        return slash >= 0 && slash < mime.length() - 1 ? mime.substring(slash + 1) : mime;
    }

    /** "96 kHz · 24 bit · 2 ch · 1411 kbps", skipping whatever the container did not declare. */
    private static String detail(Format format) {
        List<String> parts = new ArrayList<>();
        if (format.sampleRate > 0) parts.add(rate(format.sampleRate));
        int depth = depth(format);
        if (depth > 0) parts.add(depth + " bit");
        if (format.channelCount > 0) parts.add(format.channelCount + " ch");
        if (format.averageBitrate > 0) parts.add(format.averageBitrate / 1000 + " kbps");
        return String.join(" · ", parts);
    }

    private static int depth(Format format) {
        if (format.pcmEncoding == C.ENCODING_INVALID) return 0;
        return switch (format.pcmEncoding) {
            case C.ENCODING_PCM_8BIT -> 8;
            case C.ENCODING_PCM_16BIT -> 16;
            case C.ENCODING_PCM_24BIT -> 24;
            case C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 32;
            default -> 0;
        };
    }

    private static int grade(Format format) {
        String mime = format.sampleMimeType;
        if (mime == null) return GRADE_UNKNOWN;
        if (!isLossless(mime)) return GRADE_COMPRESSED;
        boolean hiRes = format.sampleRate >= HI_RES_RATE || format.sampleRate >= 88200 || depth(format) >= 24;
        return hiRes ? GRADE_HI_RES : GRADE_LOSSLESS;
    }

    private static boolean isLossless(String mime) {
        return MimeTypes.AUDIO_FLAC.equals(mime) || MimeTypes.AUDIO_ALAC.equals(mime) || MimeTypes.AUDIO_RAW.equals(mime)
                || MimeTypes.AUDIO_TRUEHD.equals(mime) || MimeTypes.AUDIO_DTS_HD.equals(mime);
    }

    private static String gradeLabel(int grade) {
        return switch (grade) {
            case GRADE_HI_RES -> ResUtil.getString(R.string.audio_info_grade_hi_res);
            case GRADE_LOSSLESS -> ResUtil.getString(R.string.audio_info_grade_lossless);
            case GRADE_COMPRESSED -> ResUtil.getString(R.string.audio_info_grade_compressed);
            default -> ResUtil.getString(R.string.audio_info_grade_unknown);
        };
    }

    /**
     * The honest verdict: a lossy source gains nothing from a better codec, and a lossless source
     * can only benefit when the link itself is wide enough.
     */
    private static String note(int grade, Route route) {
        if (grade == GRADE_COMPRESSED) return ResUtil.getString(R.string.audio_info_note_compressed);
        if (grade == GRADE_UNKNOWN || !route.bluetooth()) return "";
        if (route.ceiling() >= HI_RES_RATE || route.ceiling() >= 88200) return ResUtil.getString(R.string.audio_info_note_link_high);
        if (route.ceiling() > 0) return ResUtil.getString(R.string.audio_info_note_link_low, rate(route.ceiling()));
        return "";
    }

    private static String rate(int rate) {
        if (rate % 1000 == 0) return String.format(Locale.US, "%d kHz", rate / 1000);
        return String.format(Locale.US, "%.1f kHz", rate / 1000f);
    }

    /** Capabilities of the route media is most likely playing on. */
    private record Route(String name, String detail, boolean bluetooth, int ceiling) {
    }

    private static Route route() {
        AudioManager manager = App.get().getSystemService(AudioManager.class);
        if (manager == null) return new Route(ResUtil.getString(R.string.audio_info_output_unknown), "", false, 0);
        int mixRate = parse(manager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE));
        AudioDeviceInfo best = null;
        int bestRank = -1;
        for (AudioDeviceInfo device : manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            int rank = rank(device.getType());
            if (rank > bestRank) {
                bestRank = rank;
                best = device;
            }
        }
        if (best == null) return new Route(ResUtil.getString(R.string.audio_info_output_unknown), "", false, mixRate);
        boolean bluetooth = isBluetooth(best.getType());
        int deviceRate = max(best.getSampleRates());
        int ceiling = Math.max(deviceRate, mixRate);
        int depth = maxDepth(best.getEncodings());
        List<String> parts = new ArrayList<>();
        if (isLeAudio(best.getType())) parts.add("LE Audio");
        if (ceiling > 0) parts.add("≤ " + rate(ceiling));
        if (depth > 0) parts.add(depth + " bit");
        int channels = max(best.getChannelCounts());
        if (channels > 0) parts.add(channels + " ch");
        return new Route(best.getProductName().toString(), String.join(" · ", parts), bluetooth, ceiling);
    }

    /** Higher wins: a connected headset is what media actually comes out of. */
    private static int rank(int type) {
        if (isBluetooth(type)) return 3;
        if (type == AudioDeviceInfo.TYPE_USB_HEADSET || type == AudioDeviceInfo.TYPE_USB_DEVICE || type == AudioDeviceInfo.TYPE_USB_ACCESSORY) return 2;
        if (type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || type == AudioDeviceInfo.TYPE_WIRED_HEADSET) return 1;
        return 0;
    }

    private static boolean isBluetooth(int type) {
        if (type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) return true;
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && (type == AudioDeviceInfo.TYPE_BLE_HEADSET || type == AudioDeviceInfo.TYPE_BLE_SPEAKER);
    }

    /** LE Audio (LC3) has its own bitrate ladder; LHDC only exists on the classic A2DP path. */
    private static boolean isLeAudio(int type) {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && (type == AudioDeviceInfo.TYPE_BLE_HEADSET || type == AudioDeviceInfo.TYPE_BLE_SPEAKER);
    }

    private static int maxDepth(int[] encodings) {
        int depth = 0;
        for (int encoding : encodings) {
            int candidate = switch (encoding) {
                case C.ENCODING_PCM_8BIT -> 8;
                case C.ENCODING_PCM_16BIT -> 16;
                case C.ENCODING_PCM_24BIT -> 24;
                case C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 32;
                default -> 0;
            };
            depth = Math.max(depth, candidate);
        }
        return depth;
    }

    private static int max(int[] values) {
        int max = 0;
        for (int value : values) max = Math.max(max, value);
        return max;
    }

    private static int parse(String value) {
        try {
            return value == null ? 0 : Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
