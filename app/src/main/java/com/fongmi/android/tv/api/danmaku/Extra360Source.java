package com.fongmi.android.tv.api.danmaku;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java port of {@code uosc_danmaku/apis/extra.lua}: the 360kan film library used to associate
 * a show (title + episode) with a real playback page, which then feeds the url source chain.
 *
 * <p>Search returns per-site playlinks for 腾讯/优酷/爱奇艺/芒果TV/b站; the strict selector refuses
 * anything but an exact title match with a unique work and a known episode, because a wrong
 * association is worse than no danmaku at all.
 */
public final class Extra360Source {

    public static final String SEARCH_API = "https://api.so.360kan.com/index";
    public static final String EPISODES_API = "https://api.so.360kan.com/episodesv2";
    public static final String DETAIL_API = "https://api.web.360kan.com/v1/detail";
    public static final String USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36"
            + " (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";
    public static final int V1_BATCH = 200;
    public static final String UNKNOWN_YEAR = "未知年份";

    /** {display name, playlinks key} in the script's preference order. */
    public static final String[][] SOURCE_ORDER = {
            {"腾讯", "qq"},
            {"优酷", "youku"},
            {"爱奇艺", "qiyi"},
            {"芒果TV", "imgo"},
            {"b站", "bilibili1"},
    };

    private static final Pattern HTML_TAG = Pattern.compile("<[^>]*>");
    private static final Pattern SQUARE = Pattern.compile("\\[[^\\]]*\\]");
    private static final Pattern CJK_BRACKET = Pattern.compile("【[^】]*】");
    private static final Pattern ROUND = Pattern.compile("\\([^)]*\\)");
    private static final Pattern FULLWIDTH_ROUND = Pattern.compile("（[^）]*）");
    private static final Pattern YEAR_IN_PARENS = Pattern.compile("\\((\\d{4})\\)");
    private static final Pattern YEAR_BARE = Pattern.compile("(?<!\\d)(\\d{4})(?!\\d)");
    private static final Pattern LEADING_NON_WORD = Pattern.compile("^([^\\w\\s\\p{P}]+)");

    private Extra360Source() {
    }

    /** One selectable source of a work. */
    public static final class Candidate {
        public final String title;
        public final String classType;
        public final String id;
        public final String site;
        public final String siteName;
        public final String playlink;
        public final String year;

        Candidate(String title, String classType, String id, String site, String siteName, String playlink, String year) {
            this.title = title;
            this.classType = classType;
            this.id = id;
            this.site = site;
            this.siteName = siteName;
            this.playlink = playlink;
            this.year = year;
        }

        public String hint() {
            return classType + " | " + year + " | 来源：" + siteName;
        }

        @Override
        public String toString() {
            return title + " [" + site + "] " + playlink;
        }
    }

    /** Cached {@code seriesPlaylinks} for a work, keyed by {@code en_id}. */
    public static final class Series {
        public final JsonArray seriesPlaylinks;
        public final String seriesSite;
        public final String playlink;

        Series(JsonArray seriesPlaylinks, String seriesSite, String playlink) {
            this.seriesPlaylinks = seriesPlaylinks;
            this.seriesSite = seriesSite;
            this.playlink = playlink;
        }
    }

    public static final class SearchResult {
        public final List<Candidate> items = new ArrayList<>();
        public final Map<String, Series> series = new LinkedHashMap<>();
    }

    /** One episode row: 1-based index and its playback url. */
    public static final class Episode {
        public final int index;
        public final String url;

        Episode(int index, String url) {
            this.index = index;
            this.url = url;
        }
    }

