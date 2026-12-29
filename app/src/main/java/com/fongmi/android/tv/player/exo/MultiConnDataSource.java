package com.fongmi.android.tv.player.exo;

import android.net.Uri;
import android.util.Log;

import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.datasource.TransferListener;

import com.fongmi.android.tv.setting.MultiConnSetting;

import java.io.IOException;
import java.io.InputStream;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Fetches one progressive media file over several byte-range connections and serves the bytes
 * back to the player in file order (多连接加速).
 *
 * <p>The player sees exactly the same single linear stream it would get from one connection;
 * only the transport differs. That is what keeps this safe: extractors, seeking and the cache
 * all keep working unchanged, and every fallback below simply hands the request to the ordinary
 * {@link HttpDataSource} instead.</p>
 *
 * <p>How it works: a ranged {@code bytes=0-0} probe checks that the server honours ranges and
 * reports the total size. When it does, {@code N} worker threads claim consecutive
 * {@value #CHUNK_SIZE}-byte chunks from a bounded ring and fill them in parallel, while the
 * reader drains the ring strictly in order — so the extra connections stay busy without ever
 * buffering more than {@code window * CHUNK_SIZE} bytes. The first chunk is streamed as it
 * arrives, so startup latency does not wait for a whole chunk.</p>
 *
 * <p>It stays on one connection when: the feature is off, the media item is a playlist/manifest
 * source (HLS/DASH are already segmented), the read carries an explicit length (a segment, a
 * download chunk, an extractor seek window), the probe is not a 206, the total size is unknown
 * or smaller than {@link MultiConnPolicy#MIN_PARALLEL_BYTES}, or fewer than two connections
 * would be useful.</p>
 */
public final class MultiConnDataSource implements HttpDataSource {

    private static final String TAG = "PickTVStream";
    private static final int CHUNK_SIZE = 1024 * 1024;
    private static final int READ_SIZE = 64 * 1024;

    private static final ExecutorService WORKERS = Executors.newCachedThreadPool(task -> {
        Thread thread = new Thread(task, "picktv-multiconn");
        thread.setDaemon(true);
        return thread;
    });

    private final HttpDataSource single;
    private final Supplier<Map<String, String>> defaultProperties;
    private final OkHttpClient client;
    private final boolean parallelAllowed;
    private final List<TransferListener> listeners = new CopyOnWriteArrayList<>();
    private final Map<String, String> requestProperties = new LinkedHashMap<>();

    /** Bumped by every close, so workers of an abandoned stream stop immediately. */
    private volatile int generation;
    private DataSpec dataSpec;
    private Uri uri;
    private Map<String, List<String>> responseHeaders = Collections.emptyMap();
    private int responseCode = -1;
    private ChunkQueue queue;
    private long readPosition;
    private long endPosition;
    private boolean delegateOpen;
    private boolean transferStarted;

    public MultiConnDataSource(HttpDataSource single, Supplier<Map<String, String>> defaultProperties, boolean parallelAllowed, OkHttpClient client) {
        this.single = single;
        this.defaultProperties = defaultProperties;
        this.parallelAllowed = parallelAllowed;
        this.client = client;
    }

    @Override
    public long open(DataSpec dataSpec) throws HttpDataSource.HttpDataSourceException {
        close();
        this.dataSpec = dataSpec;
        this.uri = dataSpec.uri;
        this.readPosition = dataSpec.position;
        this.endPosition = C.LENGTH_UNSET;
        this.responseCode = -1;
        final int current = ++generation;
        for (TransferListener listener : listeners) listener.onTransferInitializing(this, dataSpec, true);
        // Manifest sources (HLS/DASH) load many small segments at a high rate, so they stay
        // completely silent. Every other reason a candidate ends up on one connection is logged
        // once per open: that is what has to be diagnosable from a device log.
        if (!parallelAllowed) return openSingle(dataSpec);
        if (!MultiConnSetting.isEnabled()) return openSingle(dataSpec, "reason=disabled");
        if (dataSpec.httpMethod != DataSpec.HTTP_METHOD_GET) return openSingle(dataSpec, "reason=method=" + dataSpec.httpMethod);
        if (!MultiConnPolicy.isParallelCandidate(dataSpec.position, dataSpec.length)) return openSingle(dataSpec, "reason=explicit-length length=" + dataSpec.length + " position=" + dataSpec.position);
        Map<String, String> headers = buildHeaders(dataSpec, null);
        Probe probe = probe(headers);
        long total = probe == null ? -1 : probe.total;
        if (probe == null || !MultiConnPolicy.shouldParallelize(probe.code, total, dataSpec.position, probe.contentType)) {
            Log.i(TAG, "single-connection " + describe(probe) + " url=" + safeUrl());
            return openSingle(dataSpec);
        }
        int connections = MultiConnSetting.getConnections();
        int window = Math.max(3, connections + 1);
        long remaining = total - dataSpec.position;
        int workers = MultiConnPolicy.planSegmentCount(remaining, connections, MultiConnPolicy.MIN_SEGMENT_BYTES);
        if (workers < 2) {
            Log.i(TAG, "single-connection reason=short remaining=" + remaining + " url=" + safeUrl());
            return openSingle(dataSpec);
        }
        this.responseHeaders = probe.headers;
        this.responseCode = probe.code;
        this.endPosition = total;
        this.queue = new ChunkQueue(dataSpec.position, total, CHUNK_SIZE, window);
        Log.i(TAG, "multi-connection workers=" + workers + " window=" + window + " total=" + total + " start=" + dataSpec.position + " url=" + safeUrl());
        for (int i = 0; i < workers; i++) {
            final String url = dataSpec.uri.toString();
            WORKERS.execute(() -> work(current, url, headers));
        }
        transferStarted = true;
        for (TransferListener listener : listeners) listener.onTransferStart(this, dataSpec, true);
        return remaining;
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws HttpDataSource.HttpDataSourceException {
        if (!pipelineOpen()) {
            int read = single.read(buffer, offset, length);
            if (read > 0) for (TransferListener listener : listeners) listener.onBytesTransferred(this, dataSpec, true, read);
            return read;
        }
        if (length == 0) return 0;
        if (readPosition >= endPosition) return C.RESULT_END_OF_INPUT;
        int want = (int) Math.min(length, endPosition - readPosition);
        try {
            int read = queue.read(buffer, offset, want);
            if (read < 0) {
                readPosition = endPosition;
                return C.RESULT_END_OF_INPUT;
            }
            readPosition += read;
            for (TransferListener listener : listeners) listener.onBytesTransferred(this, dataSpec, true, read);
            return read;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw HttpDataSource.HttpDataSourceException.createForIOException(new IOException("Interrupted while reading"), dataSpec, HttpDataSource.HttpDataSourceException.TYPE_READ);
        } catch (IOException e) {
            throw HttpDataSource.HttpDataSourceException.createForIOException(e, dataSpec, HttpDataSource.HttpDataSourceException.TYPE_READ);
        }
    }

    @Override
    public void close() throws HttpDataSource.HttpDataSourceException {
        generation++;
        ChunkQueue current = queue;
        queue = null;
        if (current != null) current.abort();
        if (delegateOpen) {
            delegateOpen = false;
            single.close();
        }
        if (transferStarted) {
            transferStarted = false;
            for (TransferListener listener : listeners) listener.onTransferEnd(this, dataSpec, true);
        }
    }

    @Override
    public void addTransferListener(TransferListener transferListener) {
        // Not forwarded to the delegate: every mode reports its own transfers through this list,
        // otherwise the delegate path would report the same bytes twice.
        listeners.add(transferListener);
    }

    @Override
    public Uri getUri() {
        if (pipelineOpen()) return uri;
        return delegateOpen ? single.getUri() : uri;
    }

    @Override
    public Map<String, List<String>> getResponseHeaders() {
        if (delegateOpen) return single.getResponseHeaders();
        return responseHeaders;
    }

    @Override
    public int getResponseCode() {
        return delegateOpen ? single.getResponseCode() : responseCode;
    }

    @Override
    public void setRequestProperty(String name, String value) {
        requestProperties.put(name, value);
        single.setRequestProperty(name, value);
    }

    @Override
    public void clearRequestProperty(String name) {
        requestProperties.remove(name);
        single.clearRequestProperty(name);
    }

    @Override
    public void clearAllRequestProperties() {
        requestProperties.clear();
        single.clearAllRequestProperties();
    }

    private boolean pipelineOpen() {
        return queue != null;
    }

    private long openSingle(DataSpec spec) throws HttpDataSource.HttpDataSourceException {
        return openSingle(spec, null);
    }

    private long openSingle(DataSpec spec, @Nullable String reason) throws HttpDataSource.HttpDataSourceException {
        if (reason != null) Log.i(TAG, "single-connection " + reason + " url=" + safeUrl());
        long length;
        try {
            length = single.open(spec);
        } catch (IOException e) {
            throw HttpDataSource.HttpDataSourceException.createForIOException(e, spec, HttpDataSource.HttpDataSourceException.TYPE_OPEN);
        }
        delegateOpen = true;
        responseHeaders = single.getResponseHeaders();
        responseCode = single.getResponseCode();
        transferStarted = true;
        for (TransferListener listener : listeners) listener.onTransferStart(this, spec, true);
        return length;
    }

    @Nullable
    private Probe probe(Map<String, String> headers) {
        Call call = null;
        try {
            call = client.newCall(buildRequest(uri.toString(), withRange(headers, "bytes=0-0")));
            try (Response response = call.execute()) {
                long total = MultiConnPolicy.parseTotalLength(response.header("Content-Range"), response.header("Content-Length"));
                return new Probe(response.code(), total, response.header("Content-Type"), response.headers().toMultimap());
            }
        } catch (Throwable e) {
            Log.i(TAG, "probe failed " + e.getClass().getSimpleName() + " " + e.getMessage() + " url=" + safeUrl());
            if (call != null) call.cancel();
            return null;
        }
    }

    private void work(int gen, String url, Map<String, String> headers) {
        ChunkQueue current = queue;
        if (current == null) return;
        try {
            while (gen == generation) {
                long index = current.claim();
                if (index < 0) return;
                fetch(gen, current, index, url, headers);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException e) {
            if (gen == generation) current.fail(e);
        } catch (Throwable e) {
            if (gen == generation) current.fail(new IOException(e));
        }
    }

    private void fetch(int gen, ChunkQueue current, long index, String url, Map<String, String> headers) throws IOException, InterruptedException {
        long chunkStart = current.chunkStart(index);
        long chunkEnd = Math.min(chunkStart + CHUNK_SIZE, current.end());
        Slot slot = current.slot(index);
        slot.reset(index);
        Call call = client.newCall(buildRequest(url, withRange(headers, "bytes=" + chunkStart + "-" + (chunkEnd - 1))));
        slot.attach(call);
        try (Response response = call.execute()) {
            if (response.code() != 206) throw new IOException("unexpected HTTP " + response.code() + " for byte range");
            ResponseBody body = response.body();
            if (body == null) throw new IOException("empty body for byte range");
            InputStream input = body.byteStream();
            byte[] buffer = new byte[READ_SIZE];
            long position = chunkStart;
            while (position < chunkEnd) {
                if (gen != generation) return;
                int want = (int) Math.min(READ_SIZE, chunkEnd - position);
                int read = input.read(buffer, 0, want);
                if (read == -1) throw new IOException("byte range truncated at " + position + " of " + chunkEnd);
                slot.append(buffer, read);
                position += read;
            }
            slot.complete();
        }
    }

    private Map<String, String> buildHeaders(DataSpec spec, @Nullable String range) {
        Map<String, String> headers = new LinkedHashMap<>(defaultProperties.get());
        if (spec.httpRequestHeaders != null) headers.putAll(spec.httpRequestHeaders);
        headers.putAll(requestProperties);
        headers.put("Accept-Encoding", "identity");
        if (range != null) headers.put("Range", range);
        return headers;
    }

    private Map<String, String> withRange(Map<String, String> headers, String range) {
        Map<String, String> copy = new LinkedHashMap<>(headers);
        copy.put("Range", range);
        copy.put("Accept-Encoding", "identity");
        return copy;
    }

    private Request buildRequest(String url, Map<String, String> headers) {
        Request.Builder builder = new Request.Builder().url(url);
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) builder.header(entry.getKey(), entry.getValue());
        }
        return builder.build();
    }

    private String describe(@Nullable Probe probe) {
        if (probe == null) return "reason=probe-failed";
        return "reason=probe code=" + probe.code + " total=" + probe.total + " type=" + probe.contentType;
    }

    /** Logging never includes the query string: play URLs carry tokens. */
    private String safeUrl() {
        String url = uri == null ? "" : uri.toString();
        int cut = url.indexOf('?');
        return cut < 0 ? url : url.substring(0, cut) + "?…";
    }

    private record Probe(int code, long total, @Nullable String contentType, Map<String, List<String>> headers) {
    }

    /**
     * Bounded ring of chunks fetched out of order and consumed strictly in order.
     *
     * <p>A slot is reused only after its chunk has been fully read, so at most
     * {@code slots.length} unconsumed chunks exist — that bounds memory to
     * {@code slots.length * chunkSize} regardless of file size.</p>
     */
    static final class ChunkQueue {

        private final long start;
        private final long end;
        private final int chunkSize;
        private final Slot[] slots;
        private volatile boolean aborted;
        private IOException failure;
        private long claimed;
        private long consumed;
        private long chunkIndex;

        ChunkQueue(long start, long end, int chunkSize, int window) {
            this.start = start;
            this.end = end;
            this.chunkSize = chunkSize;
            this.slots = new Slot[window];
            for (int i = 0; i < window; i++) slots[i] = new Slot(chunkSize);
        }

        /** Claims the next chunk a worker should fetch, or {@code -1} when all chunks are taken. */
        synchronized long claim() throws InterruptedException {
            while (!aborted) {
                long next = claimed;
                if (chunkStart(next) >= end) return -1;
                if (next - consumed < slots.length) {
                    claimed = next + 1;
                    return next;
                }
                wait();
            }
            return -1;
        }

        int read(byte[] out, int offset, int max) throws IOException, InterruptedException {
            while (true) {
                if (aborted) return -1;
                long index = chunkIndex;
                if (chunkStart(index) >= end) return -1;
                int read = slots[(int) (index % slots.length)].readInto(out, offset, max, index);
                if (read >= 0) return read;
                synchronized (this) {
                    consumed = index + 1;
                    notifyAll();
                }
                chunkIndex = index + 1;
            }
        }

        void fail(IOException error) {
            synchronized (this) {
                if (failure == null) failure = error;
                aborted = true;
                notifyAll();
            }
            for (Slot slot : slots) slot.fail(error);
        }

        void abort() {
            synchronized (this) {
                aborted = true;
                notifyAll();
            }
            for (Slot slot : slots) slot.abort();
        }

        long chunkStart(long index) {
            return start + index * chunkSize;
        }

        long end() {
            return end;
        }

        Slot slot(long index) {
            return slots[(int) (index % slots.length)];
        }
    }

    /** One chunk-sized buffer, filled by a worker and drained by the reader. */
    static final class Slot {

        private final byte[] buffer;
        private long index = -1;
        private int filled;
        private int read;
        private boolean complete;
        private boolean aborted;
        private IOException failure;
        private Call call;

        Slot(int size) {
            this.buffer = new byte[size];
        }

        synchronized void reset(long chunkIndex) {
            // "aborted" is deliberately not cleared: once a stream is abandoned its slot stays dead,
            // so a worker that claims a chunk late can never start a fetch nobody will read.
            this.index = chunkIndex;
            this.filled = 0;
            this.read = 0;
            this.complete = false;
            this.failure = null;
            notifyAll();
        }

        synchronized void attach(Call call) {
            this.call = call;
            if (aborted) call.cancel();
        }

        synchronized void append(byte[] data, int length) throws IOException, InterruptedException {
            while (filled + length > buffer.length && !aborted) wait();
            if (aborted) throw new IOException("aborted");
            System.arraycopy(data, 0, buffer, filled, length);
            filled += length;
            notifyAll();
        }

        synchronized void complete() {
            complete = true;
            notifyAll();
        }

        synchronized void fail(IOException error) {
            if (failure == null) failure = error;
            complete = true;
            notifyAll();
        }

        synchronized void abort() {
            aborted = true;
            complete = true;
            if (call != null) call.cancel();
            notifyAll();
        }

        synchronized int readInto(byte[] out, int offset, int max, long chunkIndex) throws IOException, InterruptedException {
            while (index != chunkIndex && !aborted) wait();
            while (true) {
                if (aborted) return -1;
                if (failure != null) throw failure;
                if (read < filled) {
                    int copy = Math.min(Math.min(max, filled - read), buffer.length - read);
                    System.arraycopy(buffer, read, out, offset, copy);
                    read += copy;
                    notifyAll();
                    return copy;
                }
                if (complete) return -1;
                wait();
            }
        }
    }
}
