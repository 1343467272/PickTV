package com.fongmi.android.tv.bean;

import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.db.AppDatabase;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Pure identity and conflict policy for bidirectional history synchronization. */
public final class HistorySyncPolicy {

    /** 对端站点标识里常见的前缀（Node/CSP/AppV7 等），匹配前先去掉。 */
    private static final String[] SITE_TOKEN_PREFIXES = { "nodejs", "csp", "appv7", "appv", "wex", "wx", "json" };

    private HistorySyncPolicy() {}

    public static String normalizeName(String value) {
        if (value == null) return "";
        return value.trim().replaceAll("[\\s\\p{Z}]+", " ").toLowerCase(Locale.ROOT);
    }

    public static String identity(String name, String key) {
        String normalized = normalizeName(name);
        return normalized.isEmpty() ? "key:" + safe(key) : "name:" + normalized;
    }

    public static KeyParts parseKey(String key) {
        String value = safe(key);
        String[] parts = value.split(Pattern.quote(AppDatabase.SYMBOL), -1);
        if (parts.length < 2 || parts[0].isEmpty() || parts[1].isEmpty()) return null;
        return new KeyParts(parts[0], parts[1]);
    }

    public static String canonicalKey(String key, String archiveSiteKey, int cid) {
        KeyParts parts = parseKey(key);
        String siteKey = parts == null ? safe(archiveSiteKey).trim() : parts.siteKey();
        String vodId = parts == null ? safe(key) : parts.vodId();
        if (siteKey.isEmpty() || vodId.isEmpty()) return "";
        return siteKey + AppDatabase.SYMBOL + vodId + AppDatabase.SYMBOL + cid;
    }

    public static boolean preferCandidate(long candidateTime, long candidatePosition, String candidateKey,
                                          long currentTime, long currentPosition, String currentKey) {
        if (candidateTime != currentTime) return candidateTime > currentTime;
        if (candidatePosition != currentPosition) return candidatePosition > currentPosition;
        return safe(candidateKey).compareTo(safe(currentKey)) < 0;
    }

    /**
     * 把对端历史里的站点标识宽松解析到本机当前订阅源的站点 key。
     *
     * <p>对端（WinUI 或另一台手机）的站点 key 命名体系可能与本机不同：例如本机配置里是
     * {@code AiNewJuTou}，对端 Node 宿主上报的是 {@code nodejs_jutou}。仅靠精确匹配会把这些
     * 历史整条丢掉。这里按「去前缀 + 归一化 + 忽略大小写/子串 + 最长公共子串」打分，
     * 取最高分且达到阈值的本机站点；返回空串表示本机确实没有对应站点。</p>
     */
    public static String resolveSiteKey(String... candidates) {
        List<Site> sites = VodConfig.get().getSites();
        if (sites == null || sites.isEmpty()) return "";

        List<String> tokens = new ArrayList<>();
        for (String candidate : candidates) {
            String normalized = normalizeSiteToken(candidate);
            if (!normalized.isEmpty() && !tokens.contains(normalized)) tokens.add(normalized);
        }
        if (tokens.isEmpty()) return "";

        String bestKey = "";
        int bestScore = 0;
        for (Site site : sites) {
            String siteKey = safe(site.getKey()).trim();
            if (siteKey.isEmpty()) continue;
            String[] siteTokens = new String[] {
                stripSiteTokenPrefix(normalizeSiteToken(stripNodePrefix(siteKey))),
                normalizeSiteToken(site.getName())
            };
            for (String token : siteTokens) {
                if (token.isEmpty()) continue;
                for (String candidate : tokens) {
                    int score;
                    if (candidate.equals(token)) {
                        score = 1000;
                    } else if (candidate.contains(token) || token.contains(candidate)) {
                        score = 400 + Math.min(candidate.length(), token.length());
                    } else {
                        int lcs = longestCommonSubstringLength(candidate, token);
                        int threshold = isMostlyCjk(candidate) || isMostlyCjk(token) ? 2 : 4;
                        score = lcs >= threshold ? 100 + lcs : 0;
                    }
                    if (score > bestScore) {
                        bestScore = score;
                        bestKey = siteKey;
                    }
                }
            }
        }

        return bestScore >= 100 ? bestKey : "";
    }

    private static String stripNodePrefix(String value) {
        String trimmed = safe(value).trim();
        return trimmed.regionMatches(true, 0, "nodejs_", 0, 7) ? trimmed.substring(7) : trimmed;
    }

    private static String stripSiteTokenPrefix(String value) {
        for (String prefix : SITE_TOKEN_PREFIXES) {
            if (value.length() > prefix.length() && value.startsWith(prefix)) return value.substring(prefix.length());
        }
        return value;
    }

    public static String normalizeSiteToken(String value) {
        String lower = safe(value).trim().toLowerCase(Locale.ROOT);
        StringBuilder builder = new StringBuilder(lower.length());
        for (int i = 0; i < lower.length(); i++) {
            char ch = lower.charAt(i);
            if (Character.isLetterOrDigit(ch) || ch >= '\u2e80') builder.append(ch);
        }
        return builder.toString();
    }

    private static int longestCommonSubstringLength(String a, String b) {
        if (a.isEmpty() || b.isEmpty()) return 0;
        int[] previous = new int[b.length() + 1];
        int best = 0;
        for (int i = 1; i <= a.length(); i++) {
            int[] current = new int[b.length() + 1];
            for (int j = 1; j <= b.length(); j++) {
                if (a.charAt(i - 1) == b.charAt(j - 1)) {
                    current[j] = previous[j - 1] + 1;
                    if (current[j] > best) best = current[j];
                }
            }
            previous = current;
        }
        return best;
    }

    private static boolean isMostlyCjk(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (value.charAt(i) >= '\u2e80') return true;
        }
        return false;
    }

    private static String safe(String value) { return value == null ? "" : value; }

    public record KeyParts(String siteKey, String vodId) {}
}
