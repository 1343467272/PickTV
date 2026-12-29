package com.fongmi.android.tv.api.danmaku;

import android.net.Uri;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.bean.Danmaku;
import com.fongmi.android.tv.setting.DanmakuSetting;

import java.io.File;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Android glue between {@code DanmakuSetting} and the pure {@code api.danmaku} source layer.
 *
 * <p>Owns the three things the pure layer deliberately leaves out: reading the user's options,
 * running the shared post-processing pipeline, and persisting results — the cached XML the
 * renderers consume plus the association history / resolver affinity document.
 */
public final class DanmakuPipeline {

    /** Cache and history live under {@code filesDir/danmaku/}, mirroring the script's runtime dir. */
    private static final String DIR = "danmaku";
    private static final String HISTORY_FILE = "history.json";
    private static final int XML_CACHE_LIMIT = 64;

    private static volatile DanmakuHistoryStore history;

    private DanmakuPipeline() {
    }

    public static File dir() {
        File directory = new File(App.get().getFilesDir(), DIR);
        if (!directory.exists() && !directory.mkdirs() && !directory.isDirectory()) {
            // 目录不可用时退回缓存目录，保证弹幕仍能渲染。
            directory = new File(App.get().getCacheDir(), DIR);
        }
        return directory;
    }

    public static synchronized DanmakuHistoryStore history() {
        if (history == null) history = new DanmakuHistoryStore(new File(dir(), HISTORY_FILE));
        return history;
    }

    /** Builds the chain options, including the node remembered for this playback context. */
    public static DanmakuSourceChain.Options options(String context, String query) {
        DanmakuSourceChain.Options options = new DanmakuSourceChain.Options();
        options.apiServers = DanmakuSetting.getEffectiveApiUrls();
        options.fallbackServers = DanmakuSetting.getEffectiveFallbackUrls();
        options.autoSearchAssociate = DanmakuSetting.isAutoSearchAssociate();
        options.autoSearchStrict = DanmakuSetting.isAutoSearchStrict();
        options.autoSearchTmdb = DanmakuSetting.isAutoSearchTmdb();
        options.tmdbApiKey = TmdbClient.decodeKey(DanmakuSetting.getEffectiveTmdbApiKey());
        ResolverAffinityStore.Record affinity = ResolverAffinityStore.get(history().root(), context, query);
        if (affinity != null) {
            options.affinityServer = affinity.server;
            options.affinityMode = affinity.mode;
        }
        return options;
    }

    /** Applies chConvert / blacklist / merge / density / smart_color, in the script's order. */
    public static List<Comment> postProcess(List<Comment> comments) {
        if (comments == null || comments.isEmpty()) return new ArrayList<>();
        DanmakuPostProcessor.Options options = new DanmakuPostProcessor.Options();
        options.chConvert = DanmakuSetting.getChConvert();
        options.blacklist = DanmakuPostProcessor.compileBlacklist(DanmakuPostProcessor.readBlacklist(blacklistFile()));
        options.mergeToleranceMs = DanmakuSetting.getMergeToleranceMs();
        options.mergeWithoutStyle = DanmakuSetting.isMergeWithoutStyle();
        options.maxOnScreen = DanmakuSetting.getMaxOnScreen();
        options.scrollDurationMs = DanmakuSetting.getDurationMs();
        options.fixedDurationMs = DanmakuSetting.getFixedDurationMs();
        options.smartColor = DanmakuSetting.isSmartColor();
        options.smartColorPercent = DanmakuSetting.getSmartColorPercent();
        return DanmakuPostProcessor.process(comments, options);
    }

    private static File blacklistFile() {
        String path = DanmakuSetting.getBlacklistPath();
        if (path == null || path.trim().isEmpty()) return null;
        String value = path.trim();
        File file = new File(value);
        return file.isAbsolute() ? file : new File(dir(), value);
    }

