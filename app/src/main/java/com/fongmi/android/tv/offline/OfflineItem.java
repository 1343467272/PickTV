package com.fongmi.android.tv.offline;

import androidx.annotation.Nullable;

import com.google.gson.Gson;
import com.google.gson.annotations.SerializedName;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * Metadata for one offline download.
 *
 * <p>media3's {@code DownloadRequest} only carries the media URI, so everything the offline
 * library needs to display and later play the episode (show title, episode label, the original
 * site/flag/episode URL, request headers, the local danmaku XML) is serialised into its opaque
 * {@code data} field as this class. It deliberately has no Android dependency so the JSON
 * round-trip is coverable by a pure JVM test.</p>
 */
public class OfflineItem {

    @SerializedName("id")
    private String id;
    @SerializedName("title")
    private String title;
    @SerializedName("episode")
    private String episode;
    @SerializedName("number")
    private int number = -1;
    @SerializedName("url")
    private String url;
    @SerializedName("mime")
    private String mime;
    @SerializedName("site")
    private String site;
    @SerializedName("flag")
    private String flag;
    @SerializedName("vodId")
    private String vodId;
    @SerializedName("episodeUrl")
    private String episodeUrl;
    @SerializedName("pic")
    private String pic;
    @SerializedName("headers")
    private Map<String, String> headers;
    @SerializedName("createdAt")
    private long createdAt;

    public static OfflineItem create(String title, String episode, int number, String url, String mime,
                                     String site, String flag, String episodeUrl, String pic,
                                     Map<String, String> headers) {
        OfflineItem item = new OfflineItem();
        item.id = buildId(site, flag, episodeUrl, url);
        item.title = title;
        item.episode = episode;
        item.number = number;
        item.url = url;
        item.mime = mime;
        item.site = site;
        item.flag = flag;
        item.episodeUrl = episodeUrl;
        item.pic = pic;
        item.headers = headers == null ? null : new HashMap<>(headers);
        item.createdAt = System.currentTimeMillis();
        return item;
    }

    /** Stable download id: the episode identity when known, otherwise the resolved media URL. */
    public static String buildId(String site, String flag, String episodeUrl, String url) {
        String identity = site + "|" + flag + "|" + episodeUrl;
        if (episodeUrl == null || episodeUrl.isEmpty()) identity = "url|" + url;
        return md5(identity);
    }

    private static String md5(String value) {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("MD5");
            byte[] hash = digest.digest((value == null ? "" : value).getBytes(StandardCharsets.UTF_8));
            StringBuilder builder = new StringBuilder(hash.length * 2);
            for (byte item : hash) builder.append(String.format(java.util.Locale.ROOT, "%02x", item));
            return builder.toString();
        } catch (Exception e) {
            return Integer.toHexString((value == null ? "" : value).hashCode());
        }
    }

    public byte[] toBytes(Gson gson) {
        return gson.toJson(this).getBytes(StandardCharsets.UTF_8);
    }

    @Nullable
    public static OfflineItem fromBytes(Gson gson, byte[] data) {
        if (data == null || data.length == 0) return null;
        return fromJson(gson, new String(data, StandardCharsets.UTF_8));
    }

    @Nullable
    public static OfflineItem fromJson(Gson gson, String json) {
        if (json == null || json.isEmpty()) return null;
        try {
            return gson.fromJson(json, OfflineItem.class);
        } catch (Exception e) {
            return null;
        }
    }

    /** Human readable label, e.g. {@code 庆余年 · 第3集}. */
    public String getDisplayName() {
        boolean hasTitle = title != null && !title.isEmpty();
        boolean hasEpisode = episode != null && !episode.isEmpty();
        if (hasTitle && hasEpisode) return title + " · " + episode;
        if (hasTitle) return title;
        if (hasEpisode) return episode;
        return url == null ? "" : url;
    }

    public boolean isDownloadable() {
        return url != null && (url.startsWith("http://") || url.startsWith("https://"));
    }

    public String getId() { return id == null ? "" : id; }
    public void setId(String id) { this.id = id; }
    public String getTitle() { return title == null ? "" : title; }
    public String getEpisode() { return episode == null ? "" : episode; }
    public int getNumber() { return number; }
    public String getUrl() { return url == null ? "" : url; }
    public String getMime() { return mime; }
    public void setMime(String mime) { this.mime = mime; }
    public String getSite() { return site == null ? "" : site; }
    public String getFlag() { return flag == null ? "" : flag; }
    public String getVodId() { return vodId == null ? "" : vodId; }
    public void setVodId(String vodId) { this.vodId = vodId; }
    public String getEpisodeUrl() { return episodeUrl == null ? "" : episodeUrl; }
    public String getPic() { return pic == null ? "" : pic; }
    public Map<String, String> getHeaders() { return headers == null ? new HashMap<>() : headers; }
    public long getCreatedAt() { return createdAt; }
}
