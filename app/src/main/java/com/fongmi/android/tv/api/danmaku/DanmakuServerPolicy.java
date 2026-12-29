package com.fongmi.android.tv.api.danmaku;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure-Java port of the ordered server handling in {@code uosc_danmaku}
 * ({@code utils.get_api_server_list} / {@code get_fallback_server_list} /
 * {@code get_extcomment_server_list} / {@code configured_resolver_mode} /
 * {@code api_server_is_configured}).
 *
 * <p>Both the api_server and fallback_server options are ordered, comma separated lists whose
 * entries may carry a {@code |} or {@code #} remark ("https://a|备用A"). A failing node must
 * never stop the remaining ones, so the parsing is kept free of Android APIs and unit tested.
 */
public final class DanmakuServerPolicy {

    private static final String DANDANPLAY = "dandanplay.net";

    private DanmakuServerPolicy() {
    }

    /** Splits a raw option string, dropping blanks, duplicates and {@code |}/{@code #} remarks. */
    public static List<String> parse(String raw) {
        List<String> servers = new ArrayList<>();
        if (raw == null) return servers;
        for (String part : raw.split("[,\n]")) {
            String server = stripRemark(part);
            if (!server.isEmpty() && !servers.contains(server)) servers.add(server);
        }
        return servers;
    }

    /** Strips a trailing {@code |note} / {@code #note} remark and trailing slashes. */
    public static String stripRemark(String part) {
        if (part == null) return "";
        String value = part.trim();
        int bar = value.indexOf('|');
        int hash = value.indexOf('#');
        int cut = -1;
        if (bar >= 0) cut = bar;
        if (hash >= 0 && (cut < 0 || hash < cut)) cut = hash;
        if (cut >= 0) value = value.substring(0, cut);
        value = value.trim();
        while (value.endsWith("/")) value = value.substring(0, value.length() - 1);
        return value.trim();
    }

    public static String normalizeServer(String server) {
        return stripRemark(server);
    }

    /** Trailing-slash insensitive, case insensitive comparison. */
    public static boolean sameServer(String left, String right) {
        return normalizeServer(left).equalsIgnoreCase(normalizeServer(right));
    }

    /** Ordered fallback nodes, skipping the node that already failed. */
    public static List<String> fallbackServers(String raw, String skipServer) {
        List<String> servers = new ArrayList<>();
        for (String server : parse(raw)) if (!sameServer(server, skipServer)) servers.add(server);
        return servers;
    }

    /**
     * api_server entries that expose the {@code /api/v2/extcomment} endpoint. The official
     * dandanplay host has no such route, which is exactly what the script filters out.
     */
    public static List<String> extcommentServers(List<String> apiServers, String skipServer) {
        List<String> filtered = new ArrayList<>();
        if (apiServers == null) return filtered;
        for (String server : apiServers) {
            String normalized = normalizeServer(server);
            if (normalized.isEmpty()) continue;
            if (normalized.toLowerCase().contains(DANDANPLAY)) continue;
            if (sameServer(normalized, skipServer)) continue;
            if (!filtered.contains(normalized)) filtered.add(normalized);
        }
        return filtered;
    }

    public static boolean isConfigured(String server, List<String> apiServers) {
        if (server == null || server.isEmpty()) return false;
        if (apiServers == null) return false;
        for (String configured : apiServers) if (sameServer(configured, server)) return true;
        return false;
    }

    /** {@code "api"} for an extcomment capable node, {@code "fallback"} for a fallback node. */
    public static String resolverMode(String server, List<String> apiServers, List<String> fallbackServers) {
        if (server == null || server.isEmpty()) return null;
        for (String candidate : extcommentServers(apiServers, null)) if (sameServer(candidate, server)) return "api";
        if (fallbackServers != null) {
            for (String candidate : fallbackServers) if (sameServer(candidate, server)) return "fallback";
        }
        return null;
    }

    /** {@code <api_server>/api/v2/extcomment?url=<query>} (already url-encoded query). */
    public static String extcommentUrl(String server, String encodedQuery) {
        return normalizeServer(server) + "/api/v2/extcomment?url=" + encodedQuery;
    }

    /** {@code <fallback_server>/?ac=dm&url=<query>} (already url-encoded query). */
    public static String fallbackUrl(String server, String query) {
        return normalizeServer(server) + "/?ac=dm&url=" + query;
    }
}
