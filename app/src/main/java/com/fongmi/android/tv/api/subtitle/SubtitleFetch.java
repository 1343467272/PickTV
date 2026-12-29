package com.fongmi.android.tv.api.subtitle;

import com.fongmi.android.tv.bean.SubtitleSearchItem;
import com.fongmi.android.tv.impl.ApiCallback;
import com.fongmi.android.tv.utils.Download;
import com.fongmi.android.tv.utils.SubtitleArchive;
import com.fongmi.android.tv.utils.Task;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Downloads one provider file, unzipping it when the provider returns an archive.
 * One instance per provider, so switching sources can cancel the running fetch.
 */
public final class SubtitleFetch {

    private Download task;

    public void load(String tag, SubtitleSearchItem item, int requestId, AtomicInteger currentId,
                     Map<String, String> headers, Consumer<List<SubtitleSearchItem>> success, Consumer<Exception> error) {
        Download download = SubtitleArchive.createDownload(item.getName(), item.getUrl()).tag(tag).headers(headers);
        task = download;
        download.start(new FetchCallback(download, requestId, currentId, item, success, error));
    }

    public void cancel() {
        Download current = task;
        task = null;
        if (current != null) current.cancel();
    }

    private void unzip(int requestId, AtomicInteger currentId, SubtitleSearchItem item, File file,
                       Consumer<List<SubtitleSearchItem>> success) {
        List<File> files = SubtitleArchive.unzip(file, SubtitleArchive.getDir(item.getUrl()));
        List<SubtitleSearchItem> items = SubtitleSearchItem.fromFiles(files, item.getLang());
        ApiCallback.post(requestId, currentId, () -> success.accept(items));
    }

    private void complete(int requestId, AtomicInteger currentId, SubtitleSearchItem item, File file,
                          Consumer<List<SubtitleSearchItem>> success) {
        SubtitleSearchItem local = SubtitleSearchItem.from(item.getId(), item.getName(), file.getAbsolutePath(), item.getLang());
        ApiCallback.post(requestId, currentId, () -> success.accept(List.of(local)));
    }

    private final class FetchCallback implements Download.Callback {

        private final Download download;
        private final int requestId;
        private final AtomicInteger currentId;
        private final SubtitleSearchItem item;
        private final Consumer<List<SubtitleSearchItem>> success;
        private final Consumer<Exception> error;

        private FetchCallback(Download download, int requestId, AtomicInteger currentId, SubtitleSearchItem item,
                             Consumer<List<SubtitleSearchItem>> success, Consumer<Exception> error) {
            this.download = download;
            this.requestId = requestId;
            this.currentId = currentId;
            this.item = item;
            this.success = success;
            this.error = error;
        }

        @Override
        public void progress(int progress) {
        }

        @Override
        public void error(String msg) {
            if (task != download) return;
            task = null;
            ApiCallback.post(requestId, currentId, () -> error.accept(new IOException(msg)));
        }

        @Override
        public void success(File file) {
            if (task != download) return;
            task = null;
            if (item.isZip() || isZipPayload(file)) Task.execute(() -> unzip(requestId, currentId, item, file, success));
            else if (isGzipPayload(file)) Task.execute(() -> gunzip(requestId, currentId, item, file, success, error));
            else complete(requestId, currentId, item, file, success);
        }
    }

    /** OpenSubtitles' legacy links serve a plain gzip file, whichever name it has. */
    private static boolean isGzipPayload(File file) {
        try (FileInputStream input = new FileInputStream(file)) {
            byte[] magic = new byte[2];
            int read = input.read(magic);
            return read == 2 && (magic[0] & 0xff) == 0x1f && (magic[1] & 0xff) == 0x8b;
        } catch (Exception e) {
            return false;
        }
    }

    /** Expands a gzip payload under the original subtitle name and reports the file. */
    private void gunzip(int requestId, AtomicInteger currentId, SubtitleSearchItem item, File file,
                        Consumer<List<SubtitleSearchItem>> success, Consumer<Exception> error) {
        String name = item.getName().toLowerCase().endsWith(".gz")
                ? item.getName().substring(0, item.getName().length() - 3) : item.getName();
        File target = new File(file.getParentFile(), name);
        try (java.util.zip.GZIPInputStream input = new java.util.zip.GZIPInputStream(new FileInputStream(file));
             java.io.FileOutputStream output = new java.io.FileOutputStream(target)) {
            byte[] buffer = new byte[16384];
            int read;
            while ((read = input.read(buffer)) != -1) output.write(buffer, 0, read);
        } catch (Exception e) {
            ApiCallback.post(requestId, currentId, () -> error.accept(new IOException("Unable to unpack subtitle")));
            return;
        }
        SubtitleSearchItem local = SubtitleSearchItem.from(item.getId(), name, target.getAbsolutePath(), item.getLang());
        ApiCallback.post(requestId, currentId, () -> success.accept(List.of(local)));
    }

    /** Providers often serve archives without a .zip extension; trust the magic bytes. */
    private static boolean isZipPayload(File file) {
        try (FileInputStream input = new FileInputStream(file)) {
            byte[] magic = new byte[4];
            int read = input.read(magic);
            return read == 4 && magic[0] == 'P' && magic[1] == 'K';
        } catch (Exception e) {
            return false;
        }
    }
}
