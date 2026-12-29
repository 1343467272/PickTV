package com.fongmi.android.tv.player;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.media3.common.PlaybackException;

import org.junit.Test;

/** Pure-logic coverage for the "preloaded URL went stale" decision. */
public class PreloadFallbackTest {

    @Test
    public void treatsExpiredHttpResponsesAsStale() {
        assertTrue(PreloadFallback.isStale(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS));
        assertTrue(PreloadFallback.isStale(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND));
    }

    @Test
    public void keepsEveryOtherErrorOnItsExistingPath() {
        assertFalse(PreloadFallback.isStale(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED));
        assertFalse(PreloadFallback.isStale(PlaybackException.ERROR_CODE_IO_UNSPECIFIED));
        assertFalse(PreloadFallback.isStale(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED));
        assertFalse(PreloadFallback.isStale(PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED));
        assertFalse(PreloadFallback.isStale(PlaybackException.ERROR_CODE_UNSPECIFIED));
    }
}
