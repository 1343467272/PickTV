package com.fongmi.android.tv.api.subtitle;

import com.fongmi.android.tv.BuildConfig;
import com.fongmi.android.tv.api.SubtitleApi;
import com.fongmi.android.tv.bean.SubtitleSearchItem;
import com.fongmi.android.tv.bean.SubtitleSearchPage;
import com.fongmi.android.tv.impl.ApiCallback;
import com.fongmi.android.tv.utils.Task;
import com.github.catvod.utils.Path;
import com.github.catvod.utils.Util;
import com.github.catvod.net.OkHttp;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import okhttp3.MediaType;
import okhttp3.RequestBody;

/**
 * Keyless online subtitle search backed by OpenSubtitles' legacy XML-RPC endpoint. It is the
 * source that needs no account at all: a login with empty credentials returns a token, search
 * results already carry a public download link (served gzipped), so applying a subtitle never
 * consumes the REST api key quota.
 */
public final class OpenSubtitlesXmlRpcProvider implements SubtitleProvider {

    private static final String ID = "opensubtitles-xmlrpc";
    private static final String ENDPOINT = "https://api.opensubtitles.org/xml-rpc";
    private static final String LANGUAGE = "en";
    private static final MediaType XML = MediaType.get("text/xml; charset=utf-8");
    private static final int PAGE_SIZE = 30;

    private final SubtitleFetch fetch = new SubtitleFetch();
    private volatile String token = "";

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String label() {
        return "OpenSubtitles (XML-RPC)";
    }

    @Override
    public boolean needsKey() {
        return false;
    }

    @Override
    public boolean isConfigured() {
        return true;
    }

    @Override
    public String keyUrl() {
        return "";
    }

    @Override
    public int pageSize() {
        return PAGE_SIZE;
    }

    @Override
    public void search(String keyword, int pos, Consumer<SubtitleSearchPage> success, Consumer<Exception> error) {
        int requestId = SubtitleApi.begin();
        if (pos > 0) {
            // The legacy search returns its whole result list in one response.
            ApiCallback.post(requestId, SubtitleApi.requestId(), () -> success.accept(SubtitleSearchPage.from(List.of(), 0)));
            return;
        }
        withToken(requestId, value -> OkHttp.newCall(ENDPOINT, headers(), request(searchBody(value, keyword)))
                .enqueue(new ApiCallback<>(requestId, SubtitleApi.requestId(),
                        response -> parseSearch(SubtitleHttp.read(response)), success, error)), error);
    }

    /**
     * The search response only describes the files: the legacy endpoint hands the subtitle
     * itself out of DownloadSubtitles, base64 encoded gzip, so the tap resolves and unpacks it.
     */
    @Override
    public void detail(SubtitleSearchItem item, Consumer<List<SubtitleSearchItem>> success, Consumer<Exception> error) {
        int requestId = SubtitleApi.begin();
        if (!item.getUrl().isEmpty()) {
            ApiCallback.post(requestId, SubtitleApi.requestId(), () -> success.accept(List.of(item)));
            return;
        }
        if (item.getId() <= 0) {
            ApiCallback.post(requestId, SubtitleApi.requestId(), () -> error.accept(new IOException("No subtitle file id")));
            return;
        }
        withToken(requestId, value -> OkHttp.newCall(ENDPOINT, headers(), request(downloadBody(value, item.getId())))
                .enqueue(new ApiCallback<>(requestId, SubtitleApi.requestId(),
                        response -> payload(SubtitleHttp.read(response)),
                        base64 -> store(requestId, item, base64, success, error), error)), error);
    }

    /** Writes the decoded payload into the subtitle cache and reports the local file. */
    private void store(int requestId, SubtitleSearchItem item, String base64,
                       Consumer<List<SubtitleSearchItem>> success, Consumer<Exception> error) {
        Task.execute(() -> {
            try {
                String name = fileName(item);
                File dir = Path.cache("subtitle/" + Util.md5(String.valueOf(item.getId())));
                if (!dir.isDirectory()) dir.mkdirs();
                File file = Path.create(new File(dir, name));
                try (java.io.FileOutputStream output = new java.io.FileOutputStream(file)) {
                    output.write(decode(base64));
                }
                SubtitleSearchItem local = SubtitleSearchItem.from(item.getId(), name, file.getAbsolutePath(), item.getLang());
                ApiCallback.post(requestId, SubtitleApi.requestId(), () -> success.accept(List.of(local)));
            } catch (Exception e) {
                ApiCallback.post(requestId, SubtitleApi.requestId(), () -> error.accept(new IOException("Unable to save subtitle")));
            }
        });
    }

    static String fileName(SubtitleSearchItem item) {
        String name = item.getName();
        if (name == null || name.trim().isEmpty()) return "subtitle-" + item.getId() + ".srt";
        return name.trim();
    }

