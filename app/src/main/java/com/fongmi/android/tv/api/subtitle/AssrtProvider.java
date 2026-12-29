package com.fongmi.android.tv.api.subtitle;

import android.text.TextUtils;

import com.fongmi.android.tv.api.SubtitleApi;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.bean.AssrtResponse;
import com.fongmi.android.tv.bean.SubtitleSearchItem;
import com.fongmi.android.tv.bean.SubtitleSearchPage;
import com.fongmi.android.tv.impl.ApiCallback;
import com.fongmi.android.tv.setting.SubtitleSetting;
import com.fongmi.android.tv.utils.ResUtil;
import com.fongmi.android.tv.utils.SubtitleArchive;
import com.github.catvod.net.OkHttp;
import com.github.catvod.utils.Trans;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

import okhttp3.Call;

/** Online subtitle search backed by the assrt.net v1 API. */
public final class AssrtProvider implements SubtitleProvider {

    private static final String ID = "assrt";
    private static final String SEARCH_URL = "https://api.assrt.net/v1/sub/search";
    private static final String DETAIL_URL = "https://api.assrt.net/v1/sub/detail";
    private static final int PAGE_SIZE = 15;

    private final SubtitleFetch fetch = new SubtitleFetch();

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String label() {
        return "assrt.net";
    }

    @Override
    public boolean needsKey() {
        return true;
    }

    @Override
    public boolean isConfigured() {
        return !TextUtils.isEmpty(SubtitleSetting.getProviderKey(ID));
    }

    @Override
    public String keyUrl() {
        return "https://assrt.net";
    }

    @Override
    public int pageSize() {
        return PAGE_SIZE;
    }

    @Override
    public void search(String keyword, int pos, Consumer<SubtitleSearchPage> success, Consumer<Exception> error) {
        int requestId = SubtitleApi.begin();
        newSearchCall(keyword, pos).enqueue(new ApiCallback<>(requestId, SubtitleApi.requestId(),
                response -> parseSearch(SubtitleHttp.read(response)), success, error));
    }

    @Override
    public void detail(SubtitleSearchItem item, Consumer<List<SubtitleSearchItem>> success, Consumer<Exception> error) {
        int requestId = SubtitleApi.begin();
        newDetailCall(item.getId()).enqueue(new ApiCallback<>(requestId, SubtitleApi.requestId(),
                response -> parseDetail(SubtitleHttp.read(response)), success, error));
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

    private static Call newSearchCall(String keyword, int pos) {
        HttpUrlBuilder builder = HttpUrlBuilder.of(SEARCH_URL);
        builder.add("q", Trans.t2s(keyword));
        builder.add("cnt", String.valueOf(PAGE_SIZE));
        builder.add("pos", String.valueOf(pos));
        builder.add("filelist", "1");
        return OkHttp.newCall(builder.build(), ID);
    }

    private static Call newDetailCall(int id) {
        HttpUrlBuilder builder = HttpUrlBuilder.of(DETAIL_URL);
        builder.add("id", String.valueOf(id));
        return OkHttp.newCall(builder.build(), ID);
    }

    private static SubtitleSearchPage parseSearch(String text) throws IOException {
        List<AssrtResponse.Subtitle> subtitles = parse(text).getSubtitles();
        List<SubtitleSearchItem> items = new ArrayList<>();
        for (AssrtResponse.Subtitle subtitle : subtitles) {
            SubtitleSearchItem item = mapSearchItem(subtitle);
            if (item != null) items.add(item);
        }
        return SubtitleSearchPage.from(items, subtitles.size());
    }

    private static List<SubtitleSearchItem> parseDetail(String text) throws IOException {
        List<SubtitleSearchItem> items = new ArrayList<>();
        for (AssrtResponse.Subtitle subtitle : parse(text).getSubtitles()) items.addAll(mapDetailItems(subtitle));
        if (items.isEmpty()) throw new IOException(ResUtil.getString(R.string.error_empty));
        return items;
    }

    private static AssrtResponse parse(String text) throws IOException {
        AssrtResponse response = AssrtResponse.from(text);
        String error = response.getError();
        if (!TextUtils.isEmpty(error)) throw new IOException(error);
        return response;
    }

    private static SubtitleSearchItem mapSearchItem(AssrtResponse.Subtitle subtitle) {
        int id = subtitle.getId();
        if (id <= 0 || !hasSearchFiles(subtitle)) return null;
        String name = first(subtitle.getNativeName(), subtitle.getTitle(), subtitle.getFileName(), subtitle.getVideoName());
        return SubtitleSearchItem.from(id, name, "", subtitle.getLanguage());
    }

    private static List<SubtitleSearchItem> mapDetailItems(AssrtResponse.Subtitle subtitle) {
        List<SubtitleSearchItem> items = new ArrayList<>();
        String name = first(subtitle.getFileName(), subtitle.getNativeName(), subtitle.getTitle(), subtitle.getVideoName());
        for (AssrtResponse.SubtitleFile file : subtitle.getFiles()) addDetailFile(items, subtitle, file, name);
        if (items.isEmpty()) addDetailItem(items, subtitle, name, subtitle.getUrl());
        return items;
    }

    private static void addDetailFile(List<SubtitleSearchItem> items, AssrtResponse.Subtitle subtitle,
                                      AssrtResponse.SubtitleFile file, String fallbackName) {
        if (TextUtils.isEmpty(file.getUrl())) return;
        addDetailItem(items, subtitle, first(file.getName(), fallbackName), file.getUrl());
    }

    private static void addDetailItem(List<SubtitleSearchItem> items, AssrtResponse.Subtitle subtitle, String name, String url) {
        if (!SubtitleArchive.isSupported(name, url)) return;
        items.add(SubtitleSearchItem.from(subtitle.getId(), name, url, subtitle.getLanguage()));
    }

    private static boolean hasSearchFiles(AssrtResponse.Subtitle subtitle) {
        if (!subtitle.hasFileList()) return true;
        for (AssrtResponse.SubtitleFile file : subtitle.getFiles()) if (SubtitleArchive.isSupported(file.getName(), "")) return true;
        return false;
    }

    private static String first(String... values) {
        for (String value : values) if (!TextUtils.isEmpty(value)) return value;
        return "";
    }

    /** Small builder so the token query parameter is always present. */
    private record HttpUrlBuilder(okhttp3.HttpUrl.Builder delegate) {

        static HttpUrlBuilder of(String url) {
            return new HttpUrlBuilder(Objects.requireNonNull(okhttp3.HttpUrl.parse(url)).newBuilder()
                    .addQueryParameter("token", SubtitleSetting.getEffectiveToken()));
        }

        void add(String name, String value) {
            delegate.addQueryParameter(name, value);
        }

        String build() {
            return delegate.build().toString();
        }
    }
}