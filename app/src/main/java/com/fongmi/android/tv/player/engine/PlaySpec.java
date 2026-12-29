package com.fongmi.android.tv.player.engine;

import android.net.Uri;

import androidx.media3.common.MediaMetadata;

import com.fongmi.android.tv.bean.Danmaku;
import com.fongmi.android.tv.bean.Drm;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.SkipSegment;
import com.fongmi.android.tv.bean.Timeshift;
import com.fongmi.android.tv.bean.Sub;
import com.fongmi.android.tv.player.PlayerHelper;
import com.fongmi.android.tv.setting.Setting;
import com.fongmi.android.tv.utils.UrlUtil;
import com.google.common.net.HttpHeaders;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class PlaySpec {

    private Map<String, String> headers;
    private List<Danmaku> danmakus;
    private MediaMetadata metadata;
    private List<SkipSegment> skips;
    private List<Sub> subs;
    private Timeshift timeshift;
    private String format;
    private String key;
    private String url;
    private Drm drm;

    public static PlaySpec from(String key, String url, Map<String, String> headers, MediaMetadata metadata) {
        return new PlaySpec(key, url, headers, null, null, null, null, null, null, metadata);
    }

    public static PlaySpec from(Result result, String key, MediaMetadata metadata) {
        return new PlaySpec(key, result.getRealUrl(), result.getHeader(), result.getFormat(), result.getDrm(), result.getSubs(), result.getDanmaku(), result.getSkipSegments(), result.getTimeshift(), metadata);
    }

    public static PlaySpec fromParse(Result result, String key, MediaMetadata metadata) {
        return new PlaySpec(key, null, null, result.getFormat(), result.getDrm(), result.getSubs(), result.getDanmaku(), result.getSkipSegments(), result.getTimeshift(), metadata);
    }

    private PlaySpec(String key, String url, Map<String, String> headers, String format, Drm drm, List<Sub> subs, List<Danmaku> danmakus, List<SkipSegment> skips, Timeshift timeshift, MediaMetadata metadata) {
        this.key = key;
        this.url = url;
        this.drm = drm;
        this.subs = subs;
        this.format = format;
        this.headers = headers;
        this.danmakus = danmakus;
        this.skips = skips;
        this.timeshift = timeshift;
        this.metadata = metadata;
    }

    public String getKey() {
        return key;
    }

    public void setKey(String key) {
        this.key = key;
    }

    public String getUrl() {
        return url;
    }

    public void setUrl(String url) {
        this.url = url;
    }

    public Uri getUri() {
        return UrlUtil.uri(url);
    }

    public Map<String, String> getHeaders() {
        return headers;
    }

    public void setHeaders(Map<String, String> headers) {
        this.headers = headers;
    }

    public String getFormat() {
        return format;
    }

    public void setFormat(String format) {
        this.format = format;
    }

    public Drm getDrm() {
        return drm;
    }

    public List<Sub> getSubs() {
        return subs;
    }

    /** Intro/recap/credits intervals provided by the source; empty when unknown. */
    public List<SkipSegment> getSkips() {
        return skips == null ? java.util.Collections.emptyList() : skips;
    }

    /** Source-provided live rewind window, or null when the stream cannot be rewound. */
    public Timeshift getTimeshift() {
        return timeshift;
    }

    public List<Danmaku> getDanmakus() {
        return danmakus;
    }

    public MediaMetadata getMetadata() {
        return metadata;
    }

    public void setMetadata(MediaMetadata metadata) {
        this.metadata = metadata;
    }

    public PlaySpec checkUa() {
        if (headers == null) headers = new HashMap<>();
        if (headers.keySet().stream().noneMatch(HttpHeaders.USER_AGENT::equalsIgnoreCase)) headers.put(HttpHeaders.USER_AGENT, Setting.getUa().isEmpty() ? PlayerHelper.getDefaultUa() : Setting.getUa());
        return this;
    }

    public void setSub(Sub sub) {
        if (subs == null) subs = new ArrayList<>();
        if (sub != null && !subs.contains(sub)) subs.add(0, sub);
    }

    public void selectDanmaku(Danmaku item) {
        if (item == null || item.isEmpty()) return;
        if (danmakus == null) danmakus = new ArrayList<>();
        int index = danmakus.indexOf(item);
        if (index < 0) danmakus.add(index = 0, item);
        for (int i = 0; i < danmakus.size(); i++) danmakus.get(i).setSelected(i == index);
    }

    public void toggleDanmaku(Danmaku item) {
        if (item == null || item.isEmpty()) return;
        if (item.equals(getSelectedDanmaku())) clearDanmaku();
        else selectDanmaku(item);
    }

    public void addDanmaku(Danmaku item) {
        if (danmakus == null) danmakus = new ArrayList<>();
        if (item == null || item.isEmpty() || danmakus.contains(item)) return;
        item.setSelected(false);
        danmakus.add(item);
    }

    public Danmaku getSelectedDanmaku() {
        if (danmakus == null) return null;
        return danmakus.stream().filter(Danmaku::isSelected).findFirst().orElse(null);
    }

    private void clearDanmaku() {
        if (danmakus == null) return;
        danmakus.forEach(item -> item.setSelected(false));
    }

    public PlaySpec snapshot() {
        return new PlaySpec(key, url,
                headers == null ? null : new HashMap<>(headers),
                format, drm,
                subs == null ? null : new ArrayList<>(subs),
                danmakus == null ? null : new ArrayList<>(danmakus),
                skips == null ? null : new ArrayList<>(skips),
                timeshift,
                metadata);
    }
}
