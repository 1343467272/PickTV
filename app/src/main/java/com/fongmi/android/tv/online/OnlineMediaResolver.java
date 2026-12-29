package com.fongmi.android.tv.online;

import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Value;
import com.fongmi.android.tv.bean.Vod;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;

/**
 * Orchestrates the external-link resolvers behind the dedicated {@code online_agent} site key.
 *
 * <p>Only the Android home-page link dialog routes URLs here; the ordinary spider / push paths
 * keep using their own extractors, so adding platforms here cannot change their behaviour.</p>
 */
public final class OnlineMediaResolver {

    private OnlineMediaResolver() {
    }

    /** Detail result shown before playback: title, poster and the episode list. */
    public static Vod detail(String url) throws IOException {
        OnlineMedia.Route route = OnlineMedia.classify(url);
        if (route == null) throw new IOException("不支持的链接");
        OnlineMediaInfo info = meta(route);
        Vod vod = new Vod();
        vod.setId(route.url);
        vod.setName(info.title);
        vod.setPic(info.cover);
        vod.setContent(join(info.author, info.desc));
        Flag flag = new Flag(info.playFrom.isEmpty() ? route.platform : info.playFrom);
        flag.getEpisodes().addAll(info.episodes);
        vod.getFlags().add(flag);
        return vod;
    }

    /** Resolves the selected episode to direct playable line(s) plus the headers they need. */
    public static Result player(String flag, String url) throws IOException {
        OnlineMedia.Route route = OnlineMedia.classify(url);
        if (route == null) throw new IOException("不支持的链接");
        List<OnlineStream> streams = streams(route);
        if (streams.isEmpty()) throw new IOException("没有可播放线路");
        return toResult(flag, streams);
    }

    /**
     * Builds the player result from the resolved lines. Package-private so a JVM test can lock in
     * that every line survives: {@code Result.getUrl()} hands back a detached {@code Url} while the
     * field is still null, so the list reached through {@code setUrl()} is the one that persists.
     */
    static Result toResult(String flag, List<OnlineStream> streams) {
        Result result = new Result();
        result.setFlag(flag);
        result.setParse(0);
        result.setUrl(streams.get(0).url);
        List<Value> values = result.getUrl().getValues();
        values.clear();
        for (OnlineStream stream : streams) {
            String label = stream.label.isEmpty() ? stream.qualityId : stream.label;
            values.add(Value.create(label, stream.url));
        }
        result.setHeader(new HashMap<>(streams.get(0).headers()));
        return result;
    }

    private static OnlineMediaInfo meta(OnlineMedia.Route route) throws IOException {
        if (OnlineMedia.PLATFORM_BILIBILI.equals(route.platform)) return BilibiliResolver.meta(route);
        return LiveResolver.meta(route);
    }

    private static List<OnlineStream> streams(OnlineMedia.Route route) throws IOException {
        if (OnlineMedia.PLATFORM_BILIBILI.equals(route.platform)) return BilibiliResolver.streams(route);
        return LiveResolver.streams(route);
    }

    private static String join(String left, String right) {
        if (left == null || left.isEmpty()) return right == null ? "" : right;
        if (right == null || right.isEmpty()) return left;
        return left + " · " + right;
    }
}
