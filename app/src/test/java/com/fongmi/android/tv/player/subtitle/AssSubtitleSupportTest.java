package com.fongmi.android.tv.player.subtitle;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;

public class AssSubtitleSupportTest {
    @Test
    public void recognizesAssAndSsaOnly() {
        assertTrue(AssSubtitleSupport.isAss(new Format.Builder().setSampleMimeType("text/x-ass").build()));
        assertTrue(AssSubtitleSupport.isAss(new Format.Builder().setSampleMimeType("text/x-ssa").build()));
        assertTrue(AssSubtitleSupport.isAss(new Format.Builder().setSampleMimeType(MimeTypes.TEXT_SSA).build()));
        assertFalse(AssSubtitleSupport.isAss(new Format.Builder().setSampleMimeType(MimeTypes.TEXT_VTT).build()));
        assertFalse(AssSubtitleSupport.isAss(new Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_TTML).build()));
    }

    @Test
    public void nullFormatIsUnsupported() {
        assertFalse(AssSubtitleSupport.isAss(null));
        assertFalse(AssSubtitleSupport.canUseNative(null));
        assertEquals(C.FORMAT_UNSUPPORTED_TYPE, new AssSubtitleRenderer((AssSubtitleSession) null).supportsFormat(null));
    }

    @Test
    public void rendererMimeWhitelistMatchesSupportHelper() {
        assertTrue(AssSubtitleRenderer.supportsMimeType("text/x-ass"));
        assertTrue(AssSubtitleRenderer.supportsMimeType("text/x-ssa"));
        assertFalse(AssSubtitleRenderer.supportsMimeType(MimeTypes.TEXT_VTT));
        assertFalse(AssSubtitleRenderer.supportsMimeType(MimeTypes.APPLICATION_TTML));
        assertFalse(AssSubtitleRenderer.supportsMimeType(null));
    }

    @Test
    public void dimensionsAreBoundedBeforeNativeCall() {
        assertTrue(AssSubtitleSupport.isValidDimensions(1, 1));
        assertTrue(AssSubtitleSupport.isValidDimensions(4096, 4096));
        assertFalse(AssSubtitleSupport.isValidDimensions(8192, 8192));
        assertFalse(AssSubtitleSupport.isValidDimensions(0, 100));
        assertFalse(AssSubtitleSupport.isValidDimensions(100, 0));
        assertFalse(AssSubtitleSupport.isValidDimensions(8193, 100));
        assertFalse(AssSubtitleSupport.isValidDimensions(100, 8193));
    }

    @Test
    public void nativePayloadAndTrackLimitsAreStable() {
        assertTrue(AssSubtitleSupport.isValidTrackId("main"));
        assertFalse(AssSubtitleSupport.isValidTrackId(""));
        assertFalse(AssSubtitleSupport.isValidTrackId(null));
        assertTrue(AssSubtitleSupport.isValidPayload(new byte[] {1}, false));
        assertFalse(AssSubtitleSupport.isValidPayload(new byte[0], false));
        assertTrue(AssSubtitleSupport.isValidPayload(new byte[0], true));
        assertFalse(AssSubtitleSupport.isValidPayload(null, true));
        assertTrue(AssSubtitleSupport.MAX_SAMPLE_BYTES < AssSubtitleSupport.MAX_SCRIPT_BYTES);
    }

    @Test
    public void media3InitializationPartsAreCombinedIntoOneScript() {
        byte[] combined = AssSubtitleRenderer.combineInitializationData(Arrays.asList(
                "Format: Layer, Start, End, Text".getBytes(StandardCharsets.UTF_8),
                "[Script Info]\nScriptType: v4.00+".getBytes(StandardCharsets.UTF_8)));
        assertEquals("Format: Layer, Start, End, Text\n[Script Info]\nScriptType: v4.00+",
                new String(combined, StandardCharsets.UTF_8));
    }

    @Test
    public void invalidInitializationDataDoesNotReachNative() {
        assertEquals(null, AssSubtitleRenderer.combineInitializationData(null));
        assertEquals(null, AssSubtitleRenderer.combineInitializationData(Collections.emptyList()));
        assertEquals(null, AssSubtitleRenderer.combineInitializationData(
                Collections.singletonList(new byte[AssSubtitleSupport.MAX_SCRIPT_BYTES + 1])));
    }
}
