package com.fongmi.android.tv.player;

import androidx.media3.common.PlaybackException;

/**
 * Decides whether a playback failure is worth asking the site for the episode again.
 *
 * <p>A preloaded episode carries the URL that was signed while the previous episode was playing.
 * Long pauses (or a host that signs links for a few minutes) let that URL expire, and the stream then
 * answers 403/404 — an episode that is perfectly playable would end as "playback failed". Only those
 * two codes are treated as stale; every other error keeps its existing handling (decoder switch,
 * container retry, hard failure) so a genuinely broken stream cannot loop through re-resolves.</p>
 */
public final class PreloadFallback {

    private PreloadFallback() {
    }

    public static boolean isStale(int errorCode) {
        return errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS || errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND;
    }
}
