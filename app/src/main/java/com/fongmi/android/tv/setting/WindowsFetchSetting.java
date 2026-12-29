package com.fongmi.android.tv.setting;

import com.github.catvod.utils.Prefers;

import java.util.UUID;

/**
 * Settings for fetching the video stream from a Windows host on the LAN.
 *
 * <p>The host does the heavy lifting (Anime4K shader stage + hardware/CPU encode) and serves the
 * result as fMP4/HLS; the phone only decodes the stream, so subtitles and danmaku keep being
 * rendered locally and the mode is off by default.</p>
 */
public class WindowsFetchSetting {

    public static final String PROFILE_OFF = "off";
    public static final String PROFILE_SHARP = "sharp";
    public static final String PROFILE_ANIME4K_LITE = "anime4k-lite";
    public static final String PROFILE_ANIME4K_RESTORE = "anime4k-restore";
    public static final String PROFILE_ANIME4K_STRONG = "anime4k-strong";
    public static final String PROFILE_ANIME4K_UPSCALE = "anime4k-upscale";

    /** Tier used when nothing (or something unknown) is stored. */
    public static final String DEFAULT_PROFILE = PROFILE_ANIME4K_LITE;

    /**
     * Menu order, from "no processing" to the heaviest Anime4K step.
     *
     * <p>Must stay in step with {@code R.array.select_windows_fetch_profile}: the settings screen
     * shows that array and stores the index into it.</p>
     */
    private static final String[] PROFILES = {
            PROFILE_OFF,
            PROFILE_SHARP,
            PROFILE_ANIME4K_LITE,
            PROFILE_ANIME4K_RESTORE,
            PROFILE_ANIME4K_STRONG,
            PROFILE_ANIME4K_UPSCALE,
    };

    public static boolean isEnabled() {
        return Prefers.getBoolean("windows_fetch_enabled", false);
    }

    public static void putEnabled(boolean enabled) {
        Prefers.put("windows_fetch_enabled", enabled);
    }

    /**
     * Transcode-only mode: ask the host to re-encode without any picture processing.
     *
     * <p>It overrides the quality tier rather than replacing it, so the tier the user picked is kept
     * for when the switch is turned back off. Useful for sources the phone cannot decode, or when the
     * host has no Vulkan-capable GPU / the Anime4K shaders are missing — and it is the only mode
     * compatible with the service's 10-bit output.</p>
     */
    public static boolean isTranscodeOnly() {
        return Prefers.getBoolean("windows_fetch_transcode_only", false);
    }

    public static void putTranscodeOnly(boolean transcodeOnly) {
        Prefers.put("windows_fetch_transcode_only", transcodeOnly);
    }

    /**
     * The profile that is actually sent to the host: {@link #PROFILE_OFF} ("只转码，不加滤镜") while
     * transcode-only is on, otherwise the selected tier.
     */
    public static String getEffectiveProfile() {
        return effectiveProfile(getProfile(), isTranscodeOnly());
    }

    /** Testable core of {@link #getEffectiveProfile()}: the override rule without the storage layer. */
    public static String effectiveProfile(String selectedProfile, boolean transcodeOnly) {
        return transcodeOnly ? PROFILE_OFF : selectedProfile;
    }

    /**
     * Whether the on-demand Windows transcode makes warming the direct URL pointless.
     *
     * <p>Only the picture-processing tiers suppress it: they put a stream that shares nothing with the
     * source on the screen and keep the host's GPU busy, so a direct preload is wasted work. 「仅转码」
     * merely re-encodes the source, so the resolved link and the pre-cached source bytes stay useful —
     * and they are exactly what the app falls back to when the host cannot serve the stream. With no
     * host configured nothing is transcoded at all, so preloading is never suppressed.</p>
     */
    public static boolean isLocalPreloadSuppressed() {
        return localPreloadSuppressed(isConfigured(), isTranscodeOnly());
    }

    /** Testable core of {@link #isLocalPreloadSuppressed()}: the rule without the storage layer. */
    public static boolean localPreloadSuppressed(boolean configured, boolean transcodeOnly) {
        return configured && !transcodeOnly;
    }

    /** Host:port of the transcode service, e.g. {@code 192.168.0.4:8099}. */
    public static String getHost() {
        return Prefers.getString("windows_fetch_host", "").trim();
    }

    public static void putHost(String host) {
        Prefers.put("windows_fetch_host", host == null ? "" : host.trim());
    }

    public static String getProfile() {
        String profile = Prefers.getString("windows_fetch_profile", DEFAULT_PROFILE);
        for (String candidate : PROFILES) if (candidate.equals(profile)) return profile;
        // A profile stored by an older build, or a typo: fall back to the default tier rather than to
        // whichever entry happens to sit last in the menu (that used to mean "heaviest").
        return DEFAULT_PROFILE;
    }

    public static void putProfile(String profile) {
        Prefers.put("windows_fetch_profile", profile);
    }

    public static int getProfileIndex() {
        String profile = getProfile();
        for (int i = 0; i < PROFILES.length; i++) if (PROFILES[i].equals(profile)) return i;
        return Math.max(0, java.util.Arrays.asList(PROFILES).indexOf(DEFAULT_PROFILE));
    }

    public static void putProfileIndex(int index) {
        putProfile(PROFILES[Math.clamp(index, 0, PROFILES.length - 1)]);
    }

    public static int nextProfileIndex() {
        return (getProfileIndex() + 1) % PROFILES.length;
    }

    /** Base URL of the service, or empty when no host is configured. */
    public static String baseUrl() {
        String host = getHost();
        if (host.isEmpty()) return "";
        if (!host.startsWith("http://") && !host.startsWith("https://")) host = "http://" + host;
        while (host.endsWith("/")) host = host.substring(0, host.length() - 1);
        return host;
    }

    /**
     * Stable id of this installation, sent with every transcode request.
     *
     * <p>The host replaces a client's previous session with its new one, so re-resolving a stream,
     * switching episodes, or coming back after the app process was killed cannot leave encoders
     * running — and a leftover session can never make the next request fail for lack of slots.
     * Persisted on purpose: a fresh id after a restart would not be recognised as the same client.</p>
     */
    public static String getClientId() {
        String id = Prefers.getString("windows_fetch_client", "");
        if (!id.isEmpty()) return id;
        id = UUID.randomUUID().toString().replace("-", "");
        Prefers.put("windows_fetch_client", id);
        return id;
    }

    /** True when the mode is on and a host is set: only then is routing attempted. */
    public static boolean isConfigured() {
        return isEnabled() && !baseUrl().isEmpty();
    }
}
