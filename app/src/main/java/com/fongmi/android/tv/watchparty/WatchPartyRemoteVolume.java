package com.fongmi.android.tv.watchparty;

/** Shared limits for the per-member remote voice gain applied to the local mix. */
public final class WatchPartyRemoteVolume {

    /** Maximum gain: 2.0 plays the other member's voice at 200% of its original level. */
    public static final float MAX = 2f;

    /** Unity gain: the other member's voice at its normal level. */
    public static final float DEFAULT = 1f;

    public static float clamp(float volume) {
        return Math.max(0f, Math.min(MAX, volume));
    }

    private WatchPartyRemoteVolume() {
    }
}
