package com.fongmi.android.tv.api.danmaku;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.List;

public class DanmakuLocalSaverTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void writesSiblingXmlAndRoundTrips() throws Exception {
        File media = folder.newFile("movie.mkv");
        String source = "<i><d p=\"1.50,1,25,16777215,0,0,0,0\">hi</d></i>";
        File saved = DanmakuLocalSaver.save(media, source);
        assertNotNull(saved);
        assertEquals("movie.xml", saved.getName());
        List<Comment> comments = DanmakuParser.xml(read(saved));
        assertEquals(1, comments.size());
        assertEquals("hi", comments.get(0).text);
        assertEquals(1.5, comments.get(0).time, 0.001);
    }

    @Test
    public void siblingDropsOnlyTheLastExtension() {
        assertEquals("a.b.xml", DanmakuLocalSaver.sibling(new File("/x", "a.b.mp4")).getName());
        assertEquals("noext.xml", DanmakuLocalSaver.sibling(new File("/x", "noext")).getName());
    }

    @Test
    public void emptyPayloadWritesNothing() throws Exception {
        File media = folder.newFile("movie.mkv");
        assertNull(DanmakuLocalSaver.save(media, ""));
        assertNull(DanmakuLocalSaver.save(media, "<i></i>"));
    }

    private static String read(File file) throws Exception {
        try (InputStream input = new FileInputStream(file)) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            return output.toString("UTF-8");
        }
    }
}