    /**
     * Post-processes and caches the comments as XML, returning the catalogue entry the renderers
     * consume through {@code file://}.
     */
    public static Danmaku toDanmaku(List<Comment> comments, String query, String source, String name,
                                    String animeTitle, String episodeName, Integer episodeNumber, String episodeId) {
        List<Comment> processed = postProcess(comments);
        if (processed.isEmpty()) return null;
        String key = sha1(query + "\u0000" + source);
        File target = new File(dir(), key + ".xml");
        try {
            DanmakuXmlWriter.write(target, processed);
        } catch (Exception e) {
            return null;
        }
        pruneCache();
        return Danmaku.catalog(name, Uri.fromFile(target).toString(), source, animeTitle, episodeName,
                episodeNumber, episodeId, 0);
    }

    /** Remembers the community node that answered, so later episodes start from it. */
    public static void rememberAffinity(String context, String query, DanmakuSourceChain.Result result) {
        if (result == null || !result.isAffinityWorthRemembering()) return;
        try {
            ResolverAffinityStore.set(history().root(), context, query, result.server, result.mode, 0);
            history().save();
        } catch (Exception ignored) {
            // 记忆失败不影响本次播放。
        }
    }

    /** Persists the association so the next episode can reuse it (script's history record). */
    public static void rememberHistory(String context, DanmakuSourceChain.Result result, String fileName,
                                       Integer episodeNumber, String episodeId) {
        if (result == null || result.candidate == null || context == null) return;
        try {
            DanmakuHistoryStore.Record record = new DanmakuHistoryStore.Record();
            record.animeTitle = result.candidate.title;
            record.episodeTitle = result.label;
            record.episodeNumber = episodeNumber;
            record.episodeId = episodeId;
            record.fileName = fileName;
            record.apiServer = result.isAffinityWorthRemembering() ? result.server : null;
            record.source = result.mode;
            DanmakuHistoryStore.Extra extra = new DanmakuHistoryStore.Extra();
            extra.classType = result.candidate.classType;
            extra.id = result.candidate.id;
            extra.site = result.candidate.site;
            extra.title = result.candidate.title;
            extra.year = result.candidate.year;
            extra.episodeNumber = episodeNumber;
            extra.playlink = result.candidate.playlink;
            extra.siteName = result.candidate.siteName;
            record.extra = extra;
            history().put(context, record);
            history().save();
        } catch (Exception ignored) {
            // 关联历史写入失败不影响本次播放。
        }
    }

    /** Remembers the manual-search source the user picked, so later episodes keep loading it. */
    public static void rememberManualSource(String context, String source, String mode, String server) {
        rememberManualSource(context, source, mode, server, "");
    }

    /**
     * Same as {@link #rememberManualSource(String, String, String, String)} but also keeps the
     * catalogue work (anime) the user picked, so a later episode does not drift to another work
     * of the same site whose title merely shares a prefix.
     */
    public static void rememberManualSource(String context, String source, String mode, String server, String animeTitle) {
        rememberManualSource(context, source, mode, server, animeTitle, "");
    }

    /**
     * Same as above but also keeps the upstream work id, so a later episode can fetch the exact
     * work directly instead of re-running a title search that may rank it differently or miss it
     * (the user often searches with a more specific keyword than the vod name).
     *
     * <p>An existing 集数修正 of the same picked source/work is kept: tapping the entry to load it
     * must not silently undo the correction a previous long-press recorded for this show.</p>
     */
    public static void rememberManualSource(String context, String source, String mode, String server,
                                            String animeTitle, String animeId) {
        if (context == null || source == null || source.isEmpty()) return;
        DanmakuManualSourceStore.Record old = manualSource(context);
        int episodeDelta = old != null && DanmakuManualSourceStore.same(old, source, animeTitle, animeId)
                ? old.episodeDelta : 0;
        rememberManualReference(context, source, mode, server, animeTitle, animeId, episodeDelta);
    }

    /**
     * Remembers the picked source/work together with the show's 集数修正. The long-press in the
     * manual search dialog uses this to make the picked entry the reference: the story's episode
     * numbers then shift by {@code episodeDelta} for every later episode of the same show.
     */
    public static void rememberManualReference(String context, String source, String mode, String server,
                                               String animeTitle, String animeId, int episodeDelta) {
        if (context == null || source == null || source.isEmpty()) return;
        try {
            DanmakuManualSourceStore.set(history().root(), context, source, mode, server, animeTitle, animeId, episodeDelta);
            history().save();
        } catch (Exception ignored) {
            // 记录失败不影响本次手动选择。
        }
    }

