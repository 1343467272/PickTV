package com.fongmi.android.tv.player.exo;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;

import org.junit.Test;

/**
 * Pins the container guesses used to re-open a "disguised" stream: a parse error that looks like a
 * wrong container suggests HLS, while a manifest error suggests the URL is really a raw stream.
 * These two mappings are what makes the retry in {@code ExoPlayerEngine} able to fix playback
 * instead of giving up (or looping).
 */
public class ExoUtilFormatTest {

    @Test
    public void containerErrorsSuggestHls() {
        assertEquals(MimeTypes.APPLICATION_M3U8, ExoUtil.getMimeType(PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED));
        assertEquals(MimeTypes.APPLICATION_M3U8, ExoUtil.getMimeType(PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED));
        assertEquals(MimeTypes.APPLICATION_M3U8, ExoUtil.getMimeType(PlaybackException.ERROR_CODE_IO_UNSPECIFIED));
    }

    @Test
    public void manifestErrorsSuggestRawStream() {
        assertEquals(MimeTypes.APPLICATION_OCTET_STREAM, ExoUtil.getMimeType(PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED));
        assertEquals(MimeTypes.APPLICATION_OCTET_STREAM, ExoUtil.getMimeType(PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED));
    }

    @Test
    public void unrelatedErrorsHaveNoSuggestion() {
        assertNull(ExoUtil.getMimeType(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED));
        assertNull(ExoUtil.getMimeType(PlaybackException.ERROR_CODE_DRM_UNSPECIFIED));
        assertNull(ExoUtil.getMimeType(PlaybackException.ERROR_CODE_UNSPECIFIED));
    }
}
