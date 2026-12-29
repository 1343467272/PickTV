package com.fongmi.android.tv.api.danmaku;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

public class DanmakuParserTest {

    @Test
    public void parsesBilibiliXmlAndKeepsDecodedCharacters() {
        String xml = "<i><d p=\"12.34,1,25,16777215,0,0,0,0\">hello &amp; &lt;b&gt;</d>"
                + "<d p=\"3.00,5,25,16711680,0,0,0,0\">top</d></i>";
        List<Comment> comments = DanmakuParser.xml(xml);
        assertEquals(2, comments.size());
        // Sorted by time: 3.00 first.
        assertEquals(3.0, comments.get(0).time, 0.001);
        assertEquals(Comment.MODE_TOP, comments.get(0).mode);
        assertEquals(Integer.valueOf(0xFF0000), comments.get(0).color);
        assertEquals("hello & <b>", comments.get(1).text);
        assertEquals(12.34, comments.get(1).time, 0.001);
        assertEquals(Integer.valueOf(0xFFFFFF), comments.get(1).color);
    }

    @Test
    public void parsesNodeCommentsPayloadWithThreeFieldP() {
        String json = "{\"count\":2,\"comments\":[{\"p\":\"12.34,1,16777215\",\"m\":\"a\"},"
                + "{\"p\":\"15,4,25,16711680,0,0,0,0\",\"m\":\"b\"}]}";
        DanmakuParser.Result result = DanmakuParser.normalize(json);
        assertEquals("json", result.kind);
        assertEquals(2, result.comments.size());
        assertEquals(12.34, result.comments.get(0).time, 0.001);
        assertEquals(1, result.comments.get(0).mode);
        assertEquals(Integer.valueOf(0xFFFFFF), result.comments.get(0).color);
        assertEquals(Comment.MODE_BOTTOM, result.comments.get(1).mode);
        assertEquals(Integer.valueOf(0xFF0000), result.comments.get(1).color);
        assertEquals(25, result.comments.get(1).size);
    }

    @Test
    public void readsTheColourFromTheThirdFieldForShortP() {
        Comment comment = Comment.fromServerP("15,4,16711680", "b");
        assertEquals(Comment.MODE_BOTTOM, comment.mode);
        assertEquals(Integer.valueOf(0xFF0000), comment.color);
        assertEquals(25, comment.size);
    }

    @Test
    public void appliesThePerSourceShift() {
        Comment comment = Comment.fromServerP("10,1,16777215", "x", 2.5);
        assertEquals(12.5, comment.time, 0.001);
        assertEquals(Integer.valueOf(0xFFFFFF), comment.color);
        assertEquals(25, comment.size);
    }

    @Test
    public void parsesDanmukuArrayDialect() {
        String json = "{\"danum\":2,\"danmuku\":[[1.5,\"top\",\"#FF0000\",null,\"hi\"],"
                + "[2,\"bottom\",\"FFFFFF\",null,\"lo\"]]}";
        List<Comment> comments = DanmakuParser.json(json);
        assertEquals(2, comments.size());
        assertEquals(Comment.MODE_TOP, comments.get(0).mode);
        assertEquals(Integer.valueOf(0xFF0000), comments.get(0).color);
        assertEquals(Comment.MODE_BOTTOM, comments.get(1).mode);
        assertEquals(Integer.valueOf(0xFFFFFF), comments.get(1).color);
    }

    @Test
    public void parsesJsonArrayCForm() {
        List<Comment> comments = DanmakuParser.json("[{\"c\":\"12.34,16711680,5,25\",\"m\":\"hi\"}]");
        assertEquals(1, comments.size());
        assertEquals(Comment.MODE_TOP, comments.get(0).mode);
        assertEquals(Integer.valueOf(0xFF0000), comments.get(0).color);
        assertEquals(25, comments.get(0).size);
    }

    @Test
    public void fallsBackToXmlWhenJsonHasNoEntries() {
        DanmakuParser.Result result = DanmakuParser.normalize("{\"code\":0}<i><d p=\"1,1,25,16777215\">x</d></i>");
        assertEquals("xml", result.kind);
        assertEquals(1, result.comments.size());
    }

    @Test
    public void decodesNumericEntities() {
        assertEquals("中文", DanmakuParser.unescape("&#x4E2D;&#25991;"));
        assertEquals("a&b", DanmakuParser.unescape("a&amp;b"));
        assertEquals("&#xZZ;", DanmakuParser.unescape("&#xZZ;"));
    }

    @Test
    public void stripsTheUtf8Bom() {
        DanmakuParser.Result result = DanmakuParser.normalize("\uFEFF[{\"c\":\"1,16777215,1,25\",\"m\":\"x\"}]");
        assertEquals(1, result.comments.size());
    }

    @Test
    public void unsupportedPayloadIsEmptyRatherThanAnException() {
        DanmakuParser.Result result = DanmakuParser.normalize("<html>not danmaku</html>");
        assertTrue(result.isEmpty());
        assertEquals("empty", result.kind);
        assertFalse(DanmakuParser.normalize("").comments.size() > 0);
    }
}
