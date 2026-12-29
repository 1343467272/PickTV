package com.fongmi.android.tv.api.subtitle;

import android.text.TextUtils;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.api.SubtitleApi;
import com.fongmi.android.tv.bean.JimakuResponse;
import com.fongmi.android.tv.bean.SubtitleSearchItem;
import com.fongmi.android.tv.bean.SubtitleSearchPage;
import com.fongmi.android.tv.impl.ApiCallback;
import com.fongmi.android.tv.setting.SubtitleSetting;
import com.fongmi.android.tv.utils.ResUtil;
import com.fongmi.android.tv.R;
import com.github.catvod.net.OkHttp;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Online subtitle search backed by the Jimaku API (jimaku.cc). Jimaku indexes anime
 * entries; both its search and its file download expect the api key as a bearer token.
 * A search returns the whole result set at once, so no paging is performed.
 */
public final class JimakuProvider implements SubtitleProvider {

    private static final String ID = "jimaku";
    private static final String API = "https://jimaku.cc/api";
    private static final String SEARCH_URL = API + "/entries/search";
    /** Jimaku has no paging: report a page size that no query reaches. */
    private static final int PAGE_SIZE = 100;

    private final SubtitleFetch fetch = new SubtitleFetch();

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String label() {
        return "Jimaku";
    }

    @Override
    public boolean needsKey() {
        return true;
    }

    @Override
    public boolean isConfigured() {
        return !TextUtils.isEmpty(SubtitleSetting.getJimakuKey());
    }

    @Override
    public String keyUrl() {
        return "https://jimaku.cc";
    }

    @Override
    public int pageSize() {
        return PAGE_SIZE;
    }

    @Override
    public void search(String keyword, int pos, Consumer<SubtitleSearchPage> success, Consumer<Exception> error) {
        int requestId = SubtitleApi.begin();
        if (pos > 0) {
            // Everything is returned by the first page.
            ApiCallback.post(requestId, SubtitleApi.requestId(), () -> success.accept(SubtitleSearchPage.from(List.of(), 0)));
            return;
        }
        OkHttp.newCall(searchUrl(keyword), headers()).enqueue(new ApiCallback<>(requestId, SubtitleApi.requestId(),
                response -> parseEntries(SubtitleHttp.read(response)), success, error));
    }

    @Override
    public void detail(SubtitleSearchItem item, Consumer<List<SubtitleSearchItem>> success, Consumer<Exception> error) {
        int requestId = SubtitleApi.begin();
        OkHttp.newCall(filesUrl(item.getId()), headers()).enqueue(new ApiCallback<>(requestId, SubtitleApi.requestId(),
                response -> parseFiles(SubtitleHttp.read(response)), success, error));
    }

    @Override
    public void download(SubtitleSearchItem item, Consumer<List<SubtitleSearchItem>> success, Consumer<Exception> error) {
        int requestId = SubtitleApi.begin();
        // Jimaku file links need the same bearer token as the api calls.
        fetch.load(ID, item, requestId, SubtitleApi.requestId(), headers(), success, error);
    }

    @Override
    public void cancel() {
        fetch.cancel();
    }

    static String searchUrl(String keyword) {
        return java.util.Objects.requireNonNull(okhttp3.HttpUrl.parse(SEARCH_URL)).newBuilder()
                .addQueryParameter("query", keyword)
                .build().toString();
    }

    static String filesUrl(long entryId) {
        return API + "/entries/" + entryId + "/files";
    }

    /**
     * Jimaku answers a rejected request with an error object instead of an array; without
     * this the provider would silently report "no results" for a wrong key.
     */
    static void throwIfError(String text) throws IOException {
        if (text == null || text.trim().isEmpty()) return;
        try {
            com.google.gson.JsonElement root = com.google.gson.JsonParser.parseString(text);
            if (!root.isJsonObject()) return;
            com.google.gson.JsonObject object = root.getAsJsonObject();
            for (String key : new String[]{"error", "message"}) {
                com.google.gson.JsonElement value = object.get(key);
                if (value == null || !value.isJsonPrimitive()) continue;
                String message = value.getAsString().trim();
                if (!message.isEmpty()) throw new IOException(message);
            }
        } catch (IOException e) {
            throw e;
        } catch (Exception ignored) {
            // Not JSON, or not an error object: keep the tolerant array parsing below.
        }
    }

    static Map<String, String> authorization(String key) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Authorization", key);
        headers.put("Accept", "application/json");
        return headers;
    }

    private Map<String, String> headers() {
        return authorization(SubtitleSetting.getJimakuKey());
    }

    static SubtitleSearchPage parseEntries(String text) throws IOException {
        return parseEntries(text, App.gson());
    }

    static SubtitleSearchPage parseEntries(String text, com.google.gson.Gson gson) throws IOException {
        throwIfError(text);
        List<SubtitleSearchItem> items = new ArrayList<>();
        for (JimakuResponse.Entry entry : JimakuResponse.entries(text, gson)) {
            if (entry.getId() <= 0 || entry.getId() > Integer.MAX_VALUE) continue;
            String name = entry.getName();
            if (name.isEmpty()) continue;
            items.add(SubtitleSearchItem.from((int) entry.getId(), name, "", "ja"));
        }
        return SubtitleSearchPage.from(items, items.size());
    }

    static List<SubtitleSearchItem> parseFiles(String text) throws IOException {
        return parseFiles(text, App.gson());
    }

    static List<SubtitleSearchItem> parseFiles(String text, com.google.gson.Gson gson) throws IOException {
        throwIfError(text);
        List<SubtitleSearchItem> items = new ArrayList<>();
        for (JimakuResponse.File file : JimakuResponse.files(text, gson)) {
            String url = file.getUrl();
            if (url.isEmpty()) continue;
            String name = file.getName().isEmpty() ? url.substring(url.lastIndexOf('/') + 1) : file.getName();
            items.add(SubtitleSearchItem.from(0, name, url, "ja"));
        }
        // An empty list is reported by the dialog as "no subtitle found".
        return items;
    }
}