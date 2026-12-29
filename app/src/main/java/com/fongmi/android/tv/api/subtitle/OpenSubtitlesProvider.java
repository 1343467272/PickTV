package com.fongmi.android.tv.api.subtitle;

import android.text.TextUtils;

import com.fongmi.android.tv.api.SubtitleApi;
import com.fongmi.android.tv.App;
import com.fongmi.android.tv.BuildConfig;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.bean.OpenSubtitlesResponse;
import com.fongmi.android.tv.bean.SubtitleSearchItem;
import com.fongmi.android.tv.bean.SubtitleSearchPage;
import com.fongmi.android.tv.impl.ApiCallback;
import com.fongmi.android.tv.setting.SubtitleSetting;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.ResUtil;
import com.github.catvod.net.OkHttp;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

import okhttp3.MediaType;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * Online subtitle search backed by the OpenSubtitles REST API (api.opensubtitles.com/api/v1).
 * Search results carry a file id; resolving one exchanges it for a short lived download link.
 * The free tier allows a handful of downloads per day, reported by the API as "remaining".
 */
public final class OpenSubtitlesProvider implements SubtitleProvider {

    private static final String ID = "opensubtitles";
    private static final String API = "https://api.opensubtitles.com/api/v1";
    private static final String SEARCH_URL = API + "/subtitles";
    private static final String DOWNLOAD_URL = API + "/download";
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    private static final int PAGE_SIZE = 20;

    private final SubtitleFetch fetch = new SubtitleFetch();

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String label() {
        return "OpenSubtitles";
    }

    @Override
    public boolean needsKey() {
        return true;
    }

    @Override
    public boolean isConfigured() {
        return !TextUtils.isEmpty(SubtitleSetting.getOpenSubtitlesKey());
    }

    @Override
    public String keyUrl() {
        return "https://www.opensubtitles.com/en/users/sign_up";
    }

    @Override
    public int pageSize() {
        return PAGE_SIZE;
    }

    @Override
    public void search(String keyword, int pos, Consumer<SubtitleSearchPage> success, Consumer<Exception> error) {
        int requestId = SubtitleApi.begin();
        OkHttp.newCall(searchUrl(keyword, pos), headers()).enqueue(new ApiCallback<>(requestId, SubtitleApi.requestId(),
                response -> parse(SubtitleHttp.read(response)), success, error));
    }

    @Override
    public void detail(SubtitleSearchItem item, Consumer<List<SubtitleSearchItem>> success, Consumer<Exception> error) {
        int requestId = SubtitleApi.begin();
        String payload = "{\"file_id\":" + item.getId() + "}";
        OkHttp.newCall(DOWNLOAD_URL, headers(), RequestBody.create(payload, JSON))
                .enqueue(new ApiCallback<>(requestId, SubtitleApi.requestId(), response -> link(item, response), success, error));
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

    private List<SubtitleSearchItem> link(SubtitleSearchItem item, Response response) throws Exception {
        OpenSubtitlesResponse.Download download = OpenSubtitlesResponse.Download.from(SubtitleHttp.read(response));
        if (download.getLink().isEmpty()) {
            throw new IOException(download.getError().isEmpty() ? ResUtil.getString(R.string.error_empty) : download.getError());
        }
        int remaining = download.getRemaining();
        if (remaining >= 0 && remaining <= 1) {
            App.post(() -> Notify.show(ResUtil.getString(R.string.subtitle_opensubtitles_quota, remaining)));
        }
        String name = download.getFileName().isEmpty() ? item.getName() : download.getFileName();
        return List.of(SubtitleSearchItem.from(item.getId(), name, download.getLink(), item.getLang()));
    }

    private static Map<String, String> headers() {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Api-Key", SubtitleSetting.getOpenSubtitlesKey());
        headers.put("User-Agent", "PickTV v" + BuildConfig.VERSION_NAME);
        headers.put("Accept", "application/json");
        return headers;
    }

    /**
     * The OpenSubtitles gateway normalises non alphabetical parameters and a page=1
     * parameter with a 301 redirect, so the canonical form is built directly and the
     * page parameter is only added from the second page on.
     */
    static String searchUrl(String keyword, int pos) {
        int page = Math.max(1, pos / PAGE_SIZE + 1);
        okhttp3.HttpUrl.Builder builder = Objects.requireNonNull(okhttp3.HttpUrl.parse(SEARCH_URL)).newBuilder();
        builder.addQueryParameter("order_by", "download_count");
        builder.addQueryParameter("per_page", String.valueOf(PAGE_SIZE));
        if (page > 1) builder.addQueryParameter("page", String.valueOf(page));
        builder.addQueryParameter("query", keyword);
        return builder.build().toString();
    }

    static SubtitleSearchPage parse(String text) throws IOException {
        return parse(text, App.gson());
    }

    static SubtitleSearchPage parse(String text, com.google.gson.Gson gson) throws IOException {
        OpenSubtitlesResponse response = OpenSubtitlesResponse.from(text, gson);
        String error = response.getError();
        if (error != null && !error.isEmpty()) throw new IOException(error);
        List<SubtitleSearchItem> items = new ArrayList<>();
        for (OpenSubtitlesResponse.Item item : response.getItems()) {
            long fileId = item.getFileId();
            if (fileId <= 0 || fileId > Integer.MAX_VALUE) continue;
            items.add(SubtitleSearchItem.from((int) fileId, item.getName(), "", item.getLanguage()));
        }
        return SubtitleSearchPage.from(items, response.getItems().size());
    }
}