    public static SearchResult parseSearch(String json) {
        SearchResult result = new SearchResult();
        JsonObject root = DanmakuJson.object(json);
        JsonObject longData = DanmakuJson.object(DanmakuJson.object(root, "data"), "longData");
        JsonArray rows = DanmakuJson.array(longData, "rows");
        if (rows == null) return result;
        for (JsonElement element : rows) {
            if (element == null || !element.isJsonObject()) continue;
            JsonObject row = element.getAsJsonObject();
            JsonObject playlinks = DanmakuJson.object(row, "playlinks");
            if (playlinks == null) continue;
            String cacheId = safeCommandText(DanmakuJson.string(row, "en_id"));
            String cacheSite = safeCommandText(DanmakuJson.string(row, "seriesSite"));
            JsonElement seriesPlaylinks = row.get("seriesPlaylinks");
            if (cacheId != null && cacheSite != null && seriesPlaylinks != null && seriesPlaylinks.isJsonArray()) {
                result.series.put(cacheId, new Series(seriesPlaylinks.getAsJsonArray(), cacheSite,
                        safePlaylink(DanmakuJson.string(playlinks, cacheSite))));
            }
            String cat = safeCommandText(DanmakuJson.string(row, "cat_name"));
            String id = safeCommandText(DanmakuJson.string(row, "en_id"));
            String title = safeCommandText(DanmakuJson.string(row, "titleTxt"));
            if (cat == null || id == null || title == null) continue;
            String year = safeCommandText(DanmakuJson.string(row, "year"));
            if (year == null) year = UNKNOWN_YEAR;
            for (String[] source : SOURCE_ORDER) {
                String playlink = safePlaylink(DanmakuJson.string(playlinks, source[1]));
                if (playlink != null) result.items.add(new Candidate(title, cat, id, source[1], source[0], playlink, year));
            }
        }
        return result;
    }

    public static List<Episode> parseEpisodesV2(String json, String playlink) {
        JsonObject root = DanmakuJson.object(json);
        if (root == null || DanmakuJson.intValue(root, "code", -1) != 0) return new ArrayList<>();
        JsonObject first = DanmakuJson.firstObject(DanmakuJson.array(root, "data"));
        JsonObject seriesHtml = DanmakuJson.object(first, "seriesHTML");
        return buildEpisodeRows(DanmakuJson.array(seriesHtml, "seriesPlaylinks"), playlink);
    }

    public static List<Episode> parseEpisodesV1(String json, String site) {
        List<Episode> rows = new ArrayList<>();
        JsonObject root = DanmakuJson.object(json);
        JsonArray list = DanmakuJson.array(DanmakuJson.object(DanmakuJson.object(root, "data"), "allepidetail"), site);
        if (list == null) return rows;
        for (JsonElement element : list) {
            if (element == null || !element.isJsonObject()) continue;
            JsonObject item = element.getAsJsonObject();
            String index = safeCommandText(DanmakuJson.string(item, "playlink_num"));
            String url = safePlaylink(DanmakuJson.string(item, "url"));
            if (index == null || url == null) continue;
            try {
                rows.add(new Episode(Integer.parseInt(index), url));
            } catch (NumberFormatException ignored) {
                // 非数字序号的行直接跳过（脚本的 tonumber 也会失败）。
            }
        }
        return rows;
    }

    public static Integer parseNumber(String json, String site) {
        JsonObject root = DanmakuJson.object(json);
        JsonObject allupinfo = DanmakuJson.object(DanmakuJson.object(root, "data"), "allupinfo");
        if (allupinfo == null || !allupinfo.has(site) || allupinfo.get(site).isJsonNull()) return null;
        try {
            return allupinfo.get(site).getAsInt();
        } catch (Exception e) {
            return null;
        }
    }

    /** {@code build_episode_rows}: strings use the row playlink, objects use {@code item.url}. */
    public static List<Episode> buildEpisodeRows(JsonArray seriesPlaylinks, String playlink) {
        List<Episode> rows = new ArrayList<>();
        if (seriesPlaylinks == null) return rows;
        for (int i = 0; i < seriesPlaylinks.size(); i++) {
            JsonElement item = seriesPlaylinks.get(i);
            if (item == null || item.isJsonNull()) continue;
            String url = null;
            if (item.isJsonPrimitive()) {
                url = safePlaylink(playlink);
                if (url == null) url = safePlaylink(item.getAsString());
            } else if (item.isJsonObject()) {
                url = safePlaylink(DanmakuJson.string(item.getAsJsonObject(), "url"));
            }
            if (url != null) rows.add(new Episode(i + 1, url));
        }
        return rows;
    }

    /** {@code cat} mapping used by the detail and episode endpoints. */
    public static int catOf(String classType) {
        if ("电影".equals(classType)) return 1;
        if ("电视剧".equals(classType)) return 2;
        if ("动漫".equals(classType)) return 4;
        return 0;
    }

