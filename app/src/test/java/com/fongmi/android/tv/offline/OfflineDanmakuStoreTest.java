package com.fongmi.android.tv.offline;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

public class OfflineDanmakuStoreTest {

    private File tempDir() throws Exception {
        Path path = Files.createTempDirectory("offline-danmaku");
        return path.toFile();
    }

    @Test
    public void saveThenFindAndDelete() throws Exception {
        File base = tempDir();
        File file = OfflineDanmakuStore.save(base, "abc123", "<i><d p=\"1,1,1\">hi</d></i>");
        assertNotNull(file);
        assertTrue(file.isFile());
        assertEquals(file, OfflineDanmakuStore.find(base, "abc123"));
        assertTrue(OfflineDanmakuStore.delete(base, "abc123"));
        assertNull(OfflineDanmakuStore.find(base, "abc123"));
    }

    @Test
    public void emptyPayloadIsNotWritten() throws Exception {
        File base = tempDir();
        assertNull(OfflineDanmakuStore.save(base, "abc", ""));
        assertNull(OfflineDanmakuStore.save(base, "abc", (byte[]) null));
        assertNull(OfflineDanmakuStore.find(base, "abc"));
    }

    @Test
    public void unsafeIdIsSanitisedIntoTheFileName() throws Exception {
        assertEquals("a_b_c_d", OfflineDanmakuStore.safe("a/b:c?d"));
        assertEquals("unknown", OfflineDanmakuStore.safe(""));
        File base = tempDir();
        File file = OfflineDanmakuStore.save(base, "../evil", "x");
        assertNotNull(file);
        assertTrue(file.getParentFile().getName().equals("danmaku"));
        assertTrue(file.getName().endsWith(".xml"));
    }

    @Test
    public void bytesRoundTripUtf8() throws Exception {
        File base = tempDir();
        String xml = "<i><d p=\"1,1,1\">测试弹幕</d></i>";
        OfflineDanmakuStore.save(base, "id1", xml.getBytes(StandardCharsets.UTF_8));
        File found = OfflineDanmakuStore.find(base, "id1");
        assertNotNull(found);
        assertEquals(xml, new String(Files.readAllBytes(found.toPath()), StandardCharsets.UTF_8));
    }

    @Test
    public void deleteMissingFileIsFalse() throws Exception {
        assertFalse(OfflineDanmakuStore.delete(tempDir(), "nope"));
    }
}
