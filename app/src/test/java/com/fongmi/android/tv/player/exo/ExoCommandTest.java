package com.fongmi.android.tv.player.exo;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.media3.common.C;

import org.junit.Test;

/**
 * Pins the command grammar and the seek math used by the 指令 panel, so a stored button keeps
 * meaning the same thing across refactors.
 */
public class ExoCommandTest {

    private static final long DURATION = 600_000L;

    @Test
    public void relativeSeekMovesFromCurrentPosition() {
        assertEquals(100_000L, ExoCommand.seekPosition("seek +90", 10_000L, DURATION));
        assertEquals(0L, ExoCommand.seekPosition("seek -30", 10_000L, DURATION));
        assertEquals(10_000L, ExoCommand.seekPosition("seek 0", 10_000L, DURATION));
    }

    @Test
    public void absoluteSeekUsesDuration() {
        assertEquals(300_000L, ExoCommand.seekPosition("seek 50 absolute-percent", 10_000L, DURATION));
        assertEquals(590_000L, ExoCommand.seekPosition("seek -10 absolute", 0L, DURATION));
        assertEquals(120_000L, ExoCommand.seekPosition("seek 120 absolute", 0L, DURATION));
        assertEquals(DURATION, ExoCommand.seekPosition("seek 999 absolute", 0L, DURATION));
    }

    @Test
    public void relativePercentSeekUsesDuration() {
        assertEquals(160_000L, ExoCommand.seekPosition("seek 10 relative-percent", 100_000L, DURATION));
    }

    @Test
    public void seekIsUnsetWithoutKnownDuration() {
        assertEquals(C.TIME_UNSET, ExoCommand.seekPosition("seek 50 absolute-percent", 0L, C.TIME_UNSET));
        assertEquals(C.TIME_UNSET, ExoCommand.seekPosition("seek +90", C.TIME_UNSET, DURATION));
    }

    @Test
    public void numericPropertyValuesAddOrReplace() {
        assertEquals(1.25, ExoCommand.propertyValue("add speed 0.25", 1f), 0.0001);
        assertEquals(1.5, ExoCommand.propertyValue("set speed 1.5", 1f), 0.0001);
        assertEquals(90.0, ExoCommand.propertyValue("add volume -10", 100f), 0.0001);
        assertEquals(1.0, ExoCommand.propertyValue("set loop-file yes", 0f), 0.0001);
    }

    @Test
    public void cycleValuesPicksNextEntry() {
        assertEquals(1.5, ExoCommand.propertyValue("cycle-values speed 1 1.5 2", 1f), 0.0001);
        assertEquals(2.0, ExoCommand.propertyValue("cycle-values speed 1 1.5 2", 1.5f), 0.0001);
        assertEquals(1.0, ExoCommand.propertyValue("cycle-values speed 1 1.5 2", 2f), 0.0001);
        assertEquals(2.0, ExoCommand.propertyValue("cycle-values !reverse speed 1 1.5 2", 1f), 0.0001);
    }

    @Test
    public void supportsDocumentedCommands() {
        assertTrue(ExoCommand.isSupported("seek +90"));
        assertTrue(ExoCommand.isSupported("seek 50 absolute-percent"));
        assertTrue(ExoCommand.isSupported("cycle pause"));
        assertTrue(ExoCommand.isSupported("set pause yes"));
        assertTrue(ExoCommand.isSupported("add speed 0.25"));
        assertTrue(ExoCommand.isSupported("set volume 50"));
        assertTrue(ExoCommand.isSupported("set loop-file inf"));
        assertTrue(ExoCommand.isSupported("add sub-delay -0.5"));
        assertTrue(ExoCommand.isSupported("set audio-delay 1.5"));
    }

    @Test
    public void rejectsUnknownOrOutOfRangeCommands() {
        assertFalse(ExoCommand.isSupported(""));
        assertFalse(ExoCommand.isSupported("seek"));
        assertFalse(ExoCommand.isSupported("seek abc"));
        assertFalse(ExoCommand.isSupported("set speed 9"));
        assertFalse(ExoCommand.isSupported("set volume 200"));
        assertFalse(ExoCommand.isSupported("set chapter 2"));
        assertFalse(ExoCommand.isSupported("script-binding foo"));
    }
}
