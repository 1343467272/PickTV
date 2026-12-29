package com.fongmi.android.tv.api;

import android.net.Uri;
import android.text.TextUtils;

import androidx.collection.ArrayMap;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.bean.Danmaku;
import com.fongmi.android.tv.impl.ApiCallback;
import com.fongmi.android.tv.setting.DanmakuSetting;
import com.fongmi.android.tv.utils.ResUtil;
import com.fongmi.android.tv.utils.Task;
import com.fongmi.android.tv.api.danmaku.Comment;
import com.fongmi.android.tv.api.danmaku.DanmakuHistoryStore;
import com.fongmi.android.tv.api.danmaku.DanmakuHttp;
import com.fongmi.android.tv.api.danmaku.DanmakuLocalSaver;
import com.fongmi.android.tv.api.danmaku.DanmakuManualSourceStore;
import com.fongmi.android.tv.api.danmaku.DanmakuParser;
import com.fongmi.android.tv.api.danmaku.DanmakuPipeline;
import com.fongmi.android.tv.api.danmaku.DanmakuSource;
import com.fongmi.android.tv.api.danmaku.DanmakuSourceChain;
import com.fongmi.android.tv.impl.DanmakuStreamListener;
import com.github.catvod.net.OkHttp;
import com.github.catvod.utils.Trans;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import okhttp3.Call;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

public class DanmakuApi {

    private static final String TAG = DanmakuApi.class.getSimpleName();
    private static final int MAX_RESPONSE_BYTES = 2 * 1024 * 1024;
    private static final int MAX_ANIMES = 12;
    private static final int DETAIL_CONCURRENCY = 4;
    /** Per-request budget; a slow api_server is abandoned so the next one can run. */
    private static final long TIMEOUT_MS = 15000L;
    /**
     * 自动加载整条链的墙钟预算：各阶段并发执行、按原优先级顺序交付，预算用尽即放弃尚未
     * 返回的阶段，避免单个挂起 API 把加载时间拖成各阶段串行超时之和。
     */
    private static final long AUTO_BUDGET_MS = 25000L;
    /** 目录接口并行竞速的总预算（单个接口自身超时 15s，含 404 回退重试的余量）。 */
    private static final long SERVERS_BUDGET_MS = 25000L;
    private static final int HASH_BYTES = 16 * 1024 * 1024;
    private static final String DUMMY_HASH = "a1b2c3d4e5f67890abcd1234ef567890";
    private static final okhttp3.MediaType JSON = okhttp3.MediaType.parse("application/json; charset=utf-8");
    private static final DanmakuCatalogCache CATALOG_CACHE = new DanmakuCatalogCache();
    private static final AtomicInteger REQUEST_ID = new AtomicInteger();
    /** 流式搜索的独立单元（站点/节点/接口/360kan）共用的工作池，与编排线程隔离避免自饿死。 */
    private static final ExecutorService STREAM_POOL = Executors.newFixedThreadPool(24);
    /** 目录接口并行竞速专用池，避免与 STREAM_POOL 上的阶段任务互相嵌套等待。 */
    private static final ExecutorService SERVERS_POOL = Executors.newFixedThreadPool(12);

    private static OkHttpClient client() {
        return OkHttp.client(TIMEOUT_MS);
    }

    private static Call call(String url) {
        return client().newCall(new Request.Builder().url(url).tag(TAG).build());
    }

    private static Call post(String url, RequestBody body) {
        return client().newCall(new Request.Builder().url(url).post(body).tag(TAG).build());
    }

    /** OkHttp implementation of the pure source layer's transport seam. */
    private static final class OkHttpTransport implements DanmakuHttp {

        @Override
        public DanmakuHttp.Response execute(DanmakuHttp.Call call) throws Exception {
            OkHttpClient client = OkHttp.client(Math.max(call.connectTimeoutMs, call.readTimeoutMs));
            Request.Builder builder = new Request.Builder().url(call.url).tag(TAG);
            for (Map.Entry<String, String> header : call.headers.entrySet()) {
                builder.header(header.getKey(), header.getValue());
            }
            if ("POST".equalsIgnoreCase(call.method)) {
                okhttp3.MediaType type = okhttp3.MediaType.parse(call.contentType == null
                        ? "application/x-www-form-urlencoded" : call.contentType);
                builder.post(RequestBody.create(type, call.body == null ? "" : call.body));
            }
            try (okhttp3.Response response = client.newCall(builder.build()).execute()) {
                Map<String, List<String>> headers = new LinkedHashMap<>();
                for (String name : response.headers().names()) {
                    headers.put(name.toLowerCase(Locale.ROOT), response.headers(name));
                }
                byte[] body = response.body() == null ? new byte[0] : readLimited(response.body().byteStream());
                if (call.failOnError && !response.isSuccessful()) throw new IOException("HTTP " + response.code());
                return new DanmakuHttp.Response(response.code(), body, headers);
            }
        }

        private byte[] readLimited(InputStream input) throws IOException {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int total = 0;
            int read;
            while ((read = input.read(buffer)) != -1) {
                total += read;
                if (total > MAX_RESPONSE_BYTES) throw new IOException("弹幕 API 响应过大");
                output.write(buffer, 0, read);
            }
            return output.toByteArray();
        }
    }

    private static final DanmakuHttp HTTP = new OkHttpTransport();

    /**
     * 「自动加载弹幕」对这部剧是否开启：本剧单独设置过就按本剧的，否则跟随设置页的全局开关。
     * 一部剧的设置只影响它自己的所有集数，不会连累别的剧。
     */
    public static boolean isAutoLoadEnabled(String name) {
        if (!DanmakuSetting.isLoad()) return false;
        Boolean override = DanmakuPipeline.autoLoadOverride(contextKey(name));
        return override != null ? override : DanmakuSetting.isAuto();
    }

    /** 本剧是否单独设置过；true 时全局「自动搜索」开关不再影响它。 */
    public static boolean hasAutoLoadOverride(String name) {
        return DanmakuPipeline.autoLoadOverride(contextKey(name)) != null;
    }

    /** 只为这一部剧打开/关闭自动加载，其它剧保持各自的设置。 */
    public static void setAutoLoadOverride(String name, boolean enabled) {
        DanmakuPipeline.rememberAutoLoad(contextKey(name), enabled);
    }

    /** 取消本剧的单独设置，恢复跟随全局开关。 */
    public static void clearAutoLoadOverride(String name) {
        DanmakuPipeline.forgetAutoLoad(contextKey(name));
    }

    /** 单独开启自动加载弹幕的剧数：设置页用它提示全局开关管不到这些剧。 */
    public static int autoLoadOverrideCount() {
        return DanmakuPipeline.autoLoadOverrideCount();
    }

    /**
     * At least one danmaku source has to be usable: an ordered api_server list, a fallback node or
     * the 360kan association (the WinUI script's sources are independent of dandanplay).
     */
    public static boolean canSearch(String name) {
        if (!isAutoLoadEnabled(name)) return false;
        if (!DanmakuSetting.getEffectiveApiUrls().isEmpty()) return true;
        if (!DanmakuSetting.getEffectiveFallbackUrls().isEmpty()) return true;
        return DanmakuSetting.isAutoSearchAssociate();
    }

    /**
     * Auto-load gate: a source chain has to be usable and the media kind enabled
     * ({@code autoload_for_url} / {@code autoload_local_danmaku} in the script's options).
     */
    public static boolean canAutoLoad(String playbackUrl, String name) {
        if (!canSearch(name)) return false;
        return localFile(playbackUrl) == null ? DanmakuSetting.isAutoLoadForUrl() : DanmakuSetting.isAutoLoadLocal();
    }