    /** The 集数修正 remembered for this show (0 when there is none). */
    public static int episodeDelta(String context) {
        DanmakuManualSourceStore.Record record = manualSource(context);
        return record == null ? 0 : record.episodeDelta;
    }

    /** Forgets the source the user picked for this show (long-press again to cancel the default). */
    public static void forgetManualSource(String context) {
        if (context == null || context.isEmpty()) return;
        try {
            if (DanmakuManualSourceStore.clear(history().root(), context)) history().save();
        } catch (Exception ignored) {
            // 清除失败不影响本次操作。
        }
    }

    /** The association remembered for this show (360kan candidate, episode id, ...), if any. */
    public static DanmakuHistoryStore.Record historyRecord(String context) {
        try {
            return history().get(context);
        } catch (Exception e) {
            return null;
        }
    }

    /** The source the user picked for this show, or null when they never picked one. */
    public static DanmakuManualSourceStore.Record manualSource(String context) {
        try {
            return DanmakuManualSourceStore.get(history().root(), context);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 该剧单独的「自动加载弹幕」设置；{@code null} 表示这一部剧没有单独设置过，跟随设置页的全局开关。
     */
    public static Boolean autoLoadOverride(String context) {
        try {
            return DanmakuAutoLoadStore.get(history().root(), context);
        } catch (Exception e) {
            return null;
        }
    }

    /** 为本剧单独记住「自动加载弹幕」，其它剧的开关不受影响。 */
    public static void rememberAutoLoad(String context, boolean enabled) {
        if (context == null || context.isEmpty()) return;
        try {
            DanmakuAutoLoadStore.set(history().root(), context, enabled);
            history().save();
        } catch (Exception ignored) {
            // 记录失败不影响本次播放。
        }
    }

    /** 取消本剧的单独设置，恢复跟随全局开关。 */
    public static void forgetAutoLoad(String context) {
        if (context == null || context.isEmpty()) return;
        try {
            if (DanmakuAutoLoadStore.clear(history().root(), context)) history().save();
        } catch (Exception ignored) {
            // 清除失败不影响本次操作。
        }
    }

    /** 单独开启「自动加载弹幕」的影视剧数量：设置页用它提示全局开关管不到这些剧。 */
    public static int autoLoadOverrideCount() {
        try {
            return DanmakuAutoLoadStore.enabledCount(history().root());
        } catch (Exception e) {
            return 0;
        }
    }

    /** Drops affinity / manual sources pointing at nodes the user has since removed. */
    public static void pruneAffinity() {
        try {
            boolean dirty = history().pruneResolverAffinity(DanmakuSetting.getEffectiveApiUrls()) > 0;
            dirty |= DanmakuManualSourceStore.prune(history().root(),
                    DanmakuSetting.getEffectiveApiUrls(), DanmakuSetting.getEffectiveFallbackUrls()) > 0;
            if (dirty) history().save();
        } catch (Exception ignored) {
            // 清理是尽力而为。
        }
    }

    /** Keeps the XML cache bounded; the oldest files are removed first. */
    private static void pruneCache() {
        File[] files = dir().listFiles((directory, name) -> name.endsWith(".xml"));
        if (files == null || files.length <= XML_CACHE_LIMIT) return;
        java.util.Arrays.sort(files, java.util.Comparator.comparingLong(File::lastModified));
        for (int i = 0; i < files.length - XML_CACHE_LIMIT; i++) {
            //noinspection ResultOfMethodCallIgnored
            files[i].delete();
        }
    }

    static String sha1(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            byte[] hash = digest.digest((value == null ? "" : value).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder builder = new StringBuilder(hash.length * 2);
            for (byte item : hash) builder.append(String.format(Locale.ROOT, "%02x", item));
            return builder.toString();
        } catch (Exception e) {
            return Integer.toHexString(value == null ? 0 : value.hashCode());
        }
    }
}
