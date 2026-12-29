package com.fongmi.android.tv.api.subtitle;

import com.fongmi.android.tv.bean.SubtitleSearchItem;
import com.fongmi.android.tv.bean.SubtitleSearchPage;

import java.util.List;
import java.util.function.Consumer;

/** One online subtitle source, mapped onto the shared SubtitleSearchItem model. */
public interface SubtitleProvider {

    /** Stable id: OkHttp cancellation tag and the persisted source selection. */
    String id();

    /** Display name for the source selector. */
    String label();

    /** True when the source needs a user supplied key/token. */
    boolean needsKey();

    /** True when the source is ready to search (key present, or no key needed). */
    boolean isConfigured();

    /** Page the user visits to obtain a key; empty when no key is needed. */
    String keyUrl();

    /** Results per page; the dialog uses it to decide whether another page exists. */
    int pageSize();

    void search(String keyword, int pos, Consumer<SubtitleSearchPage> success, Consumer<Exception> error);

    /** Expands a result into downloadable files (assrt) or resolves a download link (OpenSubtitles). */
    void detail(SubtitleSearchItem item, Consumer<List<SubtitleSearchItem>> success, Consumer<Exception> error);

    void download(SubtitleSearchItem item, Consumer<List<SubtitleSearchItem>> success, Consumer<Exception> error);

    /** Cancels in-flight downloads; searches are cancelled centrally by OkHttp tag. */
    default void cancel() {
    }
}