    /** True when the url points at a local file, so danmaku can be saved beside it. */
    public static boolean isLocal(String playbackUrl) {
        return localFile(playbackUrl) != null;
    }

    /** Stable key grouping the episodes of one show for the association history / affinity. */
    static String contextKey(String name) {
        String key = DanmakuMatcher.key(name);
        return key.isEmpty() ? "default" : key;
    }

    /** Adds a chain result as a cached catalogue entry and persists affinity/history. */
    private static void materializeChain(List<Danmaku> found, DanmakuSourceChain.Result result, String context,
                                         String query, String name, String episode, String episodeId) {
        materializeChain(found, result, context, query, name, episode, episodeId, true);
    }

    /**
     * Adds a chain result as a cached catalogue entry. When several sources answer (manual
     * "all sources" search) only the first community node should be remembered, so {@code remember}
     * is false for the rest.
     */
    private static void materializeChain(List<Danmaku> found, DanmakuSourceChain.Result result, String context,
                                         String query, String name, String episode, String episodeId, boolean remember) {
        if (result == null || result.isEmpty()) return;
        Integer number = episodeNumber(episode);
        String source = DanmakuSourceChain.label(result.mode, result.server);
        Danmaku cached = DanmakuPipeline.toDanmaku(result.comments, query, source,
                name + (TextUtils.isEmpty(episode) ? "" : " · " + episode),
                result.candidate == null ? name : result.candidate.title, episode, number, episodeId);
        if (cached == null) return;
        if (remember) {
            DanmakuPipeline.rememberAffinity(context, query, result);
            DanmakuPipeline.rememberHistory(context, result, name, number, episodeId);
        }
        found.add(cached);
    }

    /**
     * Downloads a catalogue entry that still points at a remote comment url, so every source goes
     * through the same chConvert / blacklist / merge / smart_color pipeline before rendering.
     * Used by the automatic search, whose historical {@code "dandanplay"} source label is kept.
     */
    private static List<Danmaku> materialize(List<Danmaku> items, String name, String episode) {
        return materialize(items, name, episode, false);
    }

    /**
     * Same as {@link #materialize(List, String, String)} but able to keep each entry's own source
     * label. Only the manual search uses this, for the single entry the user picked, so the source
     * stays the one shown in the dialog instead of being rewritten to {@code "dandanplay"}.
     */
    private static List<Danmaku> materialize(List<Danmaku> items, String name, String episode, boolean keepSource) {
        List<Danmaku> result = new ArrayList<>();
        for (Danmaku item : items) {
            if (item == null || item.isEmpty()) continue;
            String url = item.getUrl();
            if (url.startsWith("file:") || url.startsWith("content:")) {
                result.add(item);
                continue;
            }
            try {
                DanmakuHttp.Response response = HTTP.execute(DanmakuHttp.Call.get(url)
                        .header("Accept", "application/json, text/xml, */*")
                        .header("User-Agent", DanmakuSetting.getUserAgent())
                        .timeouts((int) TIMEOUT_MS, (int) TIMEOUT_MS));
                if (response == null || !response.isSuccessful()) {
                    result.add(item);
                    continue;
                }
                List<Comment> comments = DanmakuParser.normalize(response.text()).comments;
                Integer number = item.getEpisodeNumber() == null ? episodeNumber(episode) : item.getEpisodeNumber();
                String source = keepSource ? item.getSource() : "dandanplay";
                Danmaku cached = DanmakuPipeline.toDanmaku(comments, url, source,
                        item.getName(), item.getAnimeTitle().isEmpty() ? name : item.getAnimeTitle(),
                        item.getEpisodeName().isEmpty() ? episode : item.getEpisodeName(),
                        number, item.getEpisodeId());
                result.add(cached != null ? cached : item);
            } catch (Exception e) {
                // 下载/解析失败时保留原始远端地址，渲染器仍可自行拉取。
                result.add(item);
            }
        }
        return result;
    }

    public static void cancel() {
        REQUEST_ID.incrementAndGet();
        OkHttp.cancel(client(), TAG);
        OkHttp.cancel(TAG);
    }

    public static void search(String name, String episode, Consumer<Danmaku> found) {
        search(name, episode, items -> items.stream().findFirst().ifPresent(found), error -> {});
    }

    public static void search(String name, String episode, Consumer<List<Danmaku>> success, Consumer<Exception> error) {
        int requestId = begin();
        execute(requestId, () -> {
            String context = contextKey(name);
            return searchViaServers(requestId, name, episode, targetEpisodeNumber(context, episode));
        }, success, error);
    }

    /**
     * Variant that first tries a dandanplay file-hash match when the playback url
     * points at a local file, mirroring yaozhi-mpv's {@code match_file}. Hash
     * matching is only possible for local media, so any miss silently falls back to
     * the normal title search.
     */
    public static void search(String name, String episode, String playbackUrl, Consumer<Danmaku> found) {
        search(name, episode, playbackUrl, items -> items.stream().findFirst().ifPresent(found), error -> {});
    }

    public static void search(String name, String episode, String playbackUrl, Consumer<List<Danmaku>> success, Consumer<Exception> error) {
        int requestId = begin();
        execute(requestId, () -> {
            String context = contextKey(name);
            // 集数修正：同一影视剧手动长按记住的参照条目，把本剧集数换算成弹幕作品的集数。
            Integer target = targetEpisodeNumber(context, episode);
            DanmakuSourceChain.Options options = DanmakuPipeline.options(context, playbackUrl);
            boolean local = localFile(playbackUrl) != null;
            // 各阶段并发执行、按原优先级顺序交付（hash → 记住来源 → URL 链 → 目录 → 360kan）：
            // 单个 API 挂起只消耗自己的预算，不再串行拖慢整条链；高优先级阶段先返回就取消其余。
            Future<List<Danmaku>> preferredF = local ? null : STREAM_POOL
                    .submit(() -> searchPreferred(requestId, name, episode, playbackUrl, context, options, target));
            Future<DanmakuSourceChain.Result> chainF = local ? null : STREAM_POOL
                    .submit(() -> DanmakuSourceChain.forUrlConcurrent(HTTP, playbackUrl, options));
            Future<List<Danmaku>> catalogF = STREAM_POOL
                    .submit(() -> searchViaServers(requestId, name, episode, target));
            Future<DanmakuSourceChain.Result> extraF = STREAM_POOL
                    .submit(() -> DanmakuSourceChain.forTitleAssociation(HTTP, name, target, options));
            long deadline = System.currentTimeMillis() + AUTO_BUDGET_MS;
            // 1. 本地文件：16MiB 哈希匹配（脚本 get_danmaku_with_hash）。
            List<Danmaku> found = new ArrayList<>(searchByHash(requestId, name, episode, playbackUrl, target));
            // 2. 手动搜索记住的来源优先：同一影视剧后续都先加载该来源（脚本 history 的 from_history）。
            if (found.isEmpty() && preferredF != null) found.addAll(awaitList(preferredF, deadline));
            if (REQUEST_ID.get() != requestId) return List.of();
            // 3. 默认完整链：站点直连 → affinity → extcomment → fallback；本地文件跳过（脚本同语义）。
            if (found.isEmpty() && chainF != null) {
                materializeChain(found, awaitResult(chainF, deadline), context, playbackUrl, name, episode, null);
            }
            if (REQUEST_ID.get() != requestId) return List.of();
            // 4. dandanplay / LogVar 标题目录搜索。
            Exception lastError = null;
            if (found.isEmpty()) {
                try {
                    found.addAll(awaitList(catalogF, deadline));
                } catch (Exception e) {
                    // 目录接口失败不阻断后续的 360kan 关联；整条链都空时再上报。
                    lastError = e;
                }
            }
            if (REQUEST_ID.get() != requestId) return List.of();
            // 5. 严格 360kan 自动关联（脚本 match_anime → auto_associate_extra_danmaku）。
            if (found.isEmpty()) {
                materializeChain(found, awaitResult(extraF, deadline), context, playbackUrl, name, episode, null);
            }
            // 胜出阶段已确定，取消其余在途阶段，省流量也防止它们继续拖住后续请求。
            cancelAll(preferredF, chainF, catalogF, extraF);
            if (REQUEST_ID.get() != requestId) return List.of();
            if (found.isEmpty() && lastError != null) throw lastError;
            return materialize(found, name, episode);
        }, success, error);
    }

