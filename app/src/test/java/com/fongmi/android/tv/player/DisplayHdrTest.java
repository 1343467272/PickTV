package com.fongmi.android.tv.player;

import static org.junit.Assert.assertEquals;

import android.view.Display;

import org.junit.Test;

public class DisplayHdrTest {

    @Test
    public void labelsEveryKnownHdrType() {
        assertEquals("Dolby Vision", DisplayHdr.label(Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION));
        assertEquals("HDR10", DisplayHdr.label(Display.HdrCapabilities.HDR_TYPE_HDR10));
        assertEquals("HLG", DisplayHdr.label(Display.HdrCapabilities.HDR_TYPE_HLG));
        assertEquals("HDR10+", DisplayHdr.label(Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS));
    }

    @Test
    public void unknownTypesAreSkipped() {
        assertEquals("", DisplayHdr.label(0));
        assertEquals("", DisplayHdr.label(-1));
        assertEquals("", DisplayHdr.label(99));
    }
}
