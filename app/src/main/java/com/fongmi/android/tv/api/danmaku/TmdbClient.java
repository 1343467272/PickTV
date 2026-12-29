package com.fongmi.android.tv.api.danmaku;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure-Java port of the TMDB helpers in {@code uosc_danmaku/apis/extra.lua}
 * ({@code query_tmdb}, {@code query_tmdb_auto_tv_title}).
 *
 * <p>Used only when {@code auto_search_tmdb} is enabled: an English title is translated to its
 * Chinese name before the 360kan search, and only an unambiguous same-year candidate is accepted.
 * The API key is stored base64 encoded, exactly like the WinUI option file.
 */
public final class TmdbClient {

    public static final String SEARCH_API = "https://api.tmdb.org/3/search/";
    public static final String AUTO_SEARCH_API = "https://api.themoviedb.org/3/search/tv";
    /** The key is only usable when the decoded value has at least this many characters. */
    public static final int MIN_KEY_LENGTH = 32;

    private TmdbClient() {
    }

    public static String decodeKey(String base64Key) {
        if (base64Key == null || base64Key.trim().isEmpty()) return "";
        return DanmakuBase64.decodeToString(base64Key.trim()).trim();
    }

    public static boolean isConfigured(String base64Key) {
        return decodeKey(base64Key).length() >= MIN_KEY_LENGTH;
    }

    public static DanmakuHttp.Call searchCall(String apiKey, String query, String type) {
        String url = SEARCH_API + type + "?api_key=" + DanmakuRequests.urlEncode(apiKey)
                + "&query=" + DanmakuRequests.urlEncode(query) + "&language=zh-CN";
        return DanmakuHttp.Call.get(url)
                .header("Accept", "application/json")
                .timeouts(3000, 6000);
    }

    public static DanmakuHttp.Call autoTvCall(String apiKey, String query, String year) {
        String url = AUTO_SEARCH_API + "?api_key=" + DanmakuRequests.urlEncode(apiKey)
                + "&query=" + DanmakuRequests.urlEncode(query)
                + "&language=zh-CN&first_air_date_year=" + DanmakuRequests.urlEncode(year);
        return DanmakuHttp.Call.get(url)
                .header("Accept", "application/json")
                .timeouts(3000, 6000);
    }

    /** {@code query_tmdb}: the first result's localized name/title. */
    public static String title(DanmakuHttp http, String apiKey, String query, String type) {
        try {
            DanmakuHttp.Response response = http.execute(searchCall(apiKey, query, type));
            if (response == null || !response.isSuccessful()) return null;
            return parseTitle(response.text(), type);
        } catch (Exception e) {
            return null;
        }
    }

    public static String parseTitle(String json, String type) {
        JsonObject root = DanmakuJson.object(json);
        JsonObject first = DanmakuJson.firstObject(DanmakuJson.array(root, "results"));
        if (first == null) return null;
        String name = "tv".equalsIgnoreCase(type) ? DanmakuJson.string(first, "name") : DanmakuJson.string(first, "title");
        if (name.isEmpty()) name = DanmakuJson.string(first, "name");
        return name.isEmpty() ? null : name;
    }

    /**
     * {@code query_tmdb_auto_tv_title}: only a single same-year Chinese candidate is accepted, so a
     * wrong translation can never hijack the association.
     */
    public static String uniqueTvTitle(DanmakuHttp http, String apiKey, String query, String year) {
        // Only a decoded key with enough entropy is used, mirroring the script's length guard.
        if (apiKey == null || apiKey.length() < MIN_KEY_LENGTH) return null;
        if (year == null || year.isEmpty()) return null;
        try {
            DanmakuHttp.Response response = http.execute(autoTvCall(apiKey, query, year));
            if (response == null || !response.isSuccessful()) return null;
            return parseUniqueTvTitle(response.text(), year);
        } catch (Exception e) {
            return null;
        }
    }

    public static String parseUniqueTvTitle(String json, String year) {
        JsonObject root = DanmakuJson.object(json);
        JsonArray results = DanmakuJson.array(root, "results");
        if (results == null) return null;
        List<String> candidates = new ArrayList<>();
        for (JsonElement element : results) {
            if (element == null || !element.isJsonObject()) continue;
            JsonObject item = element.getAsJsonObject();
            String airDate = DanmakuJson.string(item, "first_air_date");
            String itemYear = airDate.length() >= 4 ? airDate.substring(0, 4) : "";
            String name = DanmakuJson.string(item, "name");
            if (year.equals(itemYear) && !name.isEmpty() && Extra360Source.isChinese(name)) candidates.add(name);
        }
        return candidates.size() == 1 ? candidates.get(0) : null;
    }
}