    /** {@code normalize_auto_title}: strips bracketed noise, spaces and punctuation, then lowercases. */
    public static String normalizeAutoTitle(String title) {
        if (title == null) return "";
        String value = title;
        value = HTML_TAG.matcher(value).replaceAll("");
        value = SQUARE.matcher(value).replaceAll("");
        value = CJK_BRACKET.matcher(value).replaceAll("");
        value = ROUND.matcher(value).replaceAll("");
        value = FULLWIDTH_ROUND.matcher(value).replaceAll("");
        value = value.replaceAll("\\s+", "");
        value = value.replaceAll("[\\p{P}\\p{C}]", "");
        return value.toLowerCase(Locale.ROOT);
    }

    /** {@code split_auto_title_year}: {@code {cleanTitle, year}} with the year removed. */
    public static String[] splitAutoTitleYear(String title) {
        String value = title == null ? "" : title;
        String year = null;
        Matcher parens = YEAR_IN_PARENS.matcher(value);
        if (parens.find()) year = parens.group(1);
        else {
            Matcher bare = YEAR_BARE.matcher(value);
            if (bare.find()) year = bare.group(1);
        }
        String clean = value.replaceAll("\\s*\\(\\d{4}\\)\\s*", " ")
                .replaceAll("\\s+", " ")
                .trim();
        return new String[]{clean, year};
    }

    /** {@code get_leading_chinese_title}: the leading CJK run, or {@code null}. */
    public static String leadingChineseTitle(String title) {
        if (title == null) return null;
        Matcher matcher = LEADING_NON_WORD.matcher(title);
        if (!matcher.find()) return null;
        String prefix = matcher.group(1);
        return prefix != null && !prefix.isEmpty() && isChinese(prefix) ? prefix : null;
    }

