package com.fongmi.android.tv.api;

import com.fongmi.android.tv.api.danmaku.DanmakuTitleParser;
import com.fongmi.android.tv.bean.Danmaku;
import com.github.catvod.utils.Trans;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java port of the yaozhi-mpv {@code uosc_danmaku} matching strategy.
 *
 * <p>Android used to flatten every searched anime into one catalog and then pick
 * the episode whose number was numerically closest to the target, across every
 * anime and provider. That matches the wrong show whenever a similarly numbered
 * episode exists elsewhere. The reference implementation instead:
 *
 * <ol>
 *   <li>parses the query into a base title, a season and an episode number;</li>
 *   <li>scores the candidate anime titles and keeps the single best one;</li>
 *   <li>selects the exact episode inside that anime, falling back to the nearest.</li>
 * </ol>
 *
 * <p>This class intentionally avoids Android APIs so it can be exercised by plain
 * JVM unit tests.
 */
final class DanmakuMatcher {

    private static final Pattern SEASON_EN = Pattern.compile("(?i)(?<![a-z])season\\s*(\\d{1,2})");
    private static final Pattern SEASON_CN = Pattern.compile("第\\s*([0-9一二三四五六七八九十两]+)\\s*[季部]");
    private static final Pattern SEASON_SXX = Pattern.compile("(?<![A-Za-z0-9])[sS](\\d{1,2})(?![0-9])");
    private static final Pattern BRACKETS = Pattern.compile("\\[[^\\]]*\\]|【[^】]*】");
    private static final Pattern PARENS = Pattern.compile("\\([^)]*\\)|（[^）]*）");
    private static final Pattern NON_KEY = Pattern.compile("[^\\p{L}\\p{N}]+");
    private static final Pattern YEAR = Pattern.compile("(?<![0-9])(?:19|20)\\d{2}(?![0-9])");

    private static final Pattern EP_SXXE = Pattern.compile("(?i)[sS]\\d{1,3}\\s*[eE]\\s*0*(\\d{1,4})");
    private static final Pattern EP_WORD = Pattern.compile("(?i)(?<![a-z])(?:episode|ep|e)\\s*0*(\\d{1,4})");
    private static final Pattern EP_CN = Pattern.compile("第\\s*0*(\\d{1,4})\\s*[集话回]");
    private static final Pattern EP_SUFFIX = Pattern.compile("0*(\\d{1,4})\\s*[集话回]");
    private static final Pattern EP_LEADING = Pattern.compile("^\\s*0*(\\d{1,3})\\s*[.、,:：\\-]");
    private static final Pattern EP_BARE = Pattern.compile("^\\s*0*(\\d{1,3})\\s*$");

    private DanmakuMatcher() {
    }

    /** A parsed title: the season-stripped base plus the explicit season (0 = unknown). */
    static final class Title {
        final String base;
        final int season;

        Title(String base, int season) {
            this.base = base;
            this.season = season;
        }

        String full() {
            return season > 1 ? base + "第" + season + "季" : base;
        }
    }

    /**
     * Two-stage match: choose the best-scoring anime group, then the exact episode
     * inside it. A blank {@code name} preserves the legacy whole-catalog behaviour
     * used by generic (non-dandanplay) endpoints.
     */
    static Danmaku match(List<Danmaku> catalog, String name, String episode) {
        return match(catalog, name, episodeNumber(episode));
    }

    /**
     * Same as {@link #match(List, String, String)} but with the target episode number already
     * resolved, so a caller can apply a show's episode-number correction (集数修正) after parsing.
     */
    static Danmaku match(List<Danmaku> catalog, String name, Integer target) {
        if (catalog == null || catalog.isEmpty()) return null;
        if (name != null && !name.trim().isEmpty()) {
            List<Danmaku> best = bestAnime(catalog, name);
            if (best != null && !best.isEmpty()) return pickEpisode(best, target);
        }
        return pickEpisode(catalog, target);
    }

