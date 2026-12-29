package com.fongmi.android.tv.player.exo;

import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager;
import androidx.media3.exoplayer.drm.DrmSessionManager;
import androidx.media3.exoplayer.drm.FrameworkMediaDrm;
import androidx.media3.exoplayer.drm.LocalMediaDrmCallback;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Answers inline ClearKey key requests locally.
 *
 * <p>Some sites return DRM keys as a JSON key set inside the play result instead of a licence URL.
 * media3's default DRM policy treats that string as a URL and tries to fetch it, so such episodes
 * could never be prepared off screen — the seamless next-episode preload failed and every switch
 * fell back to a resolve. This class recognises the inline form and feeds the key set straight back
 * to the ClearKey CDM through {@link LocalMediaDrmCallback}. URL licences (Widevine, PlayReady and
 * hosted ClearKey) are left to media3, so their behaviour is unchanged.</p>
 */
public final class LocalClearKey {

    private LocalClearKey() {
    }

    /** @return the inline key set of a ClearKey item, or null when the licence is a normal URL. */
    @Nullable
    public static String license(MediaItem mediaItem) {
        MediaItem.DrmConfiguration configuration = mediaItem.localConfiguration == null ? null : mediaItem.localConfiguration.drmConfiguration;
        if (configuration == null || !C.CLEARKEY_UUID.equals(configuration.scheme) || configuration.licenseUri == null) return null;
        String license = configuration.licenseUri.toString();
        return isInline(license) ? license : null;
    }

    /**
     * Inline ClearKey licences are JSON key sets. Real licence URLs, and data URIs, keep going
     * through the default HTTP path so a site that hosts ClearKey licences still works.
     */
    public static boolean isInline(String licenseUri) {
        if (licenseUri == null) return false;
        String value = licenseUri.trim();
        if (value.isEmpty()) return false;
        String lower = value.toLowerCase(Locale.ROOT);
        return !(lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("data:"));
    }

    /** A ClearKey session manager that answers every key request with the inline key set. */
    public static DrmSessionManager create(String license) {
        return new DefaultDrmSessionManager.Builder()
                .setUuidAndExoMediaDrmProvider(C.CLEARKEY_UUID, FrameworkMediaDrm.DEFAULT_PROVIDER)
                .setMultiSession(false)
                .build(new LocalMediaDrmCallback(license.getBytes(StandardCharsets.UTF_8)));
    }
}
