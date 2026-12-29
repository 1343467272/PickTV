package com.fongmi.android.tv.api;

import com.fongmi.android.tv.api.subtitle.AssrtProvider;
import com.fongmi.android.tv.api.subtitle.JimakuProvider;
import com.fongmi.android.tv.api.subtitle.OpenSubtitlesProvider;
import com.fongmi.android.tv.api.subtitle.OpenSubtitlesXmlRpcProvider;
import com.fongmi.android.tv.api.subtitle.SubdlProvider;
import com.fongmi.android.tv.api.subtitle.SubtitleProvider;
import com.fongmi.android.tv.bean.SubtitleSearchItem;
import com.fongmi.android.tv.bean.SubtitleSearchPage;
import com.fongmi.android.tv.setting.SubtitleSetting;
import com.github.catvod.net.OkHttp;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Registry of the online subtitle sources. The search dialog only talks to the
 * active provider, so adding a source never changes the dialog flow.
 */
public class SubtitleApi {

    private static final List<SubtitleProvider> PROVIDERS = List.of(
            new AssrtProvider(),
            new OpenSubtitlesProvider(),
            new SubdlProvider(),
            new JimakuProvider(),
            new OpenSubtitlesXmlRpcProvider());

    private static final AtomicInteger REQUEST_ID = new AtomicInteger();

    private SubtitleApi() {
    }

    public static List<SubtitleProvider> providers() {
        return PROVIDERS;
    }

    public static SubtitleProvider active() {
        String id = SubtitleSetting.getSource();
        for (SubtitleProvider provider : PROVIDERS) if (provider.id().equals(id)) return provider;
        return PROVIDERS.get(0);
    }

    public static void setActive(String id) {
        SubtitleSetting.putSource(id);
    }

    /** True when the active source is ready to search. */
    public static boolean hasToken() {
        return active().isConfigured();
    }

    /** Results per page of the active source, used for paging. */
    public static int pageSize() {
        return active().pageSize();
    }

    /** Starts a request and returns its id; also cancels whatever was running before. */
    public static int begin() {
        cancel();
        return REQUEST_ID.get();
    }

    public static AtomicInteger requestId() {
        return REQUEST_ID;
    }

    public static void search(String keyword, int pos, Consumer<SubtitleSearchPage> success, Consumer<Exception> error) {
        active().search(keyword, pos, success, error);
    }

    public static void detail(SubtitleSearchItem item, Consumer<List<SubtitleSearchItem>> success, Consumer<Exception> error) {
        active().detail(item, success, error);
    }

    public static void loadSubtitle(SubtitleSearchItem item, Consumer<List<SubtitleSearchItem>> success, Consumer<Exception> error) {
        active().download(item, success, error);
    }

    public static void cancel() {
        REQUEST_ID.incrementAndGet();
        for (SubtitleProvider provider : PROVIDERS) {
            OkHttp.cancel(provider.id());
            provider.cancel();
        }
    }
}
