package com.fongmi.android.tv.api.danmaku;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

public class CommentTest {

    @Test
    public void parsesBilibiliXmlPayload() {
        Comment comment = Comment.fromXml("12.34,1,25,16777215,0,0,0,0", "hello");
        assertEquals(12.34, comment.time, 0.001);
        assertEquals(1, comment.mode);
        assertEquals(25, comment.size);
        assertEquals(Integer.valueOf(0xFFFFFF), comment.color);
        assertEquals("hello", comment.text);
    }

    @Test
    public void parsesDandanplayJsonPayloadWithItsOwnFieldOrder() {
        Comment comment = Comment.fromJson("12.34,16711680,1,25", "hello");
        assertEquals(12.34, comment.time, 0.001);
        assertEquals(Integer.valueOf(0xFF0000), comment.color);
        assertEquals(1, comment.mode);
        assertEquals(25, comment.size);
    }

    @Test
    public void missingColourStaysNullAndIsWrittenAsWhite() {
        Comment comment = Comment.fromXml("1,1,25", "x");
        assertNull(comment.color);
        assertEquals("1.00,1,25,16777215,0,0,0,0", comment.toXmlP());
    }

    @Test
    public void topAndBottomModesSurviveTheRoundTrip() {
        assertEquals(Comment.MODE_TOP, Comment.fromXml("1,5,25,16777215", "x").mode);
        assertEquals(Comment.MODE_BOTTOM, Comment.fromXml("1,4,25,16777215", "x").mode);
    }

    @Test
    public void emptyTextIsDetected() {
        assertTrue(Comment.of(1, 1, null, "   ").isEmpty());
        assertEquals(false, Comment.of(1, 1, null, "x").isEmpty());
    }

    @Test
    public void copyDoesNotShareMutableState() {
        Comment origin = Comment.of(1, 1, 0xFF0000, "a");
        Comment copy = origin.copy();
        copy.text = "b";
        assertEquals("a", origin.text);
    }

    @Test
    public void xmlWriterEscapesAndSkipsEmptyEntries() {
        String xml = DanmakuXmlWriter.toXml(List.of(Comment.of(1.5, 1, 0xFF0000, "a & b <c>")));
        assertTrue(xml.startsWith("<?xml version=\"1.0\" encoding=\"UTF-8\"?><i>"));
        assertTrue(xml.contains("<d p=\"1.50,1,25,16711680,0,0,0,0\">a &amp; b &lt;c&gt;</d>"));
        assertTrue(xml.endsWith("</i>"));
        assertEquals("<?xml version=\"1.0\" encoding=\"UTF-8\"?><i></i>",
                DanmakuXmlWriter.toXml(List.of(Comment.of(1, 1, null, "  "))));
    }
}