    /** Groups the catalog by the anime order assigned while loading search results. */
    private static List<Danmaku> bestAnime(List<Danmaku> catalog, String name) {
        Map<Integer, List<Danmaku>> groups = new LinkedHashMap<>();
        for (Danmaku item : catalog) groups.computeIfAbsent(item.getOrder(), key -> new ArrayList<>()).add(item);
        List<Danmaku> best = null;
        int bestOrder = Integer.MAX_VALUE;
        double bestScore = -1;
        for (Map.Entry<Integer, List<Danmaku>> entry : groups.entrySet()) {
            List<Danmaku> group = entry.getValue();
            if (group.isEmpty()) continue;
            String title = group.get(0).getAnimeTitle();
            double score = title.isEmpty() ? 0 : animeScore(name, title);
            if (score > bestScore || (score == bestScore && entry.getKey() < bestOrder)) {
                bestScore = score;
                bestOrder = entry.getKey();
                best = group;
            }
        }
        return best;
    }

    /** Exact episode number first, then the numerically closest, then the first entry. */
    private static Danmaku pickEpisode(List<Danmaku> items, Integer target) {
        if (items == null || items.isEmpty()) return null;
        if (target == null) return items.stream().min(Comparator.comparingInt(Danmaku::getOrder)).orElse(items.get(0));
        Danmaku nearest = null;
        int best = Integer.MAX_VALUE;
        for (Danmaku item : items) {
            Integer number = item.getEpisodeNumber();
            if (number == null) continue;
            if (number.intValue() == target.intValue()) return item;
            int diff = Math.abs(number - target);
            if (diff < best) {
                best = diff;
                nearest = item;
            }
        }
        if (nearest != null) return nearest;
        return items.stream().min(Comparator.comparingInt(Danmaku::getOrder)).orElse(items.get(0));
    }

    /** Similarity between a query title and a candidate anime title, with a season adjustment. */
    static double animeScore(String queryRaw, String candidateRaw) {
        Title query = parseTitle(queryRaw);
        Title candidate = parseTitle(candidateRaw);
        if (query.base.isEmpty() || candidate.base.isEmpty()) return 0;
        double score = similarity(query.base, candidate.base);
        if (query.season > 0 && candidate.season > 0) {
            if (query.season != candidate.season) score -= 0.2;
        } else if (query.season > 1 && candidate.season == 0) {
            score -= 0.15;
        } else if (candidate.season > 1 && query.season == 0) {
            score -= 0.1;
        }
        if (query.season > 0 || candidate.season > 0) score = Math.max(score, jaroWinkler(query.full(), candidate.full()));
        return Math.max(0, Math.min(1, score));
    }

    /** Equality, prefix, containment, then Jaro-Winkler. */
    static double similarity(String left, String right) {
        if (left.isEmpty() || right.isEmpty()) return 0;
        if (left.equals(right)) return 1;
        double lengthRatio = (double) Math.min(left.length(), right.length()) / Math.max(left.length(), right.length());
        if (left.startsWith(right) || right.startsWith(left)) return 0.90 + 0.09 * lengthRatio;
        if (left.contains(right) || right.contains(left)) return Math.max(0.80, 0.72 + 0.18 * lengthRatio);
        return jaroWinkler(left, right);
    }

    static double jaroWinkler(String left, String right) {
        if (left.isEmpty() && right.isEmpty()) return 1;
        if (left.isEmpty() || right.isEmpty()) return 0;
        char[] a = left.toCharArray();
        char[] b = right.toCharArray();
        double jaro = jaro(a, b);
        int prefix = 0;
        while (prefix < 4 && prefix < a.length && prefix < b.length && a[prefix] == b[prefix]) prefix++;
        return jaro + prefix * 0.1 * (1 - jaro);
    }

    private static double jaro(char[] a, char[] b) {
        int la = a.length;
        int lb = b.length;
        int window = Math.max(la, lb) / 2 - 1;
        if (window < 0) window = 0;
        boolean[] matchedA = new boolean[la];
        boolean[] matchedB = new boolean[lb];
        int matches = 0;
        for (int i = 0; i < la; i++) {
            int start = Math.max(0, i - window);
            int end = Math.min(lb, i + window + 1);
            for (int j = start; j < end; j++) {
                if (matchedB[j] || a[i] != b[j]) continue;
                matchedA[i] = true;
                matchedB[j] = true;
                matches++;
                break;
            }
        }
        if (matches == 0) return 0;
        int transpositions = 0;
        int k = 0;
        for (int i = 0; i < la; i++) {
            if (!matchedA[i]) continue;
            while (k < lb && !matchedB[k]) k++;
            if (k < lb && a[i] != b[k]) transpositions++;
            k++;
        }
        double half = transpositions / 2.0;
        return (matches / (double) la + matches / (double) lb + (matches - half) / matches) / 3.0;
    }

