package com.fongmi.android.tv.watchparty;

/**
 * The watch-party voice/video balance: one 0-100 value that splits the local mix between the room
 * members' voices and the movie audio.
 *
 * <p>{@link #NEUTRAL} is the 1:1 midpoint — both sides keep their normal level. Values below it
 * fade the voices out (the movie keeps the user's own volume); values above it fade the movie out
 * and boost the voices up to the same 200% cap the per-member sliders use.
 */
public final class WatchPartyMix {

    /** Left end of the slider: movie audio only, member voices muted. */
    public static final int VIDEO_ONLY = 0;

    /** Right end of the slider: member voices only, boosted to the 200% cap. */
    public static final int VOICE_ONLY = 100;

    /** Midpoint of the slider: voices and movie audio both at their normal level (1:1). */
    public static final int NEUTRAL = 50;

    public static int clamp(int percent) {
        return Math.max(VIDEO_ONLY, Math.min(VOICE_ONLY, percent));
    }

    /**
     * Gain applied to every remote voice track. It is multiplied with the per-member volume and
     * the result is capped by {@link WatchPartyRemoteVolume#MAX}: 1.0 at the midpoint, 2.0 when the
     * mix is all voice, 0.0 when the mix is all video.
     */
    public static float voiceGain(int percent) {
        return WatchPartyRemoteVolume.MAX * clamp(percent) / 100f;
    }

    /**
     * Gain applied to the local movie audio. The movie is never boosted above the level the user
     * picked, so this stays at 1.0 for every value at or below the midpoint.
     */
    public static float videoGain(int percent) {
        return Math.min(1f, 2f * (100 - clamp(percent)) / 100f);
    }

    /** Effective gain for one member: their own slider times the mix's voice gain, capped. */
    public static float effectiveRemoteGain(float memberGain, int percent) {
        return Math.max(0f, Math.min(WatchPartyRemoteVolume.MAX, memberGain * voiceGain(percent)));
    }

    /** Voice level the mix dialog shows, as a percentage of the normal level. */
    public static int voicePercent(int percent) {
        return Math.round(voiceGain(percent) * 100f);
    }

    /** Movie level the mix dialog shows, as a percentage of the volume the user picked. */
    public static int videoPercent(int percent) {
        return Math.round(videoGain(percent) * 100f);
    }

    private WatchPartyMix() {
    }
}
