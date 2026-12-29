package com.fongmi.android.tv.player.subtitle;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;

public class SubtitleConverterTest {

    private static String convert(String text) {
        byte[] ass = SubtitleConverter.toAss("test.srt", text.getBytes(StandardCharsets.UTF_8));
        return ass == null ? null : new String(ass, StandardCharsets.UTF_8);
    }

    @Test
    public void convertsSrtToAss() {
        String srt = "1\n00:00:01,000 --> 00:00:02,500\n你好世界\n\n2\n00:00:03,000 --> 00:00:04,000\nSecond line\n";
        String ass = convert(srt);
        assertTrue(ass.contains("[Script Info]"));
        assertTrue(ass.contains("Dialogue: 0,0:00:01.00,0:00:02.50,Default,,0,0,0,,你好世界"));
        assertTrue(ass.contains("Dialogue: 0,0:00:03.00,0:00:04.00,Default,,0,0,0,,Second line"));
    }

    @Test
    public void convertsWebVttWithCueIdsAndTags() {
        String vtt = "WEBVTT\n\nNOTE this is a note\n\ncue-1\n00:01.000 --> 00:02.000 align:start\n<v Speaker>Hello &amp; welcome</v>\n";
        String ass = convert(vtt);
        assertTrue(ass.contains("Dialogue: 0,0:00:01.00,0:00:02.00,Default,,0,0,0,,Hello & welcome"));
        assertFalse(ass.contains("NOTE"));
    }

    @Test
    public void joinsMultilineCueTextWithAssLineBreak() {
        String srt = "1\n00:00:01,000 --> 00:00:02,000\nline one\nline two\n";
        String ass = convert(srt);
        assertTrue(ass.contains("line one\\Nline two"));
    }

    @Test
    public void escapesAssOverrideBraces() {
        String srt = "1\n00:00:01,000 --> 00:00:02,000\n{hello}\n";
        String ass = convert(srt);
        assertTrue(ass.contains("(hello)"));
    }

    @Test
    public void keepsAssPayloadUntouched() {
        byte[] data = ("[Script Info]\nScriptType: v4.00+\n\n[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\nDialogue: 0,0:00:01.00,0:00:02.00,Default,,0,0,0,,hi").getBytes(StandardCharsets.UTF_8);
        assertSame(data, SubtitleConverter.toAss("a.ass", data));
        assertTrue(SubtitleConverter.isAss(new String(data, StandardCharsets.UTF_8)));
    }

    @Test
    public void rejectsUnsupportedPayloads() {
        assertNull(SubtitleConverter.toAss("x.srt", null));
        assertNull(SubtitleConverter.toAss("x.srt", new byte[0]));
        assertNull(SubtitleConverter.toAss("x.srt", "not a subtitle at all".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    public void formatsHoursAndCentiseconds() {
        String srt = "1\n01:02:03,456 --> 01:02:04,000\ntext\n";
        String ass = convert(srt);
        assertEquals(true, ass.contains("1:02:03.45"));
    }
}