    /**
     * Extracts an episode number from common episode labels. Explicit markers
     * ({@code S01E02}, {@code EP03}, {@code 第10集}) win over a bare number, and a
     * season marker such as {@code 第2季} is never mistaken for an episode.
     *
     * <p>Spider episode names are often local-looking file names such as
     * {@code [341.4MB][P03]3 标题.mp4} that carry no plain marker. Those are handed to the
     * ported yaozhi-mpv {@code guess.lua} formatter ({@link DanmakuTitleParser}), which
     * understands the bracketed tags the raw patterns above do not. Without this an
     * unparsable name left the episode target {@code null}, so playback fell back to the
     * first catalogue entry and every episode played episode 1's danmaku.
     */
    static Integer episodeNumber(String text) {
        if (text == null || text.isEmpty()) return null;
        String value = Trans.t2s(text);
        Integer number = firstInt(EP_SXXE, value);
        if (number != null) return number;
        number = firstInt(EP_WORD, value);
        if (number != null) return number;
        number = firstInt(EP_CN, value);
        if (number != null) return number;
        number = firstInt(EP_SUFFIX, value);
        if (number != null) return number;
        number = firstInt(EP_LEADING, value);
        if (number != null) return number;
        number = firstInt(EP_BARE, value);
        if (number != null) return number;
        return DanmakuTitleParser.episodeNumber(value);
    }

    /** Parses a name into a season-stripped base title and an explicit season. */
    static Title parseTitle(String raw) {
        String text = raw == null ? "" : Trans.t2s(raw);
        int season = 0;
        Matcher english = SEASON_EN.matcher(text);
        if (english.find()) {
            season = toInt(english.group(1));
            text = english.replaceAll(" ");
        }
        Matcher chinese = SEASON_CN.matcher(text);
        if (chinese.find()) {
            int value = chineseNumber(chinese.group(1));
            if (value > 0) season = value;
            text = chinese.replaceAll(" ");
        }
        if (season == 0) {
            Matcher shortForm = SEASON_SXX.matcher(text);
            if (shortForm.find()) {
                season = toInt(shortForm.group(1));
                text = shortForm.replaceAll(" ");
            }
        }
        text = BRACKETS.matcher(text).replaceAll(" ");
        text = PARENS.matcher(text).replaceAll(" ");
        String withoutYear = YEAR.matcher(text).replaceAll(" ");
        if (!key(withoutYear).isEmpty()) text = withoutYear;
        return new Title(key(text), season);
    }

    /** Normalises to lowercase letters, digits and CJK only. */
    static String key(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        return NON_KEY.matcher(Trans.t2s(raw).toLowerCase(Locale.ROOT)).replaceAll("");
    }

    private static Integer firstInt(Pattern pattern, String text) {
        Matcher matcher = pattern.matcher(text);
        if (!matcher.find()) return null;
        return toInt(matcher.group(1));
    }

    private static int toInt(String value) {
        try {
            return Integer.parseInt(value);
        } catch (Exception e) {
            return 0;
        }
    }

    private static int chineseNumber(String value) {
        if (value == null || value.isEmpty()) return 0;
        if (value.matches("\\d+")) return toInt(value);
        int total = 0;
        int section = 0;
        boolean ten = false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '十') {
                section = section == 0 ? 1 : section;
                total += section * 10;
                section = 0;
                ten = true;
            } else if (c == '两') {
                section = 2;
            } else {
                int digit = "零一二三四五六七八九".indexOf(c);
                if (digit >= 0) section = digit;
            }
        }
        if (section > 0 || (!ten && total == 0)) total += section;
        return total;
    }
}
