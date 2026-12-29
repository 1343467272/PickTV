package com.fongmi.android.tv.node;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

public class LocalNodeUpdaterTest {

    @Test
    public void parsesRepositoryReferences() {
        assertEquals("huangxd-/danmu_api", LocalNodeUpdater.parseRepo("https://github.com/huangxd-/danmu_api").slug());
        assertEquals("huangxd-/danmu_api", LocalNodeUpdater.parseRepo("http://github.com/huangxd-/danmu_api/").slug());
        assertEquals("huangxd-/danmu_api", LocalNodeUpdater.parseRepo("https://github.com/huangxd-/danmu_api.git").slug());
        assertEquals("huangxd-/danmu_api", LocalNodeUpdater.parseRepo("github.com/huangxd-/danmu_api").slug());
        assertEquals("huangxd-/danmu_api", LocalNodeUpdater.parseRepo("huangxd-/danmu_api").slug());
        assertEquals("huangxd-/danmu_api", LocalNodeUpdater.parseRepo("https://github.com/huangxd-/danmu_api/archive/refs/heads/main.zip").slug());
        assertEquals("huangxd-/danmu_api", LocalNodeUpdater.parseRepo("https://codeload.github.com/huangxd-/danmu_api/zip/main").slug());
        assertNull(LocalNodeUpdater.parseRepo(""));
        assertNull(LocalNodeUpdater.parseRepo("https://example.com/app.js"));
    }

    @Test
    public void derivesUpdateUrlOnlyForGitHub() {
        assertEquals("https://github.com/huangxd-/danmu_api",
                LocalNodeUpdater.repoFromUrl("https://github.com/huangxd-/danmu_api/archive/refs/heads/main.zip"));
        assertEquals("", LocalNodeUpdater.repoFromUrl("https://example.com/pkg.zip"));
        assertEquals("", LocalNodeUpdater.repoFromUrl(""));
    }

    @Test
    public void buildsArchiveUrls() {
        LocalNodeUpdater.Repo repo = LocalNodeUpdater.parseRepo("huangxd-/danmu_api");
        assertNotNull(repo);
        assertEquals("https://codeload.github.com/huangxd-/danmu_api/zip/abc123",
                LocalNodeUpdater.archiveUrl(repo, "abc123"));
        assertEquals("https://codeload.github.com/huangxd-/danmu_api/zip/refs/heads/main",
                LocalNodeUpdater.branchArchiveUrl(repo, "main"));
    }

    @Test
    public void preservesUserAndRuntimeFiles() {
        assertTrue(LocalNodeUpdater.shouldPreserve("package.json"));
        assertTrue(LocalNodeUpdater.shouldPreserve("package-lock.json"));
        assertTrue(LocalNodeUpdater.shouldPreserve("config/.env"));
        assertTrue(LocalNodeUpdater.shouldPreserve(DanmuStateName));
        assertTrue(LocalNodeUpdater.shouldPreserve("node_modules/@esbuild/linux-x64/bin"));
        assertTrue(LocalNodeUpdater.shouldPreserve("server_port.txt"));
        assertTrue(LocalNodeUpdater.shouldPreserve("service.log"));
        assertFalse(LocalNodeUpdater.shouldPreserve("danmu_api/server.js"));
        assertFalse(LocalNodeUpdater.shouldPreserve("config/.env.example"));
        assertFalse(LocalNodeUpdater.shouldPreserve(""));
    }

    @Test
    public void mergesNewFilesAndKeepsPreservedOnes() throws Exception {
        File root = Files.createTempDirectory("picktv-update-merge").toFile();
        File source = new File(root, "source");
        File target = new File(root, "target");
        write(new File(source, "a.txt"), "upstream");
        write(new File(source, "package.json"), "upstream");
        write(new File(source, "sub/b.txt"), "nested");
        write(new File(target, "a.txt"), "local");
        write(new File(target, "package.json"), "local");
        write(new File(target, "keep.txt"), "keep");

        int merged = LocalNodeUpdater.mergeTree(source, target);

        assertEquals(2, merged);
        assertEquals("upstream", read(new File(target, "a.txt")));
        assertEquals("local", read(new File(target, "package.json")));
        assertEquals("keep", read(new File(target, "keep.txt")));
        assertEquals("nested", read(new File(target, "sub/b.txt")));
        deleteRecursively(root);
    }

    @Test
    public void injectsAutoUpdateHookOnce() {
        String source = "import x from 'y';\n\n" +
                "export function startServer() {\n" +
                "  setTimeout(() => initBangumiData('node', true).catch(console.error), 1000);\n" +
                "}\n\n" +
                "async function initializeFavoriteScheduler(mainPort) {\n" +
                "  return mainPort;\n" +
                "}\n";
        String patched = LocalNodeUpdater.injectAutoUpdateHook(source);
        assertTrue(patched.contains("function startAutoUpdater()"));
        assertTrue(patched.contains("startAutoUpdater();"));
        assertTrue(patched.contains("require('../danmu_api_release_downloader.cjs')"));
        // Idempotent: a second pass must not duplicate the hook.
        assertEquals(patched, LocalNodeUpdater.injectAutoUpdateHook(patched));
    }

    @Test
    public void leavesUnknownServerSourceUntouched() {
        String source = "function startServer() {\n}\n";
        assertEquals(source, LocalNodeUpdater.injectAutoUpdateHook(source));
        assertEquals("", LocalNodeUpdater.shortCommit(null));
        assertEquals("abc1234", LocalNodeUpdater.shortCommit("abc1234"));
        assertEquals("abc1234", LocalNodeUpdater.shortCommit("abc1234567890"));
    }

    @Test
    public void projectUpdateSourceRoundTrips() {
        LocalNodeProject project = new LocalNodeProject("id", "name", "index.js", "");
        assertFalse(project.hasUpdateSource());
        project.setUpdateUrl("https://github.com/huangxd-/danmu_api");
        assertTrue(project.hasUpdateSource());
        assertEquals("https://github.com/huangxd-/danmu_api", project.getUpdateUrl());
    }

    private static final String DanmuStateName = ".danmu_api_release_state.json";

    private static void write(File file, String text) throws Exception {
        file.getParentFile().mkdirs();
        Files.write(file.toPath(), text.getBytes(StandardCharsets.UTF_8));
    }

    private static String read(File file) throws Exception {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    private static void deleteRecursively(File file) {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteRecursively(child);
        file.delete();
    }
}
