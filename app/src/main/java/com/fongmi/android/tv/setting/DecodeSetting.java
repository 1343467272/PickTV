package com.fongmi.android.tv.setting;

import androidx.media3.common.DolbyVisionOutputPolicy;

import com.github.catvod.utils.Prefers;

/**
 * Decode related preferences: per-stream software decode preference, audio passthrough, AAC track
 * preference, tunnel mode and the Dolby Vision output policy.
 *
 * <p>The keys and defaults mirror upstream FongMi/TV's {@code DecodeSetting} so the two projects
 * stay settings-compatible, with one deliberate exception: {@link #isTunnel()} defaults to
 * {@code true} so a fresh install ships with tunnel playback on. Each read still falls back to the
 * legacy key this project used while these values lived in {@link PlayerSetting}, so existing
 * installs keep their choices.</p>
 */
public class DecodeSetting {

    public static boolean isAudioPrefer() {
        return Prefers.getBoolean("decode_audio_prefer", Prefers.getBoolean("audio_prefer"));
    }

    public static void putAudioPrefer(boolean audioPrefer) {
        Prefers.put("decode_audio_prefer", audioPrefer);
    }

    /**
     * Whether encoded audio may be handed to the output unchanged (HDMI/optical passthrough and
     * offload). When disabled the sink is pinned to the plain AudioTrack output path.
     */
    public static boolean isAudioPassThrough() {
        return Prefers.getBoolean("decode_audio_pass_through", Prefers.getBoolean("audio_pass_through", true));
    }

    public static void putAudioPassThrough(boolean audioPassThrough) {
        Prefers.put("decode_audio_pass_through", audioPassThrough);
    }

    public static boolean isVideoPrefer() {
        return Prefers.getBoolean("decode_video_prefer", Prefers.getBoolean("video_prefer"));
    }

    public static void putVideoPrefer(boolean videoPrefer) {
        Prefers.put("decode_video_prefer", videoPrefer);
    }

    public static boolean isPreferAAC() {
        return Prefers.getBoolean("decode_prefer_aac", Prefers.getBoolean("prefer_aac"));
    }

    public static void putPreferAAC(boolean preferAAC) {
        Prefers.put("decode_prefer_aac", preferAAC);
    }

    /** Defaults to on: the APK ships with tunnel playback enabled. */
    public static boolean isTunnel() {
        return Prefers.getBoolean("decode_tunnel", Prefers.getBoolean("tunnel", true));
    }

    public static void putTunnel(boolean tunnel) {
        Prefers.put("decode_tunnel", tunnel);
    }

    /**
     * Tunnel mode only works while the video is rendered into a {@code Surface}; the texture
     * renderer cannot tunnel.
     */
    public static boolean isTunnelingEnabled() {
        return isTunnel() && PlayerSetting.getRender() == PlayerSetting.RENDER_SURFACE;
    }

    /**
     * How Dolby Vision metadata should be advertised to the display. {@code ASSUME_UNSUPPORTED} is
     * the profile-7 (dual layer) fallback: the device is treated as DV incapable, so Media3 hands
     * the base layer (HEVC) to the decoder instead of failing on unsupported DV output.
     */
    public static @DolbyVisionOutputPolicy.Mode int getDolbyVisionOutputPolicy() {
        int mode = Prefers.getInt("decode_dolby_vision_output_policy", DolbyVisionOutputPolicy.AUTO);
        return mode >= DolbyVisionOutputPolicy.AUTO && mode <= DolbyVisionOutputPolicy.ASSUME_UNSUPPORTED ? mode : DolbyVisionOutputPolicy.AUTO;
    }

    public static void putDolbyVisionOutputPolicy(@DolbyVisionOutputPolicy.Mode int mode) {
        Prefers.put("decode_dolby_vision_output_policy", mode);
    }

    /**
     * Cycles {@code AUTO → ASSUME_SUPPORTED → ASSUME_UNSUPPORTED → AUTO}, tolerating an out-of-range
     * current value by restarting the cycle. Pure logic so the settings UIs (both form factors) can
     * share it and it stays unit tested.
     */
    public static @DolbyVisionOutputPolicy.Mode int cycleDolbyVisionOutputPolicy(int current) {
        int count = DolbyVisionOutputPolicy.ASSUME_UNSUPPORTED - DolbyVisionOutputPolicy.AUTO + 1;
        int offset = current - DolbyVisionOutputPolicy.AUTO;
        if (offset < 0 || offset >= count) return DolbyVisionOutputPolicy.AUTO;
        return DolbyVisionOutputPolicy.AUTO + (offset + 1) % count;
    }
}