    /** DownloadSubtitles answers with a base64 gzip payload in its data member. */
    static String payload(String xml) throws IOException {
        String status = XmlRpc.member(xml, "status");
        if (!isBlank(status) && !status.startsWith("200")) throw new IOException(status);
        for (Map<String, String> record : XmlRpc.dataStructs(xml)) {
            String data = record.get("data");
            if (!isBlank(data)) return data;
        }
        throw new IOException("Empty subtitle payload");
    }

    /** Decodes the payload and expands it when it is gzipped. */
    static byte[] decode(String base64) throws IOException {
        okio.ByteString bytes = okio.ByteString.decodeBase64(base64);
        if (bytes == null) throw new IOException("Unable to decode subtitle payload");
        byte[] raw = bytes.toByteArray();
        if (raw.length < 2 || (raw[0] & 0xff) != 0x1f || (raw[1] & 0xff) != 0x8b) return raw;
        try (java.util.zip.GZIPInputStream input = new java.util.zip.GZIPInputStream(new java.io.ByteArrayInputStream(raw));
             java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream()) {
            byte[] buffer = new byte[16384];
            int read;
            while ((read = input.read(buffer)) != -1) output.write(buffer, 0, read);
            return output.toByteArray();
        }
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

    /** Logs in lazily; the token is reused for the lifetime of the process. */
    private void withToken(int requestId, Consumer<String> action, Consumer<Exception> error) {
        String current = token;
        if (!isBlank(current)) {
            action.accept(current);
            return;
        }
        OkHttp.newCall(ENDPOINT, headers(), request(loginBody())).enqueue(new ApiCallback<>(requestId, SubtitleApi.requestId(),
                response -> tokenOf(SubtitleHttp.read(response)),
                value -> {
                    token = value;
                    action.accept(value);
                }, error));
    }

    private static RequestBody request(String body) {
        return RequestBody.create(body, XML);
    }

    private static Map<String, String> headers() {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("User-Agent", "PickTV v" + BuildConfig.VERSION_NAME);
        headers.put("Content-Type", "text/xml; charset=utf-8");
        return headers;
    }

    static String loginBody() {
        return XmlRpc.body("LogIn", XmlRpc.stringParam("") + XmlRpc.stringParam("") + XmlRpc.stringParam(LANGUAGE)
                + XmlRpc.stringParam("PickTV v" + BuildConfig.VERSION_NAME));
    }

    static String searchBody(String token, String keyword) {
        // "all" keeps every language visible; without a sublanguageid the legacy endpoint
        // answers with an empty result set.
        String criteria = "<param><value><array><data><value><struct>"
                + "<member><name>sublanguageid</name><value><string>all</string></value></member>"
                + "<member><name>query</name><value><string>" + XmlRpc.escape(keyword) + "</string></value></member>"
                + "</struct></value></data></array></value></param>";
        String options = "<param><value><struct>"
                + "<member><name>limit</name><value><int>" + PAGE_SIZE + "</int></value></member>"
                + "</struct></value></param>";
        return XmlRpc.body("SearchSubtitles", XmlRpc.stringParam(token) + criteria + options);
    }

    static String tokenOf(String xml) throws IOException {
        String status = XmlRpc.member(xml, "status");
        String value = XmlRpc.member(xml, "token");
        if (isBlank(value)) throw new IOException(isBlank(status) ? "OpenSubtitles login failed" : status);
        return value;
    }

    /**
     * Search results carry the file id and metadata; the legacy endpoint hands out the actual
     * download links only from DownloadSubtitles, so the id is kept for that second call.
     */
    static SubtitleSearchPage parseSearch(String xml) throws IOException {
        String status = XmlRpc.member(xml, "status");
        if (!isBlank(status) && !status.startsWith("200")) throw new IOException(status);
        List<SubtitleSearchItem> items = new ArrayList<>();
        for (Map<String, String> record : XmlRpc.dataStructs(xml)) {
            int fileId = intOf(record.get("IDSubtitleFile"));
            if (fileId <= 0) continue;
            String name = first(record.get("SubFileName"), record.get("MovieReleaseName"), record.get("MovieName"));
            if (isBlank(name)) name = String.valueOf(record.get("IDSubtitle"));
            String link = normalize(record.get("SubDownloadLink"));
            items.add(SubtitleSearchItem.from(fileId, name, link, record.get("SubLanguageID")));
        }
        return SubtitleSearchPage.from(items, items.size());
    }

    static String downloadBody(String token, int fileId) {
        return XmlRpc.body("DownloadSubtitles", XmlRpc.stringParam(token)
                + "<param><value><array><data><value><int>" + fileId + "</int></value></data></array></value></param>");
    }

    private static int intOf(String value) {
        if (isBlank(value)) return 0;
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** The legacy links are sometimes plain http; Android blocks cleartext by default. */
    static String normalize(String link) {
        if (isBlank(link)) return "";
        if (link.startsWith("http://")) return "https://" + link.substring("http://".length());
        return link;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static String first(String... values) {
        for (String value : values) if (!isBlank(value)) return value;
        return "";
    }

    static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }
}