    /** {@code utils.is_chinese}: any CJK unified ideograph. */
    public static boolean isChinese(String value) {
        if (value == null) return false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) return true;
        }
        return false;
    }

    /** {@code utils.safe_playlink}: only absolute http(s) urls are accepted. */
    public static String safePlaylink(String value) {
        String text = safeCommandText(value);
        if (text == null || !text.startsWith("http://") && !text.startsWith("https://")) return null;
        return text;
    }

    /** {@code utils.safe_command_text}. */
    public static String safeCommandText(String value) {
        if (value == null) return null;
        String text = value.replace('\r', ' ').replace('\n', ' ').trim();
        text = text.replaceAll("[\\p{Cntrl}]", "").trim();
        return text.isEmpty() ? null : text;
    }

    /**
     * {@code choose_strict_extra_candidate}: an exact normalised title, a unique work, a known
     * episode class; otherwise nothing is associated.
     */
    public static Candidate chooseStrict(SearchResult result, String title) {
        String wanted = normalizeAutoTitle(title);
        if (result == null || wanted.isEmpty()) return null;
        Map<String, List<Candidate>> works = new LinkedHashMap<>();
        for (Candidate candidate : result.items) {
            if (!"电视剧".equals(candidate.classType) && !"动漫".equals(candidate.classType)) continue;
            if (!normalizeAutoTitle(candidate.title).equals(wanted)) continue;
            String key = candidate.classType + "|" + candidate.id + "|" + normalizeAutoTitle(candidate.title)
                    + "|" + (candidate.year == null ? "" : candidate.year);
            works.computeIfAbsent(key, ignored -> new ArrayList<>()).add(candidate);
        }
        if (works.size() != 1) return null;
        List<Candidate> sources = works.values().iterator().next();
        for (String[] preferred : SOURCE_ORDER) {
            for (Candidate candidate : sources) if (preferred[1].equals(candidate.site)) return candidate;
        }
        return sources.get(0);
    }

    /** {@code build_auto_search_titles}: CJK titles shrink to their leading run; others may use TMDB. */
    public static List<String> buildAutoSearchTitles(String title, boolean autoSearchTmdb, String translated) {
        String[] parts = splitAutoTitleYear(title);
        String clean = parts[0];
        LinkedHashSet<String> titles = new LinkedHashSet<>();
        if (isChinese(clean)) {
            String chinese = leadingChineseTitle(clean);
            if (chinese != null && !chinese.equals(clean)) titles.add(chinese);
            titles.add(clean);
        } else {
            if (autoSearchTmdb && translated != null && !translated.isEmpty()) titles.add(translated);
            titles.add(clean);
        }
        titles.remove("");
        return new ArrayList<>(titles);
    }

    public static DanmakuHttp.Call searchCall(String query, String classType) {
        StringBuilder url = new StringBuilder(SEARCH_API).append("?force_v=1&kw=").append(DanmakuRequests.urlEncode(query));
        if (classType != null && !classType.isEmpty()) url.append("&type=").append(DanmakuRequests.urlEncode(classType));
        return DanmakuHttp.Call.get(url.toString())
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .timeouts(4000, 12000);
    }

    public static SearchResult search(DanmakuHttp http, String query, String classType) {
        try {
            DanmakuHttp.Response response = http.execute(searchCall(query, classType));
            if (response == null || !response.isSuccessful()) return new SearchResult();
            return parseSearch(response.text());
        } catch (Exception e) {
            return new SearchResult();
        }
    }

    /** Resolves the playlink for one episode, mirroring {@code get_details}. */
    public static String resolveEpisode(DanmakuHttp http, SearchResult result, Candidate candidate, Integer wantedEpisode) {
        int cat = catOf(candidate.classType);
        if (cat == 1) return candidate.playlink;
        List<Episode> episodes = episodes(http, result, candidate, cat);
        if (episodes.isEmpty()) return null;
        if (wantedEpisode == null) return episodes.get(0).url;
        for (Episode episode : episodes) if (episode.index == wantedEpisode) return episode.url;
        return null;
    }

    public static List<Episode> episodes(DanmakuHttp http, SearchResult result, Candidate candidate, int cat) {
        Series series = result == null ? null : result.series.get(candidate.id);
        if ((cat == 2 || cat == 4) && series != null && candidate.site.equals(series.seriesSite)) {
            List<Episode> rows = buildEpisodeRows(series.seriesPlaylinks, series.playlink);
            if (!rows.isEmpty()) return rows;
        }
        if (cat == 2 || cat == 4) {
            List<Episode> v2 = fetchEpisodesV2(http, cat, candidate);
            if (!v2.isEmpty()) return v2;
        }
        if (cat != 2 && cat != 4) return new ArrayList<>();
        Integer number = fetchNumber(http, cat, candidate);
        if (number == null || number <= 0) return new ArrayList<>();
        return fetchEpisodesV1(http, cat, candidate, number);
    }

    static List<Episode> fetchEpisodesV2(DanmakuHttp http, int cat, Candidate candidate) {
        String payload = "[{\"cat_id\":\"" + cat + "\",\"ent_id\":\"" + candidate.id + "\",\"site\":\"" + candidate.site + "\"}]";
        String url = EPISODES_API + "?v_ap=1&s=" + DanmakuRequests.urlEncode(payload);
        try {
            DanmakuHttp.Response response = http.execute(DanmakuHttp.Call.get(url)
                    .header("User-Agent", USER_AGENT)
                    .header("Accept", "application/json")
                    .timeouts(4000, 12000));
            if (response == null || !response.isSuccessful()) return new ArrayList<>();
            return parseEpisodesV2(response.text(), candidate.playlink);
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    static Integer fetchNumber(DanmakuHttp http, int cat, Candidate candidate) {
        String url = DETAIL_API + "?cat=" + cat + "&id=" + DanmakuRequests.urlEncode(candidate.id)
                + "&site=" + DanmakuRequests.urlEncode(candidate.site);
        try {
            DanmakuHttp.Response response = http.execute(DanmakuHttp.Call.get(url)
                    .header("User-Agent", USER_AGENT)
                    .timeouts(4000, 12000));
            if (response == null || !response.isSuccessful()) return null;
            return parseNumber(response.text(), candidate.site);
        } catch (Exception e) {
            return null;
        }
    }

    static List<Episode> fetchEpisodesV1(DanmakuHttp http, int cat, Candidate candidate, int number) {
        List<Episode> rows = new ArrayList<>();
        int start = 1;
        while (start <= number) {
            int end = Math.min(start + V1_BATCH - 1, number);
            String url = DETAIL_API + "?cat=" + cat + "&id=" + DanmakuRequests.urlEncode(candidate.id)
                    + "&start=" + start + "&end=" + end + "&site=" + DanmakuRequests.urlEncode(candidate.site);
            try {
                DanmakuHttp.Response response = http.execute(DanmakuHttp.Call.get(url)
                        .header("User-Agent", USER_AGENT)
                        .timeouts(4000, 12000));
                if (response == null || !response.isSuccessful()) break;
                rows.addAll(parseEpisodesV1(response.text(), candidate.site));
            } catch (Exception e) {
                break;
            }
            start = end + 1;
        }
        return rows;
    }
}
