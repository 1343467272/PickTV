package com.fongmi.android.tv.api.subtitle;

import android.text.TextUtils;

import com.fongmi.android.tv.api.SubtitleApi;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.bean.SubdlResponse;
import com.fongmi.android.tv.bean.SubtitleSearchItem;
import com.fongmi.android.tv.bean.SubtitleSearchPage;
import com.fongmi.android.tv.impl.ApiCallback;
import com.fongmi.android.tv.setting.SubtitleSetting;
import com.fongmi.android.tv.utils.ResUtil;
import com.github.catvod.net.OkHttp;
import com.github.catvod.utils.Trans;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/** Online subtitle search backed by the SubDL API (api.subdl.com). */
public final class SubdlProvider implements SubtitleProvider {

    private static final String ID = "subdl";
    private static final String SEARCH_URL = "https://api.subdl.com/api/v1/subtitles";
    private static final String DOWNLOAD_HOST = "https://dl.subdl.com";
    private static final int PAGE_SIZE = 30;

    private final SubtitleFetch fetch = new SubtitleFetch();

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String label() {
        return "SubDL";
    }

    @Override
    public boolean needsKey() {
        return true;
    }

    @Override
    public boolean isConfigured() {
        return !TextUtils.isEmpty(SubtitleSetting.getSubdlKey());
    }

    @Override
    public String keyUrl() {
        return "https://subdl.com";
    }

    @Override
    public int pageSize() {
        return PAGE_SIZE;
    }

    @Override
    public void search(String keyword, int pos, Consumer<SubtitleSearchPage> success, Consumer<Exception> error) {
        int requestId = SubtitleApi.begin();
        OkHttp.newCall(searchUrl(SubtitleSetting.getSubdlKey(), keyword, pos), ID).enqueue(new ApiCallback<>(requestId, SubtitleApi.requestId(),
                response -> parse(SubtitleHttp.read(response)), success, error));
    }

    @Override
    public void detail(SubtitleSearchItem item, Consumer<List<SubtitleSearchItem>> success, Consumer<Exception> error) {
        // SubDL search results already carry their download url.
        int requestId = SubtitleApi.begin();
        if (item.getUrl().isEmpty()) {
            ApiCallback.post(requestId, SubtitleApi.requestId(), () -> error.accept(new IOException(ResUtil.getString(R.string.error_empty))));
            return;
        }
        ApiCallback.post(requestId, SubtitleApi.requestId(), () -> success.accept(List.of(item)));
    }

    @Override
    public void download(SubtitleSearchItem item, Consumer<List<SubtitleSearchItem>> success, Consumer<Exception> error) {
        int requestId = SubtitleApi.begin();
        fetch.load(ID, item, requestId, SubtitleApi.requestId(), Map.of(), success, error);
    }

    @Override
    public void cancel() {
        fetch.cancel();
    }

    static String searchUrl(String apiKey, String keyword, int pos) {
        okhttp3.HttpUrl.Builder builder = Objects.requireNonNull(okhttp3.HttpUrl.parse(SEARCH_URL)).newBuilder();
        builder.addQueryParameter("api_key", apiKey);
        builder.addQueryParameter("film_name", Trans.t2s(keyword));
        builder.addQueryParameter("subs_per_page", String.valueOf(PAGE_SIZE));
        builder.addQueryParameter("page", String.valueOf(Math.max(1, pos / PAGE_SIZE + 1)));
        return builder.build().toString();
    }

    static String downloadUrl(String relative) {
        if (relative == null || relative.trim().isEmpty()) return "";
        if (relative.startsWith("http")) return relative;
        return relative.startsWith("/") ? DOWNLOAD_HOST + relative : DOWNLOAD_HOST + "/" + relative;
    }

    static SubtitleSearchPage parse(String text) throws IOException {
        return parse(text, com.fongmi.android.tv.App.gson());
    }

    static SubtitleSearchPage parse(String text, com.google.gson.Gson gson) throws IOException {
        SubdlResponse response = SubdlResponse.from(text, gson);
        String error = response.getError();
        if (error != null && !error.isEmpty()) throw new IOException(error);
        List<SubtitleSearchItem> items = new ArrayList<>();
        for (SubdlResponse.Subtitle subtitle : response.getSubtitles()) {
            String url = downloadUrl(subtitle.getUrl());
            if (url.isEmpty() || !com.fongmi.android.tv.utils.SubtitleArchive.isSupported(subtitle.getName(), url)) continue;
            items.add(SubtitleSearchItem.from(0, subtitle.getName(), url, subtitle.getLanguage()));
        }
        return SubtitleSearchPage.from(items, response.getSubtitles().size());
    }
}