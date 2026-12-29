package com.fongmi.android.tv.node;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public class LocalNodeProjectTest {

    @Test
    public void projectNameFallsBackToId() {
        LocalNodeProject project = new LocalNodeProject("abc123", "  ", "", null);
        assertEquals("abc123", project.getName());
        project.setName("Demo");
        assertEquals("Demo", project.getName());
    }

    @Test
    public void stateDefaultsToStopped() {
        LocalNodeProject project = new LocalNodeProject("id", "name", "index.js", "");
        assertEquals(LocalNodeProject.State.STOPPED, project.getState());
        assertFalse(project.isRunning());
        project.setState(LocalNodeProject.State.RUNNING);
        assertTrue(project.isRunning());
    }

    @Test
    public void rejectsTraversalZipEntries() {
        assertTrue(LocalNodeProjectStore.isSafeEntryName("index.js"));
        assertTrue(LocalNodeProjectStore.isSafeEntryName("src/lib/app.js"));
        assertTrue(LocalNodeProjectStore.isSafeEntryName("node-functions/[[...path]]..js"));
        assertTrue(LocalNodeProjectStore.isSafeEntryName("file..js"));
        assertFalse(LocalNodeProjectStore.isSafeEntryName("../escape.js"));
        assertFalse(LocalNodeProjectStore.isSafeEntryName("a/../../b"));
        assertFalse(LocalNodeProjectStore.isSafeEntryName("/absolute.js"));
        assertFalse(LocalNodeProjectStore.isSafeEntryName("dir\\file.js"));
        assertFalse(LocalNodeProjectStore.isSafeEntryName("C:file.js"));
        assertFalse(LocalNodeProjectStore.isSafeEntryName(""));
    }

    @Test
    public void extractsArchiveWithDottedFileName() throws Exception {
        File root = Files.createTempDirectory("picktv-node-zip").toFile();
        File archive = new File(root, "danmu.zip");
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(archive))) {
            entry(out, "danmu_api/", null);
            entry(out, "danmu_api/node-functions/[[...path]]..js", "module.exports = {};");
            entry(out, "danmu_api/danmu_api/server.js", "export default {};");
        }
        File target = new File(root, "out");
        LocalNodeProjectStore.unzip(archive, target);
        assertTrue(new File(target, "node-functions/[[...path]]..js").isFile());
        assertTrue(new File(target, "danmu_api/server.js").isFile());
        deleteRecursively(root);
    }

    @Test
    public void rejectsArchiveTraversal() throws Exception {
        File root = Files.createTempDirectory("picktv-node-zip-bad").toFile();
        File archive = new File(root, "bad.zip");
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(archive))) {
            entry(out, "../evil.js", "x");
        }
        File target = new File(root, "out");
        assertThrows(NodeSourceException.class, () -> LocalNodeProjectStore.unzip(archive, target));
        assertFalse(new File(root.getParentFile(), "evil.js").exists());
        deleteRecursively(root);
    }

    @Test
    public void derivesEntryFromUrl() {
        assertEquals("index.js", LocalNodeProjectStore.entryName("https://example.com/app/index.js?token=1"));
        assertEquals("server.cjs", LocalNodeProjectStore.entryName("https://example.com/server.cjs"));
        assertEquals("index.mjs", LocalNodeProjectStore.entryName("https://example.com/index.mjs#x"));
        assertEquals("index.js", LocalNodeProjectStore.entryName("https://example.com/archive.zip"));
        assertEquals("index.js", LocalNodeProjectStore.entryName("https://example.com/"));
    }

    @Test
    public void derivesNameFromUrl() {
        assertEquals("app", LocalNodeProjectStore.nameFromUrl("https://example.com/app.js"));
        assertEquals("example.com", LocalNodeProjectStore.nameFromUrl("https://example.com/pkg.zip"));
    }

    @Test
    public void acceptsOnlySupportedScriptFiles() {
        assertEquals("index.js", LocalNodeProjectStore.scriptName("index.js"));
        assertEquals("server.cjs", LocalNodeProjectStore.scriptName("bundle/server.cjs"));
        assertEquals("app.mjs", LocalNodeProjectStore.scriptName("app.mjs?raw=1"));
        assertEquals("", LocalNodeProjectStore.scriptName("archive.zip"));
        assertEquals("", LocalNodeProjectStore.scriptName("photo.png"));
        assertEquals("", LocalNodeProjectStore.scriptName(""));
    }

    @Test
    public void derivesNameFromFileName() {
        assertEquals("demo", LocalNodeProjectStore.nameFromFileName("/sdcard/Download/demo.js"));
        assertEquals("project", LocalNodeProjectStore.nameFromFileName("project.zip"));
        assertEquals("本地 Node 项目", LocalNodeProjectStore.nameFromFileName(""));
    }

    @Test
    public void detectsMainProcessName() {
        assertTrue(LocalNodeBoot.isMainProcessName("com.fongmi.android.tv"));
        assertFalse(LocalNodeBoot.isMainProcessName("com.fongmi.android.tv:node"));
        assertFalse(LocalNodeBoot.isMainProcessName("com.fongmi.android.tv:nodelocal"));
        assertFalse(LocalNodeBoot.isMainProcessName(null));
    }

    @Test
    public void autoStartDefaultsOff() {
        LocalNodeProject project = new LocalNodeProject("id", "name", "index.js", "");
        assertFalse(project.isAutoStart());
        project.setAutoStart(true);
        assertTrue(project.isAutoStart());
    }

    private static void entry(ZipOutputStream out, String name, String content) throws Exception {
        out.putNextEntry(new ZipEntry(name));
        if (content != null) out.write(content.getBytes(StandardCharsets.UTF_8));
        out.closeEntry();
    }

    private static void deleteRecursively(File file) {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteRecursively(child);
        file.delete();
    }
}