    /** Waits a stage future until the deadline; timeout yields an empty result, failures rethrow. */
    private static List<Danmaku> awaitList(Future<List<Danmaku>> future, long deadline) throws Exception {
        long remaining = deadline - System.currentTimeMillis();
        if (remaining <= 0) {
            future.cancel(true);
            return List.of();
        }
        try {
            List<Danmaku> result = future.get(remaining, TimeUnit.MILLISECONDS);
            return result == null ? List.of() : result;
        } catch (TimeoutException e) {
            future.cancel(true);
            return List.of();
        } catch (ExecutionException e) {
            if (e.getCause() instanceof Exception cause) throw cause;
            throw new IOException(e.getCause() == null ? "弹幕搜索失败" : e.getCause().getMessage(), e.getCause());
        } catch (InterruptedException e) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            return List.of();
        }
    }

    /** Waits a chain-stage future until the deadline; timeout and failures both yield empty. */
    private static DanmakuSourceChain.Result awaitResult(Future<DanmakuSourceChain.Result> future, long deadline) {
        long remaining = Math.max(1, deadline - System.currentTimeMillis());
        try {
            DanmakuSourceChain.Result result = future.get(remaining, TimeUnit.MILLISECONDS);
            return result == null ? DanmakuSourceChain.Result.empty() : result;
        } catch (InterruptedException e) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            return DanmakuSourceChain.Result.empty();
        } catch (ExecutionException | TimeoutException e) {
            future.cancel(true);
            return DanmakuSourceChain.Result.empty();
        }
    }

    private static void cancelAll(Future<?>... futures) {
        for (Future<?> future : futures) if (future != null) future.cancel(true);
    }

    /**
     * Reuses the source the user picked in the manual search dialog. A site / extcomment / fallback
     * source is re-fetched directly, a 360kan association re-runs the film lookup and a catalogue
     * preference runs the catalogue endpoints first. An empty result lets the default chain run.
     */
    private static List<Danmaku> searchPreferred(int requestId, String name, String episode, String playbackUrl,
                                                 String context, DanmakuSourceChain.Options options, Integer target) {
        DanmakuManualSourceStore.Record preferred = DanmakuPipeline.manualSource(context);
        if (preferred == null || preferred.source.isEmpty()) return List.of();
        List<Danmaku> found = new ArrayList<>();
        String mode = preferred.mode == null ? "" : preferred.mode;
        if (DanmakuSourceChain.MODE_EXTRA.equals(mode)) {
            Integer number = target;
            // Reuse the stored 360kan candidate (id/site) instead of re-running the strict title
            // search, which fails when the vod name no longer matches the searched keyword.
            DanmakuHistoryStore.Record record = DanmakuPipeline.historyRecord(context);
            DanmakuHistoryStore.Extra association = record == null ? null : record.extra;
            DanmakuSourceChain.Result stored = association == null ? DanmakuSourceChain.Result.empty()
                    : DanmakuSourceChain.forStoredExtra(HTTP, association, number, options);
            if (REQUEST_ID.get() != requestId) return List.of();
            materializeChain(found, stored, context, playbackUrl, name, episode, null);
            if (!found.isEmpty()) return found;
            DanmakuSourceChain.Result extra = DanmakuSourceChain.forTitleAssociation(HTTP, name, number, options);
            if (REQUEST_ID.get() != requestId) return List.of();
            materializeChain(found, extra, context, playbackUrl, name, episode, null);
            return found;
        }
        if (DanmakuSourceChain.MODE_SITE.equals(mode) || DanmakuSourceChain.MODE_API.equals(mode)
                || DanmakuSourceChain.MODE_FALLBACK.equals(mode)) {
            DanmakuSourceChain.Result result = DanmakuSourceChain.resolve(HTTP, playbackUrl, options, preferred.source);
            if (REQUEST_ID.get() != requestId) return List.of();
            materializeChain(found, result, context, playbackUrl, name, episode, null);
            return found;
        }
        // 目录来源：手动搜索按站点分组列出「bilibili / 优酷 / dandan …」，记住的就是这个站点名，
        // 所以这里重跑完整目录、只保留同一来源，再在该来源里匹配集数。否则集数匹配器可以挑另一个
        // 来源，用户会觉得「记住所选来源」失效了（5.5.21 起目录结果只有一条时靠回落恰好还能复现，
        // 5.5.25 手动搜索改成列出全部来源后就复现不出来了）。
        try {
            // 目录来源：手动搜索按站点分组列出「bilibili / 优酷 / dandan …」，记住的就是这个站点名。
            // 同一站点下往往有多部标题前缀相同、评分几乎一样的作品（斗破苍穹 / 斗破苍穹·止戈 /
            // 斗破苍穹年番），而且用户手动搜索时用的关键词常常比视频名更具体（例如「斗破苍穹 第1季」），
            // 用视频名重搜根本命不中当初选的那一部。所以优先按记住的作品 id 直接取该作品的分集，
            // 没有 id 时再尝试用作品名推导关键词重搜；最后才退回整个站点。
            List<Danmaku> scoped = List.of();
            if (!preferred.animeId.isEmpty()) {
                scoped = DanmakuManualSourceStore.bySource(
                        loadAnimeById(requestId, preferred.animeId, preferred.source, preferred.animeTitle),
                        preferred.source);
            }
            if (scoped.isEmpty()) {
                String keyword = preferred.animeTitle.isEmpty() ? name : deriveCatalogueQuery(preferred.animeTitle);
                List<Danmaku> catalog = searchCatalogAll(requestId, keyword, episode);
                if (REQUEST_ID.get() != requestId) return List.of();
                scoped = DanmakuManualSourceStore.bySource(catalog, preferred.source);
                if (!preferred.animeTitle.isEmpty() && !scoped.isEmpty()) {
                    List<Danmaku> sameAnime = DanmakuManualSourceStore.byAnimeTitle(scoped, preferred.animeTitle);
                    if (!sameAnime.isEmpty()) scoped = sameAnime;
                }
            }
            Danmaku match = DanmakuMatcher.match(scoped, name, target);
            if (match != null) found.add(match);
        } catch (Exception ignored) {
            // 记住的目录接口失效 → 回落到默认来源链。
        }
        return found;
    }

    /**
     * Full catalogue for the manual search: every source the configured catalogue endpoint returns,
     * without downloading any comment file (the dialog materializes only what the user picks).
     */
    private static List<Danmaku> searchCatalogAll(int requestId, String name, String episode) throws Exception {
        return searchServers(requestId, (endpoint) -> searchCatalogEndpoint(requestId, endpoint, name, episode));
    }

    /** Called when the user picks a source in the manual search dialog (「同一影视剧都加载该来源」). */
    public static void rememberManualSource(String name, Danmaku item) {
        if (item == null || item.getSource().isEmpty()) return;
        String[] parsed = DanmakuSourceChain.parseLabel(item.getSource());
        String context = contextKey(name);
        DanmakuPipeline.rememberManualSource(context, item.getSource(),
                parsed == null ? "" : parsed[0], parsed == null ? "" : parsed[1],
                item.getAnimeTitle(), item.getAnimeId());
    }

    /** True when this show already defaults to the entry's source (the long-press marker). */
    public static boolean isDefaultSource(String name, Danmaku item) {
        if (item == null || item.getSource().isEmpty()) return false;
        DanmakuManualSourceStore.Record record = DanmakuPipeline.manualSource(contextKey(name));
        return DanmakuManualSourceStore.same(record, item.getSource(), item.getAnimeTitle(), item.getAnimeId());
    }

    /**
     * Long-press on a danmaku row in the manual search: uses the picked entry as the reference for
     * this show's 集数修正 (the entry's episode number becomes the episode number the current video
     * episode maps to) and remembers the picked source/work as the show's default, so later
     * episodes keep loading the same work with the corrected numbering. Long-pressing the same
     * reference again forgets both (长按修正 / 再次长按撤销).
     *
     * @param delta the entry's episode number minus the current video episode number; null when
     *              either side has no recognisable episode number (only the source is remembered).
     * @return true when the reference is now remembered, false when it was cancelled.
     */
    public static boolean toggleManualReference(String name, Danmaku item, Integer delta) {
        if (item == null || item.getSource().isEmpty()) return false;
        String context = contextKey(name);
        DanmakuManualSourceStore.Record record = DanmakuPipeline.manualSource(context);
        if (DanmakuManualSourceStore.sameReference(record, item.getSource(), item.getAnimeTitle(), item.getAnimeId(), delta)) {
            DanmakuPipeline.forgetManualSource(context);
            return false;
        }
        String[] parsed = DanmakuSourceChain.parseLabel(item.getSource());
        DanmakuPipeline.rememberManualReference(context, item.getSource(),
                parsed == null ? "" : parsed[0], parsed == null ? "" : parsed[1],
                item.getAnimeTitle(), item.getAnimeId(), delta == null ? 0 : delta);
        return true;
    }

    /**
     * Long-press in the manual search: makes the picked source this show's default, or forgets it
     * when it already is (长按设置 / 再次长按撤销).
     *
     * @return true when the source is now the show's default, false when it was cancelled.
     */
    public static boolean toggleDefaultSource(String name, Danmaku item) {
        if (item == null || item.getSource().isEmpty()) return false;
        if (isDefaultSource(name, item)) {
            DanmakuPipeline.forgetManualSource(contextKey(name));
            return false;
        }
        rememberManualSource(name, item);
        return true;
    }

    /**
     * Manual search: unlike playback (which stops at the first source that answers), this collects
     * the danmaku of <em>every</em> yaozhi-mpv source — all matching site extractors, extcomment
     * nodes and fallback nodes (兜底节点) — plus the catalogue endpoints and the 360kan association,
     * so the search dialog never depends on a single configured "搜索接口".
     */
    public static void searchAll(String name, String episode, String playbackUrl, String title,
                                 Consumer<List<Danmaku>> success, Consumer<Exception> error) {
        int requestId = begin();
        execute(requestId, () -> {
            // The history/affinity key is the vod name, not the (editable) search keyword: the
            // candidate stored here is later reused for the same show, and the pick is remembered
            // under the same key by DanmakuSearchDialog.
            String context = contextKey(TextUtils.isEmpty(title) ? name : title);
            Integer target = targetEpisodeNumber(context, episode);
            List<Danmaku> found = new ArrayList<>();
            DanmakuSourceChain.Options options = DanmakuPipeline.options(context, playbackUrl);
            if (!TextUtils.isEmpty(playbackUrl)) {
                List<DanmakuSourceChain.Result> chains = DanmakuSourceChain.collectAll(HTTP, playbackUrl, options);
                if (REQUEST_ID.get() != requestId) return List.of();
                // Only the first community node that answered is worth remembering for later episodes;
                // the remaining sources are still materialized so the dialog can show them all.
                boolean remembered = false;
                for (DanmakuSourceChain.Result chain : chains) {
                    boolean remember = !remembered && chain.isAffinityWorthRemembering();
                    materializeChain(found, chain, context, playbackUrl, name, episode, null, remember);
                    if (remember) remembered = true;
                }
            }
            Exception lastError = null;
            try {
                // 手动搜索要展示「所有来源」：这里用完整目录 searchCatalogEndpoint，而不是
                // 只取最佳匹配的 searchViaServers，否则搜索接口返回的多个来源只会剩下一条。
                found.addAll(searchCatalogAll(requestId, name, episode));
            } catch (Exception e) {
                lastError = e;
            }
            if (REQUEST_ID.get() != requestId) return List.of();
            DanmakuSourceChain.Result extra = DanmakuSourceChain.forTitleAssociation(HTTP, name,
                    target, options);
            if (REQUEST_ID.get() != requestId) return List.of();
            materializeChain(found, extra, context, playbackUrl, name, episode, null);
            if (found.isEmpty() && lastError != null) throw lastError;
            // 目录结果保留远端地址直接返回，避免为了列出「所有来源」把成百条评论文件全部下载；
            // 用户在弹窗里选中某条时，再由 materializeSelection 按需处理后播放。
            return found;
        }, success, error);
    }

    /**
     * 流式手动搜索：与 {@link #searchAll} 收集同一批来源，但每个来源（站点直连、亲和节点、
     * 每个 extcomment / fallback 节点、每个目录接口、360kan 关联）都是独立的并发任务，
     * 谁先返回结果就先回调 {@link DanmakuStreamListener#onPartial}（对齐影视搜索的
     * 「每个站点到达即上屏」），全部结束后回调一次 {@link DanmakuStreamListener#onComplete}。
     *
     * <p>单个来源失败或返回空既不报错也不拖慢其它来源；只有所有来源都一无所获时，
     * {@code onComplete} 才携带聚合错误。</p>
     */
    public static void searchAllStreaming(String name, String episode, String playbackUrl, String title,
                                          DanmakuStreamListener listener) {
        int requestId = begin();
        Task.execute(() -> {
            // The history/affinity key is the vod name, not the (editable) search keyword: the
            // candidate stored here is later reused for the same show, and the pick is remembered
            // under the same key by DanmakuSearchDialog.
            String context = contextKey(TextUtils.isEmpty(title) ? name : title);
            Integer target = targetEpisodeNumber(context, episode);
            DanmakuSourceChain.Options options = DanmakuPipeline.options(context, playbackUrl);
            AtomicBoolean foundAny = new AtomicBoolean();
            AtomicBoolean remembered = new AtomicBoolean();
            AtomicBoolean finished = new AtomicBoolean();
            AtomicInteger pending = new AtomicInteger();
            AtomicReference<Exception> lastError = new AtomicReference<>();
            Consumer<List<Danmaku>> partial = items -> {
                if (items == null || items.isEmpty()) return;
                foundAny.set(true);
                ApiCallback.post(requestId, REQUEST_ID, () -> listener.onPartial(items));
            };
            Runnable finish = () -> {
                if (!finished.compareAndSet(false, true)) return;
                ApiCallback.post(requestId, REQUEST_ID, () -> listener.onComplete(foundAny.get(), foundAny.get() ? null : lastError.get()));
            };
            // 每个来源一个独立单元：失败只记录 lastError（全部落空时才用），不影响其它单元。
            java.util.function.BiConsumer<ThrowingSupplier<List<Danmaku>>, Boolean> submit = (query, trackError) -> {
                pending.incrementAndGet();
                STREAM_POOL.execute(() -> {
                    try {
                        if (REQUEST_ID.get() == requestId) partial.accept(query.get());
                    } catch (Exception e) {
                        if (trackError) lastError.compareAndSet(null, safeError(e));
                    } finally {
                        if (pending.decrementAndGet() == 0) finish.run();
                    }
                });
            };
            if (!TextUtils.isEmpty(playbackUrl)) {
                // 站点直连提取器：各自独立请求。
                for (DanmakuSource source : DanmakuSourceChain.siteSources()) {
                    if (!source.accepts(playbackUrl)) continue;
                    submit.accept(() -> unitChain(remembered, context, playbackUrl, name, episode,
                            DanmakuSourceChain.fetchSite(HTTP, source, playbackUrl)), false);
                }
                // 亲和节点（记住的社区节点）：同样独立。
                if (DanmakuSourceChain.hasRememberedNode(options)) {
                    submit.accept(() -> unitChain(remembered, context, playbackUrl, name, episode,
                            DanmakuSourceChain.probeRemembered(HTTP, playbackUrl, options)), false);
                }
                // 每个 extcomment / fallback 节点独立请求；亲和节点已覆盖的不重复。
                String probed = DanmakuSourceChain.rememberedServer(options);
                for (String server : DanmakuSourceChain.extcommentServersFor(options, probed)) {
                    submit.accept(() -> unitChain(remembered, context, playbackUrl, name, episode,
                            DanmakuSourceChain.fetchExtcommentNode(HTTP, server, playbackUrl)), false);
                }
                for (String server : DanmakuSourceChain.fallbackServersFor(options, probed)) {
                    submit.accept(() -> unitChain(remembered, context, playbackUrl, name, episode,
                            DanmakuSourceChain.fetchFallbackNode(HTTP, server, playbackUrl)), false);
                }
            }
            // 目录接口：手动搜索要展示「所有来源」，用完整目录 searchCatalogEndpoint（远端地址
            // 不预下载，用户选中后由 materializeSelection 处理）。
            for (String endpoint : DanmakuSetting.getEffectiveApiUrls()) {
                submit.accept(() -> searchCatalogEndpoint(requestId, endpoint, name, episode), true);
            }
            // 严格 360kan 自动关联。
            if (options.autoSearchAssociate) {
                submit.accept(() -> unitChain(remembered, context, playbackUrl, name, episode,
                        DanmakuSourceChain.forTitleAssociation(HTTP, name, target, options)), false);
            }
            // 一个来源都没配置时直接收尾。
            if (pending.get() == 0) finish.run();
        });
    }

    /** Turns one chain unit result into dialog entries, keeping the「首个社区节点被记住」语义. */
    private static List<Danmaku> unitChain(AtomicBoolean remembered, String context, String query,
                                           String name, String episode, DanmakuSourceChain.Result result) {
        if (result == null || result.isEmpty()) return List.of();
        boolean remember = !remembered.get() && result.isAffinityWorthRemembering();
        List<Danmaku> items = new ArrayList<>();
        materializeChain(items, result, context, query, name, episode, null, remember);
        if (remember) remembered.set(true);
        return items;
    }

    /**
     * Applies the shared post-processing pipeline to one catalogue entry the user picked in the
     * manual search. The dialog lists every source without downloading their comment files, so the
     * chosen entry is materialized (chConvert / blacklist / merge / smart_color + local cache) only
     * at selection time; failures fall back to the raw remote url, which the renderer can fetch.
     */
    public static void materializeSelection(Danmaku item, String name, String episode,
                                            Consumer<Danmaku> success, Consumer<Exception> error) {
        if (item == null || item.isEmpty() || item.getUrl().startsWith("file:")
                || item.getUrl().startsWith("content:")) {
            success.accept(item);
            return;
        }
        int requestId = begin();
        execute(requestId, () -> materialize(List.of(item), name, episode, true),
                items -> success.accept(items.isEmpty() ? item : items.get(0)), error);
    }

    /**
     * 「输入链接关联」: runs the url chain on a playback page the user pasted and persists the
     * association under the current media, so later loads pick it up from the history (main.lua's
     * {@code open_add_source_menu} entry).
     */
    public static void associateByUrl(String url, String name, String episode,
                                      Consumer<List<Danmaku>> success, Consumer<Exception> error) {
        int requestId = begin();
        execute(requestId, () -> {
            if (TextUtils.isEmpty(url)) return List.of();
            String context = contextKey(name);
            List<Danmaku> found = new ArrayList<>();
            DanmakuSourceChain.Result chain = DanmakuSourceChain.forUrl(HTTP, url,
                    DanmakuPipeline.options(context, url));
            if (REQUEST_ID.get() != requestId) return List.of();
            materializeChain(found, chain, context, url, name, episode, null);
            return materialize(found, name, episode);
        }, success, error);
    }

    /**
     * 「保存弹幕到本地」: writes the selected catalogue beside a local media file as
     * {@code <name>.xml} (the script's {@code save_danmaku}). Remote playback is a no-op.
     */
    public static void saveLocal(Danmaku item, String playbackUrl, Consumer<File> success, Consumer<Exception> error) {
        int requestId = begin();
        executeFile(requestId, () -> {
            if (item == null || item.isEmpty() || TextUtils.isEmpty(playbackUrl)) return null;
            File media = localFile(playbackUrl);
            if (media == null) return null;
            return DanmakuLocalSaver.save(media, readDanmakuXml(item.getUrl()));
        }, success, error);
    }

    private static String readDanmakuXml(String url) throws Exception {
        if (TextUtils.isEmpty(url)) return null;
        if (url.startsWith("file:") || url.startsWith("content:")) {
            try (InputStream input = App.get().getContentResolver().openInputStream(Uri.parse(url))) {
                return input == null ? null : readLimited(input);
            }
        }
        DanmakuHttp.Response response = HTTP.execute(DanmakuHttp.Call.get(url)
                .header("Accept", "application/json, text/xml, */*")
                .header("User-Agent", DanmakuSetting.getUserAgent())
                .timeouts((int) TIMEOUT_MS, (int) TIMEOUT_MS));
        return response != null && response.isSuccessful() ? response.text() : null;
    }

    private static List<Danmaku> searchViaServers(int requestId, String name, String episode,
                                                  Integer target) throws Exception {
        return searchServers(requestId, (endpoint) -> {
            if (looksLikeLogVar(endpoint)) {
                Danmaku match = DanmakuMatcher.match(loadCatalog(endpoint, name, requestId), name, target);
                return match == null ? List.of() : List.of(match);
            }
            // 单段路径也可能是 LogVar（房间名未必以 kyc 开头，甚至就是根路径）：
            // 先按 LogVar 的 /api/v2/* 试，拿到目录再匹配；失败/不匹配才回退普通接口。
            if (preferLogVar(endpoint)) {
                try {
                    List<Danmaku> catalog = loadCatalog(endpoint, name, requestId);
                    Danmaku match = DanmakuMatcher.match(catalog, name, target);
                    if (match != null) return List.of(match);
                    if (!catalog.isEmpty()) return List.of();
                } catch (Exception ignored) {
                    // 不是 LogVar：回退到通用请求。
                }
            }
            return searchGeneric(endpoint, name, episode);
        });
    }

    /** Reuses a recent catalogue for the same show so later episodes keep the same anime. */
    private static List<Danmaku> loadCatalog(String endpoint, String name, int requestId) throws Exception {
        String key = DanmakuCatalogCache.key(endpoint, name);
        long now = System.currentTimeMillis();
        List<Danmaku> cached = CATALOG_CACHE.get(key, now);
        if (cached != null) return cached;
        List<Danmaku> catalog = searchLogVarCatalog(endpoint, name, requestId);
        CATALOG_CACHE.put(key, catalog, now);
        return catalog;
    }

    public static void searchCatalog(String name, Consumer<List<Danmaku>> success, Consumer<Exception> error) {
        searchCatalog(name, "", success, error);
    }

    public static void searchCatalog(String name, String episode, Consumer<List<Danmaku>> success, Consumer<Exception> error) {
        int requestId = begin();
        execute(requestId, () -> searchServers(requestId, (endpoint) -> searchCatalogEndpoint(requestId, endpoint, name, episode)), success, error);
    }

    /**
     * Tries every configured api_server <em>in parallel</em> and returns the first non-empty
     * result, mirroring the ordered api_server / fallback_server strategy used by yaozhi-mpv.
     * Delivery still honours the configured order when several endpoints answer at the same
     * time, but a hanging endpoint only consumes its own timeout budget instead of delaying
     * the ones behind it. A source that only fails does not stop the remaining ones; the
     * last error is surfaced only when no source produced anything usable.
     */
    private static List<Danmaku> searchServers(int requestId, ServerQuery query) throws Exception {
        List<Danmaku> empty = List.of();
        List<String> endpoints = DanmakuSetting.getEffectiveApiUrls();
        if (endpoints.isEmpty()) return empty;
        if (endpoints.size() == 1) {
            try {
                List<Danmaku> result = query.run(endpoints.get(0));
                return result == null ? empty : result;
            } catch (Exception e) {
                throw new IOException("弹幕接口不可用（共 1 个），请检查搜索接口设置。最后错误：" + e.getMessage(), e);
            }
        }
        List<Future<List<Danmaku>>> futures = new ArrayList<>(endpoints.size());
        List<Exception> errors = Collections.synchronizedList(new ArrayList<>());
        for (String endpoint : endpoints) {
            if (REQUEST_ID.get() != requestId) return empty;
            futures.add(SERVERS_POOL.submit(() -> {
                try {
                    return query.run(endpoint);
                } catch (Exception e) {
                    errors.add(e);
                    return empty;
                }
            }));
        }
        long deadline = System.currentTimeMillis() + SERVERS_BUDGET_MS;
        // 先按配置顺序收割已经完成的接口（保证同时返回时高优先级的先胜出）。
        for (Future<List<Danmaku>> future : futures) {
            if (!future.isDone()) continue;
            List<Danmaku> result = safeGet(future);
            if (result != null && !result.isEmpty()) return result;
        }
        // 其余按完成顺序轮询收割：快速返回的接口先上屏，挂起的接口只占用总预算，
        // 排在后面的接口不会因为队头的慢接口被串行卡住。
        List<Future<List<Danmaku>>> pending = new ArrayList<>(futures);
        while (!pending.isEmpty() && REQUEST_ID.get() == requestId) {
            long remaining = deadline - System.currentTimeMillis();
            if (remaining <= 0) break;
            boolean progressed = false;
            for (java.util.Iterator<Future<List<Danmaku>>> it = pending.iterator(); it.hasNext(); ) {
                Future<List<Danmaku>> future = it.next();
                List<Danmaku> result = pollFuture(future, 150);
                if (result == POLL_PENDING) continue; // 仍在请求中，下一轮再看
                it.remove();
                progressed = true;
                if (result != null && !result.isEmpty()) return result;
            }
            if (!progressed) continue;
        }
        boolean anySuccess = errors.size() < endpoints.size();
        if (anySuccess || errors.isEmpty()) return empty;
        // 不要只抛最后一个接口的 404（很误导）：明确告诉用户所有接口都失败了。
        Exception lastError = errors.get(errors.size() - 1);
        throw new IOException("所有弹幕接口均不可用（共 " + endpoints.size() + " 个），请检查搜索接口设置。最后错误：" + lastError.getMessage(), lastError);
    }

    private static List<Danmaku> safeGet(Future<List<Danmaku>> future) {
        try {
            return future.get();
        } catch (Exception e) {
            return null;
        }
    }

    /** Marker returned by {@link #pollFuture} while the call is still in flight. */
    private static final List<Danmaku> POLL_PENDING = new ArrayList<>() {
    };

    /** Short poll of a future: in-flight → {@link #POLL_PENDING}; done → its result (failure → empty). */
    private static List<Danmaku> pollFuture(Future<List<Danmaku>> future, long pollMs) {
        try {
            return future.get(pollMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            return POLL_PENDING;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return List.of();
        } catch (ExecutionException e) {
            return List.of();
        }
    }

    private interface ServerQuery {
        List<Danmaku> run(String endpoint) throws Exception;
    }

    /**
     * Best-effort hash match. Only the dandanplay-style (LogVar) endpoints are
     * used: the signed public API is proxied server-side there, so the app never
     * has to carry an AppId/AppSecret.
     */
    private static List<Danmaku> searchByHash(int requestId, String name, String episode, String playbackUrl,
                                              Integer expected) {
        File file = localFile(playbackUrl);
        if (file == null) return List.of();
        String hash;
        try {
            hash = fileHash(file);
        } catch (Exception e) {
            return List.of();
        }
        for (String endpoint : DanmakuSetting.getEffectiveApiUrls()) {
            if (REQUEST_ID.get() != requestId) return List.of();
            if (!looksLikeLogVar(endpoint)) continue;
            try {
                Danmaku match = matchFile(endpoint, name, file.getName(), hash, expected);
                if (match != null) return List.of(match);
            } catch (Exception ignored) {
                // Hash matching is best-effort; the title search below is the fallback.
            }
        }
        return List.of();
    }

    /** Returns the local file behind a playback url, or null for http/streaming urls. */
    private static File localFile(String url) {
        if (url == null) return null;
        String path = url.trim();
        if (path.isEmpty()) return null;
        if (path.startsWith("file://")) path = path.substring("file://".length());
        else if (path.contains("://")) return null;
        if (!path.startsWith("/")) return null;
        try {
            File file = new File(android.net.Uri.decode(path));
            return file.isFile() ? file : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** First 16 MiB MD5, or the dandanplay placeholder for files that are too small. */
    private static String fileHash(File file) throws Exception {
        if (file.length() < HASH_BYTES) return DUMMY_HASH;
        MessageDigest digest = MessageDigest.getInstance("MD5");
        byte[] buffer = new byte[1024 * 1024];
        long total = 0;
        try (InputStream input = new FileInputStream(file)) {
            while (total < HASH_BYTES) {
                int limit = (int) Math.min(buffer.length, HASH_BYTES - total);
                int read = input.read(buffer, 0, limit);
                if (read == -1) break;
                digest.update(buffer, 0, read);
                total += read;
            }
        }
        StringBuilder builder = new StringBuilder(32);
        for (byte value : digest.digest()) builder.append(String.format("%02x", value));
        return builder.toString();
    }

    /** Calls /api/v2/match and rejects a hash hit whose episode number disagrees. */
    private static Danmaku matchFile(String endpoint, String name, String fileName, String hash, Integer expected) throws Exception {
        HttpUrl entry = HttpUrl.parse(endpoint.trim());
        if (entry == null) return null;
        JsonObject payload = new JsonObject();
        payload.addProperty("fileName", fileName == null || fileName.isEmpty() ? name : fileName);
        payload.addProperty("fileHash", hash);
        payload.addProperty("matchMode", "hashAndFileName");
        String text = request(post(append(entry, "api/v2/match").toString(), RequestBody.create(JSON, payload.toString())));
        JsonObject data = jsonObject(text);
        if (!booleanValue(data, "isMatched")) return null;
        JsonArray matches = array(data, "matches");
        if (matches == null || matches.size() == 0 || !matches.get(0).isJsonObject()) return null;
        JsonObject match = matches.get(0).getAsJsonObject();
        Integer matched = integer(match, "episodeNumber");
        if (matched == null) matched = episodeNumber(first(string(match, "episodeTitle"), string(match, "episodeName")));
        if (expected != null && matched != null && !expected.equals(matched)) return null;
        String episodeId = string(match, "episodeId");
        if (episodeId.isEmpty()) return null;
        String animeTitle = string(match, "animeTitle");
        String episodeName = first(string(match, "episodeTitle"), string(match, "episodeName"));
        if (episodeName.isEmpty() && matched != null) episodeName = "第" + matched + "集";
        HttpUrl comment = append(entry, "api/v2/comment/" + episodeId).newBuilder().addQueryParameter("format", "xml").build();
        String label = animeTitle.isEmpty() ? episodeName : animeTitle + " · " + episodeName;
        Danmaku item = Danmaku.catalog(label, comment.toString(), "默认来源", animeTitle, episodeName, matched, episodeId, 0);
        item.setAnimeId(string(match, "animeId"));
        return item;
    }

    private static boolean booleanValue(JsonObject object, String key) {
        if (object == null || !object.has(key) || object.get(key).isJsonNull()) return false;
        try { return object.get(key).getAsBoolean(); } catch (Exception e) { return false; }
    }

    private static int begin() {
        cancel();
        return REQUEST_ID.get();
    }

    private static void execute(int requestId, ThrowingSupplier<List<Danmaku>> task,
                                Consumer<List<Danmaku>> success, Consumer<Exception> error) {
        Task.execute(() -> {
            try {
                List<Danmaku> result = task.get();
                ApiCallback.post(requestId, REQUEST_ID, () -> success.accept(result));
            } catch (Exception e) {
                Exception safe = safeError(e);
                ApiCallback.post(requestId, REQUEST_ID, () -> error.accept(safe));
            }
        });
    }

    private static void executeFile(int requestId, ThrowingSupplier<File> task,
                                    Consumer<File> success, Consumer<Exception> error) {
        Task.execute(() -> {
            try {
                File result = task.get();
                ApiCallback.post(requestId, REQUEST_ID, () -> success.accept(result));
            } catch (Exception e) {
                Exception safe = safeError(e);
                ApiCallback.post(requestId, REQUEST_ID, () -> error.accept(safe));
            }
        });
    }

    private static List<Danmaku> searchGeneric(String endpoint, String name, String episode) throws Exception {
        name = Trans.t2s(name);
        episode = Trans.t2s(episode);
        String text;
        if (endpoint.contains("{name}") || endpoint.contains("{episode}")) {
            String url = endpoint.replace("{name}", android.net.Uri.encode(name)).replace("{episode}", android.net.Uri.encode(episode));
            text = request(call(url));
        } else {
            ArrayMap<String, String> params = new ArrayMap<>();
            params.put("name", name);
            params.put("episode", episode);
            try {
                text = request(post(endpoint, OkHttp.toBody(params)));
            } catch (HttpStatusException e) {
                if (e.code != 404 && e.code != 405) throw e;
                HttpUrl base = HttpUrl.parse(endpoint);
                if (base == null) throw new IOException("弹幕 API 地址无效");
                String url = base.newBuilder().addQueryParameter("name", name).addQueryParameter("episode", episode).build().toString();
                text = request(call(url));
            }
        }
        return Danmaku.arrayFrom(text);
    }

    /** 手动搜索单个接口：LogVar（含非 kyc 房间 / 根路径）优先，失败再回退普通接口。 */
    private static List<Danmaku> searchCatalogEndpoint(int requestId, String endpoint, String name, String episode) throws Exception {
        if (looksLikeLogVar(endpoint)) return searchLogVarCatalog(endpoint, name, requestId);
        if (preferLogVar(endpoint)) {
            try {
                List<Danmaku> catalog = searchLogVarCatalog(endpoint, name, requestId);
                if (!catalog.isEmpty()) return catalog;
            } catch (Exception ignored) {
                // 不是 LogVar：回退到通用请求。
            }
        }
        return searchGeneric(endpoint, name, episode);
    }

    /**
     * 单段路径（含仅根路径，如 https://danmaku-api.152468.xyz）既可能是 LogVar 房间，
     * 也可能是普通接口；这类地址先按 LogVar 试一次，再回退普通 name/episode 请求。
     */
    private static boolean preferLogVar(String endpoint) {
        HttpUrl url = HttpUrl.parse(endpoint == null ? "" : endpoint.trim());
        return url != null && url.pathSegments().size() <= 1;
    }

    static boolean looksLikeLogVar(String endpoint) {
        HttpUrl url = HttpUrl.parse(endpoint == null ? "" : endpoint.trim());
        if (url == null || url.pathSegments().size() != 1) return false;
        return url.pathSegments().get(0).matches("kyc[0-9A-Za-z_-]+");
    }

    private static List<Danmaku> searchLogVarCatalog(String endpoint, String keyword, int requestId) throws Exception {
        HttpUrl entry = HttpUrl.parse(endpoint.trim());
        if (entry == null) throw new IOException("弹幕 API 地址无效");
        HttpUrl searchUrl = append(entry, "api/v2/search/anime").newBuilder().addQueryParameter("keyword", Trans.t2s(keyword)).build();
        JsonArray animes = array(jsonObject(request(call(searchUrl.toString()))), "animes");
        if (animes == null || animes.size() == 0) return List.of();

        ExecutorService pool = Executors.newFixedThreadPool(DETAIL_CONCURRENCY);
        List<Future<List<Danmaku>>> futures = new ArrayList<>();
        AtomicReference<Exception> lastError = new AtomicReference<>();
        int count = Math.min(MAX_ANIMES, animes.size());
        for (int i = 0; i < count; i++) {
            JsonElement element = animes.get(i);
            if (!element.isJsonObject()) continue;
            JsonObject anime = element.getAsJsonObject();
            int order = i;
            futures.add(pool.submit(() -> {
                try {
                    if (REQUEST_ID.get() != requestId) return List.of();
                    return loadAnime(entry, anime, order);
                } catch (Exception e) {
                    lastError.set(e);
                    return List.of();
                }
            }));
        }
        List<Danmaku> result = new ArrayList<>();
        try {
            for (Future<List<Danmaku>> future : futures) {
                if (REQUEST_ID.get() != requestId) break;
                result.addAll(future.get());
            }
        } finally {
            pool.shutdownNow();
        }
        if (result.isEmpty() && lastError.get() != null) throw lastError.get();
        Set<String> seen = new HashSet<>();
        result.removeIf(item -> item.isEmpty() || item.getEpisodeId().isEmpty()
                || !seen.add(item.getSource() + "\u0000" + item.getAnimeTitle() + "\u0000" + item.getEpisodeId()));
        result.sort(Comparator.comparing(Danmaku::getSource)
                .thenComparingInt(Danmaku::getOrder)
                .thenComparing(item -> item.getEpisodeNumber() == null ? Integer.MAX_VALUE : item.getEpisodeNumber())
                .thenComparing(Danmaku::getEpisodeName));
        return result;
    }

    private static List<Danmaku> loadAnime(HttpUrl entry, JsonObject anime, int order) throws Exception {
        String animeId = string(anime, "animeId");
        if (animeId.isEmpty()) return List.of();
        JsonObject detail = jsonObject(request(call(append(entry, "api/v2/bangumi/" + animeId).toString())));
        JsonObject bangumi = object(detail, "bangumi");
        JsonArray episodes = bangumi == null ? null : array(bangumi, "episodes");
        if (episodes == null) return List.of();
        String animeTitle = first(string(anime, "animeTitle"), string(bangumi, "animeTitle"));
        String source = first(string(anime, "source"), string(anime, "site"), string(anime, "provider"), "默认来源");
        List<Danmaku> result = new ArrayList<>();
        for (JsonElement element : episodes) {
            if (!element.isJsonObject()) continue;
            JsonObject episode = element.getAsJsonObject();
            String episodeId = string(episode, "episodeId");
            if (episodeId.isEmpty()) continue;
            String episodeName = first(string(episode, "episodeTitle"), string(episode, "episodeName"));
            Integer episodeNumber = integer(episode, "episodeNumber");
            if (episodeName.isEmpty() && episodeNumber == null) continue;
            if (episodeName.isEmpty()) episodeName = "第" + episodeNumber + "集";
            HttpUrl comment = append(entry, "api/v2/comment/" + episodeId).newBuilder().addQueryParameter("format", "xml").build();
            String label = animeTitle.isEmpty() ? episodeName : animeTitle + " · " + episodeName;
            Danmaku item = Danmaku.catalog(label, comment.toString(), source, animeTitle, episodeName, episodeNumber, episodeId, order);
            item.setAnimeId(animeId);
            result.add(item);
        }
        return result;
    }

    /**
     * Fetches one catalogue work by its upstream id, trying every configured LogVar endpoint, so a
     * manual pick can be reloaded without depending on a title search that may rank the work
     * differently (or not at all) for a later episode.
     */
    private static List<Danmaku> loadAnimeById(int requestId, String animeId, String source, String animeTitle) {
        if (animeId == null || animeId.isEmpty()) return List.of();
        for (String endpoint : DanmakuSetting.getEffectiveApiUrls()) {
            if (REQUEST_ID.get() != requestId) return List.of();
            if (!looksLikeLogVar(endpoint) && !preferLogVar(endpoint)) continue;
            HttpUrl entry = HttpUrl.parse(endpoint == null ? "" : endpoint.trim());
            if (entry == null) continue;
            try {
                JsonObject anime = new JsonObject();
                anime.addProperty("animeId", animeId);
                if (source != null && !source.isEmpty()) anime.addProperty("source", source);
                if (animeTitle != null && !animeTitle.isEmpty()) anime.addProperty("animeTitle", animeTitle);
                List<Danmaku> items = loadAnime(entry, anime, 0);
                if (!items.isEmpty()) return items;
            } catch (Exception ignored) {
                // 该节点不认这个 id → 试下一个。
            }
        }
        return List.of();
    }

    /**
     * Cleans a remembered catalogue title into a search keyword: drops the trailing
     * {@code from <site>} marker, the bracketed tags and the year, so it can be fed back to the
     * search API. Used for records saved before the work id existed.
     */
    static String deriveCatalogueQuery(String animeTitle) {
        if (animeTitle == null || animeTitle.isEmpty()) return "";
        String value = animeTitle;
        int from = value.lastIndexOf("from ");
        if (from > 0) value = value.substring(0, from);
        value = value.replaceAll("[\\[【][^\\]】]*[\\]】]", " ");
        value = value.replaceAll("\\([^)]*\\)|（[^）]*）", " ");
        value = value.replaceAll("(?<![0-9])(?:19|20)\\d{2}(?![0-9])", " ");
        return value.replaceAll("\\s+", " ").trim();
    }

    public static Danmaku matchEpisode(List<Danmaku> catalog, String episode) {
        return DanmakuMatcher.match(catalog, "", episode);
    }

    /**
     * Title-aware match: chooses the best anime first, then the exact episode
     * inside it. The legacy two-argument overload keeps the previous behaviour for
     * generic endpoints that provide no anime title.
     */
    public static Danmaku matchEpisode(List<Danmaku> catalog, String name, String episode) {
        return DanmakuMatcher.match(catalog, name, episode);
    }

    /**
     * Same as above but applies the 集数修正 remembered for this show (long-press reference in
     * the manual search dialog): the video episode N is matched against the catalogue's N+delta.
     * Only the show passed as {@code show} is affected; other shows keep their own numbering.
     */
    public static Danmaku matchEpisode(List<Danmaku> catalog, String name, String episode, String show) {
        return DanmakuMatcher.match(catalog, name, targetEpisodeNumber(contextKey(show), episode));
    }

    /** Applies a show's 集数修正 to a video episode label; null when the label has no number. */
    static Integer adjustEpisodeNumber(String text, int delta) {
        Integer number = DanmakuMatcher.episodeNumber(text);
        return number == null ? null : number + delta;
    }

    /** The catalogue episode number a video episode label maps to under this show's 集数修正. */
    static Integer targetEpisodeNumber(String context, String episode) {
        return adjustEpisodeNumber(episode, DanmakuPipeline.episodeDelta(context));
    }

    public static Integer episodeNumber(String text) {
        return DanmakuMatcher.episodeNumber(text);
    }

    static HttpUrl append(HttpUrl base, String path) {
        return base.newBuilder().query(null).fragment(null).addPathSegments(path).build();
    }

    private static String request(Call call) throws Exception {
        try (Response response = call.execute()) {
            String body = readLimited(response.body().byteStream());
            if (!response.isSuccessful()) throw new HttpStatusException(response.code());
            if (body.trim().isEmpty()) throw new IOException(ResUtil.getString(R.string.error_empty));
            return body;
        }
    }

    private static String readLimited(InputStream input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int total = 0;
        int read;
        while ((read = input.read(buffer)) != -1) {
            total += read;
            if (total > MAX_RESPONSE_BYTES) throw new IOException("弹幕 API 响应过大");
            output.write(buffer, 0, read);
        }
        // ByteArrayOutputStream.toString(Charset) is not available on older
        // Android runtimes (for example API 28). Decode the bounded bytes via
        // the long-standing String(byte[], Charset) constructor instead.
        return new String(output.toByteArray(), StandardCharsets.UTF_8);
    }

    private static JsonObject jsonObject(String text) throws IOException {
        try {
            JsonElement value = JsonParser.parseString(text);
            if (!value.isJsonObject()) throw new IOException("弹幕 API 返回格式无效");
            return value.getAsJsonObject();
        } catch (RuntimeException e) {
            throw new IOException("弹幕 API 返回格式无效");
        }
    }

    private static JsonObject object(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value != null && value.isJsonObject() ? value.getAsJsonObject() : null;
    }

    private static JsonArray array(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value != null && value.isJsonArray() ? value.getAsJsonArray() : null;
    }

    private static String string(JsonObject object, String key) {
        if (object == null || !object.has(key) || object.get(key).isJsonNull()) return "";
        try { return object.get(key).getAsString().trim(); } catch (Exception e) { return ""; }
    }

    private static Integer integer(JsonObject object, String key) {
        String value = string(object, key);
        try { return value.isEmpty() ? null : Integer.parseInt(value); } catch (NumberFormatException e) { return episodeNumber(value); }
    }

    private static String first(String... values) {
        for (String value : values) if (!TextUtils.isEmpty(value)) return value;
        return "";
    }

    private static Exception safeError(Exception error) {
        if (error instanceof HttpStatusException status) return new IOException("弹幕 API 请求失败（HTTP " + status.code + "）");
        if (error instanceof JsonParseException) return new IOException("弹幕 API 返回格式无效");
        String message = error.getMessage();
        if (message != null && (message.startsWith("弹幕 API") || message.equals(ResUtil.getString(R.string.error_empty)))) return new IOException(message);
        return new IOException("弹幕 API 网络连接失败");
    }

    private interface ThrowingSupplier<T> { T get() throws Exception; }

    private static final class HttpStatusException extends IOException {
        final int code;
        HttpStatusException(int code) { this.code = code; }
    }
}
