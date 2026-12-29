package com.fongmi.android.tv.offline;

import android.net.Uri;

import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.TransferListener;
import androidx.media3.datasource.okhttp.OkHttpDataSource;

import com.github.catvod.net.OkHttp;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Network factory used by the offline {@code DownloadManager}.
 *
 * <p>The manager holds one upstream factory for every download, so the per-download headers are
 * applied by resolving them from {@link OfflineHeaderStore} at {@code open()} time and building a
 * fresh {@code OkHttpDataSource} with them set as default request properties.</p>
 */
public final class OfflineUpstreamFactory implements DataSource.Factory {

    private final List<TransferListener> listeners = new CopyOnWriteArrayList<>();

    @Override
    public DataSource createDataSource() {
        return new HeaderDataSource(listeners);
    }

    @Override
    public String toString() {
        return "OfflineUpstreamFactory";
    }

    private static final class HeaderDataSource implements DataSource {

        private final List<TransferListener> listeners;
        private DataSource delegate;

        private HeaderDataSource(List<TransferListener> listeners) {
            this.listeners = listeners;
        }

        private DataSource create(String url) {
            DataSource source = new OkHttpDataSource.Factory(OkHttp.player())
                    .setDefaultRequestProperties(OfflineHeaderStore.headersFor(url))
                    .createDataSource();
            for (TransferListener listener : listeners) source.addTransferListener(listener);
            return source;
        }

        @Override
        public void addTransferListener(TransferListener transferListener) {
            listeners.add(transferListener);
            if (delegate != null) delegate.addTransferListener(transferListener);
        }

        @Override
        public long open(DataSpec dataSpec) throws IOException {
            delegate = create(dataSpec.uri.toString());
            return delegate.open(dataSpec);
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            return delegate.read(buffer, offset, length);
        }

        @Override
        public Uri getUri() {
            return delegate == null ? null : delegate.getUri();
        }

        @Override
        public Map<String, List<String>> getResponseHeaders() {
            return delegate == null ? Collections.emptyMap() : delegate.getResponseHeaders();
        }

        @Override
        public void close() throws IOException {
            if (delegate != null) delegate.close();
        }
    }
}
