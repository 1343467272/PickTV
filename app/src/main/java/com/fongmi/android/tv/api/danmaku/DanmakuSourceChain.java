package com.fongmi.android.tv.api.danmaku;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Pure-Java port of the danmaku orchestration in {@code uosc_danmaku/main.lua} +
 * {@code apis/dandanplay.lua add_danmaku_source_online / get_danmaku_fallback} and
 * {@code apis/extra.lua auto_associate_extra_danmaku}.
 *
 * <p>Two entry points:
 * <ul>
 *   <li>{@link #forUrl} — a playback url walks the site extractors, then the remembered node
 *       (resolver affinity), then the ordered extcomment nodes, then the ordered fallback nodes.
 *       Every failure is silent; only an exhausted chain returns empty.</li>
 *   <li>{@link #forTitleAssociation} — the 360kan film library is searched with the parsed title,
 *       only an exact/unique/has-episode candidate is accepted, and its playback page re-enters
 *       {@link #forUrl}.</li>
 * </ul>
 */
public final class DanmakuSourceChain {

    public static final String MODE_SITE = "site";
    public static final String MODE_API = ResolverAffinityStore.MODE_API;
    public static final String MODE_FALLBACK = ResolverAffinityStore.MODE_FALLBACK;
    public static final String MODE_AFFINITY = "affinity";
    public static final String MODE_EXTRA = "extra";

    /** Everything the chain needs; the Android layer fills it from {@code DanmakuSetting}. */
    public static final class Options {
        public List<String> apiServers = new ArrayList<>();
        public List<String> fallbackServers = new ArrayList<>();
        /** Node remembered by affinity, if any, with the mode it was remembered for. */
        public String affinityServer;
        public String affinityMode;
        public boolean autoSearchAssociate = true;
        public boolean autoSearchStrict = true;
        public boolean autoSearchTmdb = false;
        /** Decoded TMDB key (not base64); empty disables the translation step. */
        public String tmdbApiKey = "";
    }

    public static final class Result {
        public final List<Comment> comments;
        /** Node that answered, or the site id for a direct extractor. */
        public final String server;
        public final String mode;
        public final String label;
        /** The playback page the association resolved to (360kan path only). */
        public final String playlink;
        public final Extra360Source.Candidate candidate;

        Result(List<Comment> comments, String server, String mode, String label, String playlink,
               Extra360Source.Candidate candidate) {
            this.comments = comments;
            this.server = server;
            this.mode = mode;
            this.label = label;
            this.playlink = playlink;
            this.candidate = candidate;
        }

        public boolean isEmpty() {
            return comments.isEmpty();
        }

        public static Result empty() {
            return new Result(new ArrayList<>(), null, null, null, null, null);
        }

        /** Affinity should be remembered when a community node answered. */
        public boolean isAffinityWorthRemembering() {
            return (MODE_API.equals(mode) || MODE_FALLBACK.equals(mode)) && server != null && !server.isEmpty();
        }
    }

    /** Site extractors, in the script's dispatch order. */
    public static List<DanmakuSource> siteSources() {
        return List.of(
                new BilibiliSource(),
                new BahamutSource(),
                new MgtvSource(),
                new IqiyiSource(),
                new TencentSource(),
                new YoukuSource());
    }

    /** URL playback chain. */
    public static Result forUrl(DanmakuHttp http, String query, Options options) {
        if (query == null || query.isEmpty()) return Result.empty();
        Options safe = options == null ? new Options() : options;
        for (DanmakuSource source : siteSources()) {
            if (!source.accepts(query)) continue;
            try {
                List<Comment> comments = source.fetch(query, http);
                if (comments != null && !comments.isEmpty()) {
                    return new Result(comments, source.id(), MODE_SITE, null, null, null);
                }
            } catch (Exception ignored) {
                // 站点直连失败必须静默回退到下一种来源。
            }
        }

        Result affinity = probeAffinity(http, query, safe);
        if (!affinity.isEmpty()) return affinity;

        Result extcomment = runExtcomment(http, query, safe);
        if (!extcomment.isEmpty()) return extcomment;

        return runFallback(http, query, safe);
    }

    /**
     * Manual-search variant of {@link #forUrl}: instead of returning the first source that answers,
     * every matching site extractor, the affinity node and every configured extcomment / fallback
     * node is queried, and each non-empty result is returned so the search dialog can list the
     * danmaku of all sources (兜底节点 included) side by side.
     */
    public static List<Result> collectAll(DanmakuHttp http, String query, Options options) {
        List<Result> results = new ArrayList<>();
        if (query == null || query.isEmpty()) return results;
        Options safe = options == null ? new Options() : options;

        for (DanmakuSource source : siteSources()) {
            if (!source.accepts(query)) continue;
            try {
                List<Comment> comments = source.fetch(query, http);
                if (comments != null && !comments.isEmpty()) {
                    results.add(new Result(comments, source.id(), MODE_SITE, null, null, null));
                }
            } catch (Exception ignored) {
                // 站点直连失败必须静默跳过，继续收集其余来源。
            }
        }

        Result affinity = probeAffinity(http, query, safe);
        if (!affinity.isEmpty()) results.add(affinity);
        // 亲和节点已经取过数据，完整回退链不再重复请求它。
        String probed = affinity.isEmpty() ? null : affinity.server;

        results.addAll(collectExtcomment(http, query, safe, probed));
        results.addAll(collectFallback(http, query, safe, probed));
        return results;
    }

    /** Runs every extcomment node in parallel and keeps each node that produced danmaku. */
    private static List<Result> collectExtcomment(DanmakuHttp http, String query, Options options, String probedServer) {
        List<String> servers = DanmakuServerPolicy.extcommentServers(options.apiServers, probedServer);
        if (servers.isEmpty()) return List.of();
        List<DanmakuHttp.Call> calls = new ArrayList<>();
        for (String server : servers) calls.add(ExtcommentSource.call(server, query, false));
        List<DanmakuHttp.Response> responses = DanmakuRequests.collect(http, calls, 3);
        List<Result> results = new ArrayList<>();
        for (int i = 0; i < servers.size(); i++) {
            DanmakuHttp.Response response = responses.get(i);
            if (response == null || !response.isSuccessful()) continue;
            DanmakuParser.Result parsed = DanmakuParser.normalize(response.text());
            if (!parsed.isEmpty()) results.add(new Result(parsed.comments, servers.get(i), MODE_API, null, null, null));
        }
        return results;
    }

    /** Runs every fallback node in parallel and keeps each node that produced danmaku. */
    private static List<Result> collectFallback(DanmakuHttp http, String query, Options options, String probedServer) {
        List<String> configured = options.fallbackServers == null ? List.of() : options.fallbackServers;
        List<String> servers = new ArrayList<>();
        for (String server : configured) {
            if (probedServer != null && DanmakuServerPolicy.sameServer(server, probedServer)) continue;
            if (!servers.contains(server)) servers.add(server);
        }
        if (servers.isEmpty()) return List.of();
        List<DanmakuHttp.Call> calls = new ArrayList<>();
        for (String server : servers) calls.add(FallbackSource.call(server, query));
        List<DanmakuHttp.Response> responses = DanmakuRequests.collect(http, calls, 3);
        List<Result> results = new ArrayList<>();
        for (int i = 0; i < servers.size(); i++) {
            DanmakuHttp.Response response = responses.get(i);
            if (response == null || !response.isSuccessful()) continue;
            DanmakuParser.Result parsed = DanmakuParser.normalize(response.text());
            if (!parsed.isEmpty()) results.add(new Result(parsed.comments, servers.get(i), MODE_FALLBACK, null, null, null));
        }
        return results;
    }

    /**
     * 并行版 URL 播放链：站点直连、亲和节点、每个 extcomment / fallback 节点各自独立并发请求，
     * 结果按「站点 → 亲和 → extcomment → fallback」的原优先级顺序交付，第一个非空来源胜出，
     * 其余在途请求随后被取消。单个节点挂起只消耗自己的超时预算，不会串行拖慢整条链。
     */
    public static Result forUrlConcurrent(DanmakuHttp http, String query, Options options) {
        if (query == null || query.isEmpty()) return Result.empty();
        Options safe = options == null ? new Options() : options;
        List<DanmakuSource> sites = new ArrayList<>();
        for (DanmakuSource source : siteSources()) if (source.accepts(query)) sites.add(source);
        String remembered = rememberedServer(safe);
        List<String> extServers = extcommentServersFor(safe, remembered);
        List<String> fbServers = fallbackServersFor(safe, remembered);
        if (sites.isEmpty() && !hasRememberedNode(safe) && extServers.isEmpty() && fbServers.isEmpty()) {
            return Result.empty();
        }
        ExecutorService pool = Executors.newCachedThreadPool();
        try {
            List<Future<Result>> siteFutures = new ArrayList<>();
            for (DanmakuSource source : sites) {
                siteFutures.add(pool.submit(() -> fetchSite(http, source, query)));
            }
            Future<Result> affinityFuture = hasRememberedNode(safe)
                    ? pool.submit(() -> probeRemembered(http, query, safe)) : null;
            List<Future<Result>> extFutures = new ArrayList<>();
            for (String server : extServers) {
                extFutures.add(pool.submit(() -> fetchExtcommentNode(http, server, query)));
            }
            List<Future<Result>> fbFutures = new ArrayList<>();
            for (String server : fbServers) {
                fbFutures.add(pool.submit(() -> fetchFallbackNode(http, server, query)));
            }
            long deadline = System.currentTimeMillis() + CHAIN_BUDGET_MS;
            for (Future<Result> future : siteFutures) {
                Result result = await(future, deadline);
                if (!result.isEmpty()) return result;
            }
            if (affinityFuture != null) {
                Result result = await(affinityFuture, deadline);
                if (!result.isEmpty()) return result;
            }
            for (Future<Result> future : extFutures) {
                Result result = await(future, deadline);
                if (!result.isEmpty()) return result;
            }
            for (Future<Result> future : fbFutures) {
                Result result = await(future, deadline);
                if (!result.isEmpty()) return result;
            }
            return Result.empty();
        } finally {
            pool.shutdownNow();
        }
    }

    /** Shared wall-clock budget of one concurrent URL chain; single sources keep their own HTTP timeouts. */
    private static final long CHAIN_BUDGET_MS = 20000L;

    private static Result await(Future<Result> future, long deadline) {
        long remaining = Math.max(1, deadline - System.currentTimeMillis());
        try {
            Result result = future.get(remaining, TimeUnit.MILLISECONDS);
            return result == null ? Result.empty() : result;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            return Result.empty();
        } catch (ExecutionException | TimeoutException e) {
            future.cancel(true);
            return Result.empty();
        }
    }

    /** True when an affinity node is configured and still among the configured servers. */
    public static boolean hasRememberedNode(Options options) {
        String server = options.affinityServer;
        String mode = options.affinityMode;
        if (server == null || server.isEmpty() || mode == null) return false;
        if (!MODE_API.equals(mode) && !MODE_FALLBACK.equals(mode)) return false;
        return DanmakuServerPolicy.isConfigured(server, options.apiServers)
                || DanmakuServerPolicy.isConfigured(server, options.fallbackServers);
    }

    /** The remembered node to exclude from the extcomment / fallback fan-out, or null. */
    public static String rememberedServer(Options options) {
        return hasRememberedNode(options) ? options.affinityServer : null;
    }

    /** One site extractor as an independent unit (single-source streaming / concurrent chain). */
    public static Result fetchSite(DanmakuHttp http, DanmakuSource source, String query) {
        try {
            List<Comment> comments = source.fetch(query, http);
            if (comments == null || comments.isEmpty()) return Result.empty();
            return new Result(comments, source.id(), MODE_SITE, null, null, null);
        } catch (Exception e) {
            return Result.empty();
        }
    }

    /** Public wrapper of the affinity probe, so callers can run it as an independent unit. */
    public static Result probeRemembered(DanmakuHttp http, String query, Options options) {
        return probeAffinity(http, query, options);
    }

    /** One extcomment node as an independent unit; failures return empty instead of throwing. */
    public static Result fetchExtcommentNode(DanmakuHttp http, String server, String query) {
        try {
            DanmakuParser.Result parsed = ExtcommentSource.fetch(http, server, query);
            return parsed.isEmpty() ? Result.empty()
                    : new Result(parsed.comments, server, MODE_API, null, null, null);
        } catch (Exception e) {
            return Result.empty();
        }
    }

    /** One fallback node as an independent unit; failures return empty instead of throwing. */
    public static Result fetchFallbackNode(DanmakuHttp http, String server, String query) {
        try {
            DanmakuParser.Result parsed = FallbackSource.fetch(http, server, query);
            return parsed.isEmpty() ? Result.empty()
                    : new Result(parsed.comments, server, MODE_FALLBACK, null, null, null);
        } catch (Exception e) {
            return Result.empty();
        }
    }

    /** extcomment-capable api_server entries, minus the probed affinity node. */
    public static List<String> extcommentServersFor(Options options, String probedServer) {
        return DanmakuServerPolicy.extcommentServers(options.apiServers, probedServer);
    }

    /** fallback nodes, deduplicated and minus the probed affinity node. */
    public static List<String> fallbackServersFor(Options options, String probedServer) {
        List<String> configured = options.fallbackServers == null ? List.of() : options.fallbackServers;
        List<String> servers = new ArrayList<>();
        for (String server : configured) {
            if (probedServer != null && DanmakuServerPolicy.sameServer(server, probedServer)) continue;
            if (!servers.contains(server)) servers.add(server);
        }
        return servers;
    }

    /** Display label of a chain source; the search dialog groups by it and the history stores it. */
    public static String label(String mode, String server) {
        return mode + ":" + (server == null ? "query" : server);
    }

    /** Splits a chain source label back into {@code [mode, server]}, or null when it is not one. */
    public static String[] parseLabel(String label) {
        if (label == null) return null;
        int colon = label.indexOf(':');
        if (colon <= 0) return null;
        String mode = label.substring(0, colon);
        String server = label.substring(colon + 1);
        if (!MODE_SITE.equals(mode) && !MODE_API.equals(mode) && !MODE_FALLBACK.equals(mode) && !MODE_EXTRA.equals(mode)) {
            return null;
        }
        return new String[]{mode, server};
    }

    /**
     * Re-runs the manual-search source the user picked for a new query, so the same show keeps
     * loading that source. A removed, unconfigured or failing source returns empty and the caller
     * falls back to the default chain.
     */
    public static Result resolve(DanmakuHttp http, String query, Options options, String label) {
        String[] parsed = parseLabel(label);
        if (parsed == null || query == null || query.isEmpty()) return Result.empty();
        Options safe = options == null ? new Options() : options;
        String mode = parsed[0];
        String server = parsed[1];
        try {
            if (MODE_SITE.equals(mode)) {
                for (DanmakuSource source : siteSources()) {
                    if (!source.id().equals(server)) continue;
                    if (!source.accepts(query)) return Result.empty();
                    List<Comment> comments = source.fetch(query, http);
                    return comments == null || comments.isEmpty() ? Result.empty()
                            : new Result(comments, source.id(), MODE_SITE, null, null, null);
                }
                return Result.empty();
            }
            if (MODE_API.equals(mode)) {
                if (!DanmakuServerPolicy.isConfigured(server, safe.apiServers)) return Result.empty();
                DanmakuParser.Result result = ExtcommentSource.fetch(http, server, query);
                return result.isEmpty() ? Result.empty() : new Result(result.comments, server, MODE_API, null, null, null);
            }
            if (MODE_FALLBACK.equals(mode)) {
                if (!DanmakuServerPolicy.isConfigured(server, safe.fallbackServers)) return Result.empty();
                DanmakuParser.Result result = FallbackSource.fetch(http, server, query);
                return result.isEmpty() ? Result.empty() : new Result(result.comments, server, MODE_FALLBACK, null, null, null);
            }
        } catch (Exception ignored) {
            // 记住的来源失效 → 由调用方回落到默认来源链。
        }
        return Result.empty();
    }

    private static Result probeAffinity(DanmakuHttp http, String query, Options options) {
        String server = options.affinityServer;
        String mode = options.affinityMode;
        if (server == null || server.isEmpty() || mode == null) return Result.empty();
        // A node the user removed must not be probed again.
        if (!MODE_API.equals(mode) && !MODE_FALLBACK.equals(mode)) return Result.empty();
        if (!DanmakuServerPolicy.isConfigured(server, options.apiServers)
                && !DanmakuServerPolicy.isConfigured(server, options.fallbackServers)) {
            return Result.empty();
        }
        try {
            DanmakuParser.Result parsed = MODE_API.equals(mode)
                    ? ExtcommentSource.probe(http, server, query)
                    : FallbackSource.fetch(http, server, query);
            if (!parsed.isEmpty()) {
                return new Result(parsed.comments, server, mode, null, null, null);
            }
        } catch (Exception ignored) {
            // 记住的节点失效 → 继续完整回退链。
        }
        return Result.empty();
    }

    private static Result runExtcomment(DanmakuHttp http, String query, Options options) {
        List<String> servers = DanmakuServerPolicy.extcommentServers(options.apiServers, null);
        if (servers.isEmpty()) return Result.empty();
        List<DanmakuHttp.Call> calls = new ArrayList<>();
        for (String server : servers) calls.add(ExtcommentSource.call(server, query, false));
        List<DanmakuHttp.Response> responses = DanmakuRequests.collect(http, calls, 3);
        for (int i = 0; i < servers.size(); i++) {
            DanmakuHttp.Response response = responses.get(i);
            if (response == null || !response.isSuccessful()) continue;
            DanmakuParser.Result parsed = DanmakuParser.normalize(response.text());
            if (!parsed.isEmpty()) {
                return new Result(parsed.comments, servers.get(i), MODE_API, null, null, null);
            }
        }
        return Result.empty();
    }

    private static Result runFallback(DanmakuHttp http, String query, Options options) {
        List<String> servers = options.fallbackServers == null ? List.of() : options.fallbackServers;
        for (String server : servers) {
            try {
                DanmakuParser.Result parsed = FallbackSource.fetch(http, server, query);
                if (!parsed.isEmpty()) {
                    return new Result(parsed.comments, server, MODE_FALLBACK, null, null, null);
                }
            } catch (Exception ignored) {
                // 下一个兜底节点
            }
        }
        return Result.empty();
    }

    /**
     * 360kan association: parse the title, try each candidate search title, keep only a strict
     * candidate, resolve its episode page and run the url chain on it.
     */
    public static Result forTitleAssociation(DanmakuHttp http, String title, Integer episode, Options options) {
        Options safe = options == null ? new Options() : options;
        if (!safe.autoSearchAssociate) return Result.empty();
        if (title == null || title.isEmpty() || episode == null) return Result.empty();

        String translated = null;
        if (safe.autoSearchTmdb && !Extra360Source.isChinese(title) && !safe.tmdbApiKey.isEmpty()) {
            translated = TmdbClient.title(http, safe.tmdbApiKey, title, "tv");
        }
        for (String searchTitle : Extra360Source.buildAutoSearchTitles(title, safe.autoSearchTmdb, translated)) {
            Extra360Source.SearchResult search = Extra360Source.search(http, searchTitle, null);
            // Selection is always strict (the script's auto_search_strict is fixed to yes): an exact
            // title, a unique work and an explicit episode are required, otherwise nothing is bound.
            Extra360Source.Candidate candidate = Extra360Source.chooseStrict(search, searchTitle);
            if (candidate == null) continue;
            String playlink = Extra360Source.resolveEpisode(http, search, candidate, episode);
            if (playlink == null) continue;
            Result chained = forUrlConcurrent(http, playlink, safe);
            if (chained.isEmpty()) {
                return new Result(new ArrayList<>(), candidate.site, MODE_EXTRA,
                        Extra360Source.normalizeAutoTitle(candidate.title), playlink, candidate);
            }
            return new Result(chained.comments, chained.server, MODE_EXTRA,
                    Extra360Source.normalizeAutoTitle(candidate.title), playlink, candidate);
        }
        return Result.empty();
    }

    /**
     * Reuses the 360kan association already stored in the history ({@code history.json[show].extra})
     * instead of re-running the strict title search: the candidate id/site identifies the work, so
     * the requested episode's page can be resolved directly and fed to the url chain.
     */
    public static Result forStoredExtra(DanmakuHttp http, DanmakuHistoryStore.Extra extra, Integer episode, Options options) {
        Extra360Source.Candidate candidate = candidateOf(extra);
        if (candidate == null || episode == null) return Result.empty();
        String playlink = Extra360Source.resolveEpisode(http, new Extra360Source.SearchResult(), candidate, episode);
        if (playlink == null) return Result.empty();
        Result chained = forUrlConcurrent(http, playlink, options);
        String label = Extra360Source.normalizeAutoTitle(candidate.title);
        if (chained.isEmpty()) {
            return new Result(new ArrayList<>(), candidate.site, MODE_EXTRA, label, playlink, candidate);
        }
        return new Result(chained.comments, chained.server, MODE_EXTRA, label, playlink, candidate);
    }

    /** Rebuilds the 360kan candidate stored by {@code rememberHistory} (no strict search needed). */
    private static Extra360Source.Candidate candidateOf(DanmakuHistoryStore.Extra extra) {
        if (extra == null || extra.id == null || extra.id.isEmpty()) return null;
        if (extra.site == null || extra.site.isEmpty()) return null;
        if (extra.classType == null || extra.classType.isEmpty()) return null;
        String title = extra.title == null ? "" : extra.title;
        String siteName = extra.siteName;
        if (siteName == null || siteName.isEmpty()) {
            for (String[] source : Extra360Source.SOURCE_ORDER) if (source[1].equals(extra.site)) siteName = source[0];
        }
        return new Extra360Source.Candidate(title, extra.classType, extra.id, extra.site, siteName, extra.playlink, extra.year);
    }
}
