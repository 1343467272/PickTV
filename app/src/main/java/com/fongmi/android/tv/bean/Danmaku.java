package com.fongmi.android.tv.bean;

import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.utils.UrlUtil;
import com.google.gson.annotations.SerializedName;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class Danmaku {

    @SerializedName("name")
    private String name;
    @SerializedName("url")
    private String url;
    @SerializedName(value = "source", alternate = {"site", "provider"})
    private String source;
    @SerializedName("animeTitle")
    private String animeTitle;
    @SerializedName(value = "episodeName", alternate = {"episode"})
    private String episodeName;
    @SerializedName("episodeNumber")
    private Integer episodeNumber;
    @SerializedName("episodeId")
    private String episodeId;
    @SerializedName("animeId")
    private String animeId;
    /** Optional rich-danmaku metadata. Unknown effects are rendered as text. */
    @SerializedName("effect")
    private String effect;
    @SerializedName("animation")
    private com.google.gson.JsonObject animation;
    @SerializedName("badge")
    private com.google.gson.JsonObject badge;
    @SerializedName("bubble")
    private com.google.gson.JsonObject bubble;
    @SerializedName("decoration")
    private com.google.gson.JsonObject decoration;
    @SerializedName("wave")
    private com.google.gson.JsonObject wave;
    @SerializedName("asset")
    private String asset;

    private transient boolean selected;
    private transient int order;

    public static List<Danmaku> arrayFrom(String str) {
        JsonElement root = JsonParser.parseString(str);
        if (root.isJsonPrimitive() && root.getAsJsonPrimitive().isString()) {
            String value = root.getAsString().trim();
            if (value.startsWith("[")) root = JsonParser.parseString(value);
            else return value.isEmpty() ? Collections.emptyList() : List.of(from(value));
        }
        JsonArray array = root.isJsonArray() ? root.getAsJsonArray() : new JsonArray();
        if (!root.isJsonArray()) array.add(root);
        List<Danmaku> items = new ArrayList<>();
        for (JsonElement element : array) {
            Danmaku item;
            if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) item = from(element.getAsString());
            else if (element.isJsonObject()) item = App.gson().fromJson(element, Danmaku.class);
            else continue;
            if (item != null && !item.isEmpty()) items.add(item);
        }
        return items;
    }

    public static Danmaku from(String url) {
        return from(url, url);
    }

    public static Danmaku from(String name, String url) {
        Danmaku danmaku = new Danmaku();
        danmaku.name = name;
        danmaku.url = url;
        return danmaku;
    }

    public static Danmaku catalog(String name, String url, String source, String animeTitle,
                                  String episodeName, Integer episodeNumber, String episodeId, int order) {
        Danmaku item = from(name, url);
        item.source = source;
        item.animeTitle = animeTitle;
        item.episodeName = episodeName;
        item.episodeNumber = episodeNumber;
        item.episodeId = episodeId;
        item.order = order;
        return item;
    }

    public String getName() {
        return empty(name) ? getUrl() : name;
    }

    public String getUrl() {
        return empty(url) ? "" : url;
    }

    public String getSource() { return empty(source) ? "默认来源" : source; }

    public String getAnimeTitle() { return empty(animeTitle) ? "" : animeTitle; }

    public String getEpisodeName() { return empty(episodeName) ? getName() : episodeName; }

    public Integer getEpisodeNumber() { return episodeNumber; }

    public String getEpisodeId() { return empty(episodeId) ? "" : episodeId; }

    public String getAnimeId() { return empty(animeId) ? "" : animeId; }

    public void setAnimeId(String animeId) { this.animeId = animeId; }

    public String getEffect() { return empty(effect) ? "" : effect.trim().toLowerCase(java.util.Locale.ROOT); }

    public com.google.gson.JsonObject getAnimation() { return animation; }

    public com.google.gson.JsonObject getBadge() { return badge; }

    public com.google.gson.JsonObject getBubble() { return bubble; }

    public com.google.gson.JsonObject getDecoration() { return decoration; }

    public com.google.gson.JsonObject getWave() { return wave; }

    public String getAsset() { return empty(asset) ? "" : asset; }

    public int getOrder() { return order; }

    private static boolean empty(String value) { return value == null || value.isEmpty(); }

    public boolean isSelected() {
        return selected;
    }

    public void setSelected(boolean selected) {
        this.selected = selected;
    }

    public boolean isEmpty() {
        return getUrl().isEmpty();
    }

    public Uri getUri() {
        return isEmpty() ? null : UrlUtil.uri(getUrl());
    }

    @Override
    public boolean equals(@Nullable Object obj) {
        if (this == obj) return true;
        if (!(obj instanceof Danmaku it)) return false;
        return getUrl().equals(it.getUrl());
    }

    @Override
    public int hashCode() {
        return getUrl().hashCode();
    }

    @NonNull
    @Override
    public String toString() {
        return App.gson().toJson(this);
    }
}
