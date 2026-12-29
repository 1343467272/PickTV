package com.fongmi.android.tv.player.subtitle;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.media3.common.MimeTypes;

import org.junit.Test;

import java.nio.charset.StandardCharsets;

public class SubtitleConverterStyleTest {

    @Test
    public void buildsHeaderWithTheGivenStyle() {
        String header = new String(SubtitleConverter.assHeader(SubtitleConverter.Style.standard()), StandardCharsets.UTF_8);
        assertTrue(header.contains("[Script Info]"));
        assertTrue(header.contains("[Events]"));
        assertTrue(header.contains("Style: Default,sans-serif,64,&H00FFFFFF,&H000000FF,&H00000000,&H00000000"));
        assertTrue(header.contains("Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text"));
        assertFalse(header.contains("Dialogue:"));
    }

    @Test
    public void formatsCustomStyleValues() {
        SubtitleConverter.Style style = new SubtitleConverter.Style("sans-serif", 48, 0x0000FF00, 0x00FF0000, 0x80000000, 3, 2f, 1f, 40);
        String header = new String(SubtitleConverter.assHeader(style), StandardCharsets.UTF_8);
        assertTrue(header.contains("Style: Default,sans-serif,48,&H0000FF00,&H000000FF,&H00FF0000,&H80000000,0,0,0,0,100,100,0,0,3,2,1,2,20,20,40,1"));
    }

    @Test
    public void buildsMatroskaStyleChunks() {
        assertEquals("7,0,Default,,0,0,0,,你好世界",
                new String(SubtitleConverter.dialogueChunk(7, "你好世界"), StandardCharsets.UTF_8));
        assertTrue(new String(SubtitleConverter.dialogueChunk(1, "line1\nline2"), StandardCharsets.UTF_8).endsWith("line1\\Nline2"));
    }

    @Test
    public void reportsWhichFormatsAreHandled() {
        assertTrue(SubtitleConverter.canConvert(MimeTypes.TEXT_SSA));
        assertTrue(SubtitleConverter.canConvert("text/x-ass"));
        assertTrue(SubtitleConverter.canConvert(MimeTypes.APPLICATION_SUBRIP));
        assertTrue(SubtitleConverter.canConvert(MimeTypes.TEXT_VTT));
        assertFalse(SubtitleConverter.canConvert(MimeTypes.APPLICATION_TTML));
        assertFalse(SubtitleConverter.canConvert(MimeTypes.APPLICATION_PGS));
        assertFalse(SubtitleConverter.canConvert(null));

        assertTrue(SubtitleConverter.isConvertibleText(MimeTypes.APPLICATION_SUBRIP));
        assertTrue(SubtitleConverter.isConvertibleText(MimeTypes.TEXT_VTT));
        assertFalse(SubtitleConverter.isConvertibleText(MimeTypes.TEXT_SSA));
        assertFalse(SubtitleConverter.isConvertibleText(MimeTypes.APPLICATION_TTML));
    }
}
