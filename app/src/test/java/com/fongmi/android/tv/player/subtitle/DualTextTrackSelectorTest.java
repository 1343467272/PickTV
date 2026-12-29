package com.fongmi.android.tv.player.subtitle;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.media3.common.C;
import androidx.media3.common.MimeTypes;

import org.junit.Test;

public class DualTextTrackSelectorTest {

    @Test
    public void acceptsTextSubtitlesOnly() {
        assertTrue(DualTextTrackSelector.isTextSubtitle(MimeTypes.TEXT_SSA));
        assertTrue(DualTextTrackSelector.isTextSubtitle(MimeTypes.APPLICATION_SUBRIP));
        assertTrue(DualTextTrackSelector.isTextSubtitle(MimeTypes.TEXT_VTT));
        assertTrue(DualTextTrackSelector.isTextSubtitle("text/x-ass"));
        assertFalse(DualTextTrackSelector.isTextSubtitle(MimeTypes.APPLICATION_PGS));
        assertFalse(DualTextTrackSelector.isTextSubtitle(MimeTypes.APPLICATION_VOBSUB));
        assertFalse(DualTextTrackSelector.isTextSubtitle(MimeTypes.APPLICATION_DVBSUBS));
        assertFalse(DualTextTrackSelector.isTextSubtitle(MimeTypes.AUDIO_AAC));
        assertFalse(DualTextTrackSelector.isTextSubtitle(null));
    }

    @Test
    public void prefersADifferentLanguage() {
        int other = DualTextTrackSelector.scoreOf("jpn", 0, MimeTypes.APPLICATION_SUBRIP, "chi");
        int same = DualTextTrackSelector.scoreOf("chi", 0, MimeTypes.APPLICATION_SUBRIP, "chi");
        assertTrue(other > same);
    }

    @Test
    public void prefersNonForcedTracks() {
        int normal = DualTextTrackSelector.scoreOf("jpn", 0, MimeTypes.APPLICATION_SUBRIP, "chi");
        int forced = DualTextTrackSelector.scoreOf("jpn", C.SELECTION_FLAG_FORCED, MimeTypes.APPLICATION_SUBRIP, "chi");
        assertTrue(normal > forced);
    }

    @Test
    public void prefersAssFormatOnTies() {
        int ass = DualTextTrackSelector.scoreOf("jpn", 0, MimeTypes.TEXT_SSA, "chi");
        int srt = DualTextTrackSelector.scoreOf("jpn", 0, MimeTypes.APPLICATION_SUBRIP, "chi");
        assertTrue(ass > srt);
    }
}
