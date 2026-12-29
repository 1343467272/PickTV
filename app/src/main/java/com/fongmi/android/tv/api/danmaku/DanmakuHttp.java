package com.fongmi.android.tv.api.danmaku;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Transport seam between the pure {@code uosc_danmaku} source port and Android's OkHttp client.
 *
 * <p>Every source is written against this interface, so the whole chain — site dispatch, ordered
 * fallback, response normalisation — is exercised by plain JVM tests with a fake transport, while
 * the Android layer only implements {@link #execute} once.
 */
public interface DanmakuHttp {

    /** Performs the call. Implementations must throw on transport errors and on non-2xx when
     *  {@link Call#failOnError} is set. */
    Response execute(Call call) throws Exception;

    /** One request, mirroring the curl argument sets the WinUI script builds. */
    final class Call {
        public String method = "GET";
        public String url = "";
        public final Map<String, String> headers = new LinkedHashMap<>();
        public String body;
        /** {@code application/json} or {@code application/x-www-form-urlencoded} for POST bodies. */
        public String contentType;
        public int connectTimeoutMs = 4000;
        public int readTimeoutMs = 12000;
        /** curl {@code --fail}: non-2xx becomes an error instead of a body. */
        public boolean failOnError = true;

        public static Call get(String url) {
            Call call = new Call();
            call.method = "GET";
            call.url = url;
            return call;
        }

        public static Call post(String url, String contentType, String body) {
            Call call = new Call();
            call.method = "POST";
            call.url = url;
            call.contentType = contentType;
            call.body = body;
            call.connectTimeoutMs = 10000;
            call.readTimeoutMs = 30000;
            return call;
        }

        public Call header(String name, String value) {
            if (name != null && value != null) headers.put(name, value);
            return this;
        }

        public Call headers(Map<String, String> values) {
            if (values != null) headers.putAll(values);
            return this;
        }

        public Call timeouts(int connectTimeoutMs, int readTimeoutMs) {
            this.connectTimeoutMs = connectTimeoutMs;
            this.readTimeoutMs = readTimeoutMs;
            return this;
        }

        public Call failOnError(boolean value) {
            this.failOnError = value;
            return this;
        }

        public Call body(String value) {
            this.body = value;
            return this;
        }
    }

    final class Response {
        public final int code;
        public final byte[] body;
        /** Response headers, lower-cased names; the Youku extractor needs its Set-Cookie lines. */
        public final Map<String, List<String>> headers;

        public Response(int code, byte[] body) {
            this(code, body, new LinkedHashMap<>());
        }

        public Response(int code, byte[] body, Map<String, List<String>> headers) {
            this.code = code;
            this.body = body == null ? new byte[0] : body;
            this.headers = headers == null ? new LinkedHashMap<>() : headers;
        }

        public static Response of(int code, String text) {
            return new Response(code, text == null ? new byte[0] : text.getBytes(StandardCharsets.UTF_8));
        }

        /** All values of a header, or an empty list. */
        public List<String> headers(String name) {
            if (name == null) return java.util.Collections.emptyList();
            List<String> direct = headers.get(name.toLowerCase(java.util.Locale.ROOT));
            if (direct != null) return direct;
            direct = headers.get(name);
            return direct == null ? java.util.Collections.emptyList() : direct;
        }

        public String text() {
            return new String(body, StandardCharsets.UTF_8);
        }

        public boolean isSuccessful() {
            return code >= 200 && code < 300;
        }
    }
}
