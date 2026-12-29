package com.fongmi.android.tv.setting;

import android.content.Intent;
import android.provider.Settings;

import com.fongmi.android.tv.App;
import com.github.catvod.utils.Prefers;

public class PlayerSetting {

    public static final int RENDER_SURFACE = 0;
    public static final int RENDER_TEXTURE = 1;

    public static int getRender() {
        return Prefers.getInt("render", RENDER_SURFACE);
    }

    public static void putRender(int render) {
        Prefers.put("render", render);
    }

    public static int getSize() {
        return Prefers.getInt("size", 2);
    }

    public static void putSize(int size) {
        Prefers.put("size", size);
    }

    public static int getScale() {
        return Prefers.getInt("scale");
    }

    public static void putScale(int scale) {
        Prefers.put("scale", scale);
    }

    public static int getBuffer() {
        return Math.min(Math.max(Prefers.getInt("buffer"), 1), 10);
    }

    public static void putBuffer(int buffer) {
        Prefers.put("buffer", buffer);
    }

    /**
     * How much media must be buffered before playback starts. Lowering it (from media3's 1000 ms)
     * shortens "result ready to first frame"; it is a separate key so it can be exposed as a
     * "fast start" option without touching the buffer-size multiplier above.
     */
    public static int getStartBufferMs() {
        return Math.min(Math.max(Prefers.getInt("player_start_buffer_ms", 500), 0), 5000);
    }

    public static void putStartBufferMs(int ms) {
        Prefers.put("player_start_buffer_ms", Math.min(Math.max(ms, 0), 5000));
    }

    /**
     * Jump over intro/recap/credits intervals the source itself reports ({@code skips} of the play
     * result). On by default; the per-series manual opening/ending marks keep working either way.
     */
    public static boolean isSkipSegmentsEnabled() {
        return Prefers.getBoolean("player_skip_segments", true);
    }

    public static void putSkipSegmentsEnabled(boolean enabled) {
        Prefers.put("player_skip_segments", enabled);
    }

    public static int getBackground() {
        return Prefers.getInt("background", 2);
    }

    public static void putBackground(int background) {
        Prefers.put("background", background);
    }

    public static boolean isBackgroundOff() {
        return getBackground() == 0;
    }

    public static boolean isBackgroundOn() {
        return getBackground() == 1 || getBackground() == 2;
    }

    public static boolean isBackgroundPiP() {
        return getBackground() == 2;
    }

    public static float getSpeed() {
        return Math.min(Math.max(Prefers.getFloat("speed", 3), 2), 5);
    }

    public static void putSpeed(float speed) {
        Prefers.put("speed", speed);
    }

    public static boolean isCaption() {
        return Prefers.getBoolean("caption");
    }

    public static void putCaption(boolean caption) {
        Prefers.put("caption", caption);
        if (caption) SubtitleSetting.putStyleMode(SubtitleSetting.STYLE_SYSTEM);
        else if (SubtitleSetting.getStyleMode() == SubtitleSetting.STYLE_SYSTEM) SubtitleSetting.putStyleMode(SubtitleSetting.STYLE_ORIGINAL);
    }

    public static boolean hasCaption() {
        return new Intent(Settings.ACTION_CAPTIONING_SETTINGS).resolveActivity(App.get().getPackageManager()) != null;
    }

    /** @deprecated decode preferences moved to {@link DecodeSetting}; kept as a delegation. */
    @Deprecated
    public static boolean isTunnel() {
        return DecodeSetting.isTunnel();
    }

    /** @deprecated decode preferences moved to {@link DecodeSetting}; kept as a delegation. */
    @Deprecated
    public static void putTunnel(boolean tunnel) {
        DecodeSetting.putTunnel(tunnel);
    }

    /** @deprecated decode preferences moved to {@link DecodeSetting}; kept as a delegation. */
    @Deprecated
    public static boolean isAudioPrefer() {
        return DecodeSetting.isAudioPrefer();
    }

    /** @deprecated decode preferences moved to {@link DecodeSetting}; kept as a delegation. */
    @Deprecated
    public static void putAudioPrefer(boolean audioPrefer) {
        DecodeSetting.putAudioPrefer(audioPrefer);
    }

    /** @deprecated decode preferences moved to {@link DecodeSetting}; kept as a delegation. */
    @Deprecated
    public static boolean isVideoPrefer() {
        return DecodeSetting.isVideoPrefer();
    }

    /** @deprecated decode preferences moved to {@link DecodeSetting}; kept as a delegation. */
    @Deprecated
    public static void putVideoPrefer(boolean videoPrefer) {
        DecodeSetting.putVideoPrefer(videoPrefer);
    }

    /** @deprecated decode preferences moved to {@link DecodeSetting}; kept as a delegation. */
    @Deprecated
    public static boolean isPreferAAC() {
        return DecodeSetting.isPreferAAC();
    }

    /** @deprecated decode preferences moved to {@link DecodeSetting}; kept as a delegation. */
    @Deprecated
    public static void putPreferAAC(boolean preferAAC) {
        DecodeSetting.putPreferAAC(preferAAC);
    }

    public static float getSubtitleTextSize() {
        return Prefers.getFloat("subtitle_text_size");
    }

    public static void putSubtitleTextSize(float value) {
        Prefers.put("subtitle_text_size", value);
    }

    public static float getSubtitlePosition() {
        return Prefers.getFloat("subtitle_position");
    }

    public static void putSubtitlePosition(float value) {
        Prefers.put("subtitle_position", value);
    }

    public static boolean isSecondarySubtitleEnabled() {
        return Prefers.getBoolean("secondary_ass_enabled");
    }

    public static void putSecondarySubtitleEnabled(boolean value) {
        Prefers.put("secondary_ass_enabled", value);
    }

    public static String getSecondarySubtitleTrackId() {
        return Prefers.getString("secondary_ass_track_id", "");
    }

    public static void putSecondarySubtitleTrackId(String value) {
        Prefers.put("secondary_ass_track_id", value == null ? "" : value);
    }

    public static float getSecondarySubtitleScale() {
        return Math.clamp(Prefers.getFloat("secondary_ass_scale", 1f), 0.25f, 4f);
    }

    public static void putSecondarySubtitleScale(float value) {
        Prefers.put("secondary_ass_scale", Math.clamp(value, 0.25f, 4f));
    }

    public static float getSecondarySubtitlePosition() {
        return Math.clamp(Prefers.getFloat("secondary_ass_position", 0.08f), 0f, 1f);
    }

    public static void putSecondarySubtitlePosition(float value) {
        Prefers.put("secondary_ass_position", Math.clamp(value, 0f, 1f));
    }

    public static float getSecondarySubtitleAlpha() {
        return Math.clamp(Prefers.getFloat("secondary_ass_alpha", 1f), 0f, 1f);
    }

    public static void putSecondarySubtitleAlpha(float value) {
        Prefers.put("secondary_ass_alpha", Math.clamp(value, 0f, 1f));
    }
}
