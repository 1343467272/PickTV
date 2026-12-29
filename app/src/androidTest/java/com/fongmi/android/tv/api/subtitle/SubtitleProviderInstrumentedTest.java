package com.fongmi.android.tv.api.subtitle;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.util.Log;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.fongmi.android.tv.bean.SubtitleSearchItem;
import com.fongmi.android.tv.bean.SubtitleSearchPage;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Exercises the real HTTP path of the online subtitle providers. The key based sources are
 * called with a deliberately invalid key: the api rejects the request and the provider has to
 * surface the api message (not a bare HTTP code). The XML-RPC source needs no key at all, so
 * it is exercised end to end, including a real download.
 */
@RunWith(AndroidJUnit4.class)
public class SubtitleProviderInstrumentedTest {

    private static final String TAG = "PickTVSubLive";
    private static final long TIMEOUT_SECONDS = 40;

    @Test
    public void subdlSearchSurfacesApiErrorMessage() throws Exception {
        assertFailure(new SubdlProvider(), "subdl");
    }

    @Test
    public void openSubtitlesSearchSurfacesApiErrorMessage() throws Exception {
        assertFailure(new OpenSubtitlesProvider(), "opensubtitles");
    }

    @Test
    public void jimakuSearchSurfacesApiErrorMessage() throws Exception {
        assertFailure(new JimakuProvider(), "jimaku");
    }

    /**
     * No key is involved: search, then resolve a real subtitle file. The legacy service is
     * intermittent (it answers 506 under maintenance), so an explained failure is accepted
     * while a silent or unparsable failure is not.
     */
    @Test
    public void xmlRpcSourceSearchesAndDownloadsWithoutAnyKey() throws Exception {
        OpenSubtitlesXmlRpcProvider provider = new OpenSubtitlesXmlRpcProvider();
        SubtitleSearchPage page = searchOrNull(provider, "Inception");
        if (page == null) return;
        List<SubtitleSearchItem> items = page.getItems();
        Log.i(TAG, "xmlrpc items=" + items.size());
        assertTrue("the keyless source returned no results", !items.isEmpty());
        SubtitleSearchItem first = items.get(0);
        Log.i(TAG, "xmlrpc first=" + first.getName() + " | " + first.getLang());

        // The search payload only describes the file; resolving it unpacks the real subtitle.
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<List<SubtitleSearchItem>> files = new AtomicReference<>();
        AtomicReference<Exception> error = new AtomicReference<>();
        provider.detail(first, result -> {
            files.set(result);
            latch.countDown();
        }, failure -> {
            error.set(failure);
            latch.countDown();
        });
        assertTrue("resolve did not finish", latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        assertTrue("resolve failed: " + (error.get() == null ? "" : error.get().getMessage()), error.get() == null);
        File file = new File(files.get().get(0).getUrl());
        Log.i(TAG, "xmlrpc saved " + file.getName() + " " + file.length() + " bytes head=" + readHead(file));
        assertTrue("subtitle file is empty", file.length() > 0);
        // A real subtitle: either text or a zip/gzip payload.
        assertTrue("unexpected payload", looksLikeText(file) || looksLikeGzip(file));
    }

    private SubtitleSearchPage searchOrNull(SubtitleProvider provider, String keyword) throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<SubtitleSearchPage> page = new AtomicReference<>();
        AtomicReference<Exception> error = new AtomicReference<>();
        provider.search(keyword, 0, result -> {
            page.set(result);
            latch.countDown();
        }, failure -> {
            error.set(failure);
            latch.countDown();
        });
        assertTrue("no response within " + TIMEOUT_SECONDS + "s", latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        if (error.get() != null) {
            String message = error.get().getMessage() == null ? "" : error.get().getMessage();
            Log.i(TAG, provider.id() + " unavailable: " + message);
            assertTrue("unexplained failure: " + message,
                    message.toLowerCase().contains("maintenance") || message.contains("503") || message.contains("506"));
            return null;
        }
        return page.get();
    }

    private static String readHead(File file) {
        try (java.io.FileInputStream input = new java.io.FileInputStream(file)) {
            byte[] head = new byte[48];
            int read = input.read(head);
            return read <= 0 ? "" : new String(head, 0, read, java.nio.charset.StandardCharsets.ISO_8859_1);
        } catch (Exception e) {
            return "";
        }
    }

    private static boolean looksLikeText(File file) {
        String head = readHead(file).trim();
        return head.startsWith("[Script Info]") || head.startsWith("WEBVTT") || head.startsWith("1") || head.contains("-->");
    }

    private static boolean looksLikeGzip(File file) {
        return readHead(file).length() > 1 && (readHead(file).charAt(0) & 0xff) == 0x1f && (readHead(file).charAt(1) & 0xff) == 0x8b;
    }

    private void assertFailure(SubtitleProvider provider, String id) throws Exception {
        com.fongmi.android.tv.setting.SubtitleSetting.putProviderKey(id, "invalid-key-for-instrumented-test");
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<SubtitleSearchPage> page = new AtomicReference<>();
        AtomicReference<Exception> error = new AtomicReference<>();
        provider.search("Inception", 0, result -> {
            page.set(result);
            latch.countDown();
        }, failure -> {
            error.set(failure);
            latch.countDown();
        });
        assertTrue("no response within " + TIMEOUT_SECONDS + "s", latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        Exception failure = error.get();
        if (failure == null) {
            // An invalid key must either surface the api message or return something the user
            // can pick; silently showing "no results" hides the misconfiguration.
            assertNotNull(page.get());
            assertTrue("invalid key produced an empty result list without any error",
                    !page.get().getItems().isEmpty());
            return;
        }
        String message = failure.getMessage() == null ? "" : failure.getMessage();
        assertTrue("empty error message", !message.isEmpty());
        assertTrue("raw HTTP error, api message was not parsed: " + message, !message.startsWith("HTTP "));
    }
}