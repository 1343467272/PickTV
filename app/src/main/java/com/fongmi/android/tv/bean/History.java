package com.fongmi.android.tv.bean;

import android.text.TextUtils;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.room.Entity;
import androidx.room.Ignore;
import androidx.room.PrimaryKey;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.Constant;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.db.AppDatabase;
import com.fongmi.android.tv.impl.Diffable;
import com.google.gson.annotations.SerializedName;
import com.google.gson.reflect.TypeToken;

import java.lang.reflect.Type;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

@Entity
public class History implements Diffable<History> {

    @NonNull
    @PrimaryKey
    @SerializedName("key")
    private String key;
    @SerializedName("vodPic")
    private String vodPic;
    @SerializedName("vodName")
    private String vodName;
    @SerializedName("vodFlag")
    private String vodFlag;
    @SerializedName("vodRemarks")
    private String vodRemarks;
    @SerializedName("episodeUrl")
    private String episodeUrl;
    @SerializedName("revSort")
    private boolean revSort;
    @SerializedName("revPlay")
    private boolean revPlay;
    @SerializedName("createTime")
    private long createTime;
    @SerializedName("opening")
    private long opening;
    @SerializedName("ending")
    private long ending;
    @SerializedName("position")
    private long position;
    @SerializedName("duration")
    private long duration;
    @SerializedName("speed")
    private float speed;
    @SerializedName("scale")
    private int scale;
    @SerializedName("cid")
    private int cid;
    /** 对方设备报告的原始站点 key（跨端匹配用；本机自己的记录可为空）。 */
    @SerializedName("sourceKey")
    private String sourceKey;
    @Ignore
    @SerializedName("siteKey")
    private String archiveSiteKey;

    private transient long updateTime;

    public History() {
        this.speed = 1;
        this.scale = -1;
        this.ending = C.TIME_UNSET;
        this.opening = C.TIME_UNSET;
        this.position = C.TIME_UNSET;
        this.duration = C.TIME_UNSET;
    }

    public static History objectFrom(String str) {
        return App.gson().fromJson(str, History.class);
    }

    public static List<History> arrayFrom(String str) {
        Type listType = new TypeToken<List<History>>() {
        }.getType();
        List<History> items = App.gson().fromJson(str, listType);
        return items == null ? Collections.emptyList() : items;
    }

    public static List<History> get() {
        return get(VodConfig.getCid());
    }

    public static List<History> get(int cid) {
        return AppDatabase.get().getHistoryDao().find(cid, System.currentTimeMillis() - Constant.HISTORY_TIME);
    }

    public static History find(String key) {
        return AppDatabase.get().getHistoryDao().find(VodConfig.getCid(), key);
    }

    public static List<History> findByName(String name) {
        try {
            return AppDatabase.get().getHistoryDao().findByName(VodConfig.getCid(), name);
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }

    public static void delete(int cid) {
        AppDatabase.get().getHistoryDao().delete(cid);
    }

    public static void sync(List<History> targets) {
        reconcileForSync(targets, VodConfig.getCid());
    }

    /** Merges synced history for a specific config without activating or reloading it. */
    public static void sync(int cid, List<History> targets) {
        reconcileForSync(targets, cid);
    }

    public static List<History> prepareSync() {
        int cid = VodConfig.getCid();
        reconcileForSync(Collections.emptyList(), cid);
        return get(cid);
    }

    /**
     * 只把对方的进度与集数写回本机记录；线路（vodFlag）、封面（vodPic）、片头片尾、
     * 排序（revSort/revPlay）、缩放等本机字段保持不变。
     */
    public static History mergeProgress(History local, History remote) {
        if (local == null) return remote;
        if (remote == null) return local;
        local.position = remote.position;
        local.duration = remote.duration;
        local.speed = remote.speed;
        local.createTime = remote.createTime;
        local.vodRemarks = remote.vodRemarks;
        local.episodeUrl = remote.episodeUrl;
        return local;
    }

    /**
     * 只同步"本机当前配置源里已有（或站点存在）"的记录，且只写回进度与集数：
     * 1. 先按 key（含对方给的 sourceKey 还原后的 key）匹配本机记录；
     * 2. 匹配不到再按规范化片名匹配同名记录；
     * 3. 都没有时，只有对方站点 key 在本机配置里存在才整条导入；
     * 4. 否则跳过（不是同一个配置源/本机不存在的站点，不产生点不开的记录）。
     * 匹配到本机记录时保留本机线路、封面、片头片尾与排序。
     */
    private static void reconcileForSync(List<History> targets, int cid) {
        if (targets == null || targets.isEmpty()) return;
        AppDatabase database = AppDatabase.get();
        database.runInTransaction(() -> {
            List<History> existing = database.getHistoryDao().findAll(cid);
            Map<String, History> localByKey = new LinkedHashMap<>();
            Map<String, History> localByName = new LinkedHashMap<>();
            for (History item : existing) {
                localByKey.put(item.getKey(), item);
                localByName.putIfAbsent(HistorySyncPolicy.identity(item.getVodName(), item.getKey()), item);
            }
            for (History remote : targets) {
                if (remote == null || remote.getKey() == null || remote.getKey().isEmpty()) continue;
                remote.setCid(cid);

                // 对端站点 key 命名可能与本机不同（本机配置是 AiNewJuTou，对端 Node 宿主上报 nodejs_jutou）。
                // 先按「去前缀 + 归一化 + 忽略大小写/子串」宽松解析到本机站点，再把 key 重写成本机站点 key：
                // 既能匹配到已有记录，导入的新记录也能点开播放，不会因为 key 对不上被整条丢掉。
                String resolvedSite = HistorySyncPolicy.resolveSiteKey(
                        remote.getSourceKey(), remote.getArchiveSiteKey(), remote.getSiteKey());
                if (!TextUtils.isEmpty(resolvedSite)) {
                    HistorySyncPolicy.KeyParts parts = HistorySyncPolicy.parseKey(remote.getKey());
                    if (parts != null && !TextUtils.isEmpty(parts.vodId())) {
                        remote.setKey(resolvedSite + AppDatabase.SYMBOL + parts.vodId() + AppDatabase.SYMBOL + cid);
                    }
                    remote.setSourceKey(resolvedSite);
                    remote.setArchiveSiteKey(resolvedSite);
                }

                History local = findLocal(remote, localByKey, localByName);
                if (local != null) {
                    if (!HistorySyncPolicy.preferCandidate(remote.getCreateTime(), remote.getPosition(), remote.getKey(),
                            local.getCreateTime(), local.getPosition(), local.getKey())) continue;
                    database.getHistoryDao().insertOrUpdate(mergeProgress(local, remote));
                } else if (siteExists(remote.getSourceKey()) || siteExists(remote.getSiteKey())) {
                    database.getHistoryDao().insertOrUpdate(remote);
                }
            }
        });
    }

    private static History findLocal(History remote, Map<String, History> byKey, Map<String, History> byName) {
        History local = byKey.get(remote.getKey());
        if (local != null) return local;
        HistorySyncPolicy.KeyParts parts = HistorySyncPolicy.parseKey(remote.getKey());
        if (parts != null && !TextUtils.isEmpty(remote.getSourceKey())) {
            local = byKey.get(HistorySyncPolicy.canonicalKey(parts.vodId(), remote.getSourceKey(), remote.getCid()));
            if (local != null) return local;
        }
        return byName.get(HistorySyncPolicy.identity(remote.getVodName(), remote.getKey()));
    }

    private static boolean siteExists(String key) {
        return !TextUtils.isEmpty(key) && !VodConfig.get().getSite(key).isEmpty();
    }

    private static void selectWinner(Map<String, History> winners, History candidate) {
        String identity = HistorySyncPolicy.identity(candidate.getVodName(), candidate.getKey());
        History current = winners.get(identity);
        if (current == null || HistorySyncPolicy.preferCandidate(
                candidate.getCreateTime(), candidate.getPosition(), candidate.getKey(),
                current.getCreateTime(), current.getPosition(), current.getKey())) {
            winners.put(identity, candidate);
        }
    }

    private static void selectWinnerByKey(Map<String, History> winners, History candidate) {
        History current = winners.get(candidate.getKey());
        if (current == null || HistorySyncPolicy.preferCandidate(
                candidate.getCreateTime(), candidate.getPosition(), candidate.getKey(),
                current.getCreateTime(), current.getPosition(), current.getKey())) {
            winners.put(candidate.getKey(), candidate);
        }
    }

    @NonNull
    public String getKey() {
        return key;
    }

    public void setKey(@NonNull String key) {
        this.key = key;
    }

    public String getVodPic() {
        return vodPic;
    }

    public void setVodPic(String vodPic) {
        this.vodPic = vodPic;
    }

    public String getVodName() {
        return vodName;
    }

    public void setVodName(String vodName) {
        this.vodName = vodName;
    }

    public String getVodFlag() {
        return vodFlag;
    }

    public void setVodFlag(String vodFlag) {
        this.vodFlag = vodFlag;
    }

    public String getVodRemarks() {
        return vodRemarks == null ? "" : vodRemarks;
    }

    public void setVodRemarks(String vodRemarks) {
        this.vodRemarks = vodRemarks;
    }

    public String getEpisodeUrl() {
        return episodeUrl == null ? "" : episodeUrl;
    }

    public void setEpisodeUrl(String episodeUrl) {
        this.episodeUrl = episodeUrl;
    }

    public boolean isRevSort() {
        return revSort;
    }

    public void setRevSort(boolean revSort) {
        this.revSort = revSort;
    }

    public boolean isRevPlay() {
        return revPlay;
    }

    public void setRevPlay(boolean revPlay) {
        this.revPlay = revPlay;
    }

    public long getCreateTime() {
        return createTime;
    }

    public void setCreateTime(long createTime) {
        this.createTime = createTime;
    }

    public long getUpdateTime() {
        return updateTime;
    }

    public long getOpening() {
        return opening;
    }

    public void setOpening(long opening) {
        this.opening = opening;
    }

    public long getEnding() {
        return ending;
    }

    public void setEnding(long ending) {
        this.ending = ending;
    }

    public long getPosition() {
        return position;
    }

    public void setPosition(long position) {
        this.position = position;
    }

    public long getDuration() {
        return duration;
    }

    public void setDuration(long duration) {
        this.duration = duration;
    }

    public float getSpeed() {
        return speed;
    }

    public void setSpeed(float speed) {
        this.speed = speed;
    }

    public int getScale() {
        return scale;
    }

    public void setScale(int scale) {
        this.scale = scale;
    }

    public int getCid() {
        return cid;
    }

    public void setCid(int cid) {
        this.cid = cid;
    }

    public String getSourceKey() {
        return sourceKey == null ? "" : sourceKey;
    }

    public void setSourceKey(String sourceKey) {
        this.sourceKey = sourceKey;
    }

    public History cid(int cid) {
        setCid(cid);
        return this;
    }

    public String getArchiveSiteKey() {
        return archiveSiteKey == null ? "" : archiveSiteKey;
    }

    public void setArchiveSiteKey(String archiveSiteKey) {
        this.archiveSiteKey = archiveSiteKey;
    }

    public String getSiteName() {
        return VodConfig.get().getSite(getSiteKey()).getName();
    }

    public String getSiteKey() {
        HistorySyncPolicy.KeyParts parts = HistorySyncPolicy.parseKey(getKey());
        return parts == null ? "" : parts.siteKey();
    }

    public String getVodId() {
        HistorySyncPolicy.KeyParts parts = HistorySyncPolicy.parseKey(getKey());
        return parts == null ? "" : parts.vodId();
    }

    public boolean hasPlayableIdentity() {
        return HistorySyncPolicy.parseKey(getKey()) != null;
    }

    public Flag getFlag() {
        return Flag.create(getVodFlag());
    }

    public Episode getEpisode() {
        return Episode.create(getVodRemarks(), getEpisodeUrl());
    }

    public int getSiteVisible() {
        return TextUtils.isEmpty(getSiteName()) ? View.GONE : View.VISIBLE;
    }

    public int getRevPlayText() {
        return isRevPlay() ? R.string.play_backward : R.string.play_forward;
    }

    public int getRevPlayHint() {
        return isRevPlay() ? R.string.play_backward_hint : R.string.play_forward_hint;
    }

    private boolean shouldMerge(History item, boolean force) {
        if (!force && getKey().equals(item.getKey())) return false;
        if (getDuration() <= 0 || item.getDuration() <= 0) return true;
        return Math.abs(getDuration() - item.getDuration()) <= TimeUnit.MINUTES.toMillis(10);
    }

    private History copyTo(History item) {
        if (getOpening() > 0) item.setOpening(getOpening());
        if (getEnding() > 0) item.setEnding(getEnding());
        if (getSpeed() != 1) item.setSpeed(getSpeed());
        return this;
    }

    public boolean canSave() {
        return getPosition() > 0 && getDuration() > 0;
    }

    public boolean canSync() {
        return System.currentTimeMillis() - getUpdateTime() > 5000;
    }

    public History merge() {
        merge(false);
        return this;
    }

    private History merge(boolean force) {
        return merge(findByName(getVodName()), force);
    }

    private History merge(List<History> items, boolean force) {
        for (History item : items) if (item.shouldMerge(this, force)) item.copyTo(this).delete();
        return this;
    }

    public void replace(String key) {
        delete();
        setKey(key);
    }

    public History save(int cid) {
        return cid(cid).merge(true).save();
    }

    public History save() {
        updateTime = System.currentTimeMillis();
        AppDatabase.get().getHistoryDao().insertOrUpdate(this);
        return this;
    }

    public History delete() {
        AppDatabase.get().getHistoryDao().delete(VodConfig.getCid(), getKey());
        AppDatabase.get().getTrackDao().delete(getKey());
        return this;
    }

    public void findEpisode(List<Flag> flags) {
        if (flags.isEmpty()) return;
        setVodFlag(flags.get(0).getFlag());
        if (!flags.get(0).getEpisodes().isEmpty()) setVodRemarks(flags.get(0).getEpisodes().get(0).getName());
        for (History item : findByName(getVodName())) {
            if (getPosition() > 0) break;
            for (Flag flag : flags) {
                Episode episode = flag.find(item.getVodRemarks(), true);
                if (episode == null) continue;
                item.copyTo(this);
                setVodFlag(flag.getFlag());
                setPosition(item.getPosition());
                setVodRemarks(episode.getName());
                break;
            }
        }
    }

    @Override
    public boolean equals(@Nullable Object obj) {
        if (this == obj) return true;
        if (!(obj instanceof History it)) return false;
        return Objects.equals(getKey(), it.getKey());
    }

    @Override
    public int hashCode() {
        return Objects.hash(getKey());
    }

    @NonNull
    @Override
    public String toString() {
        return App.gson().toJson(this);
    }

    @Override
    public boolean isSameItem(History other) {
        return equals(other);
    }

    @Override
    public boolean isSameContent(History other) {
        return getVodName().equals(other.getVodName()) && getVodPic().equals(other.getVodPic()) && getCreateTime() == other.getCreateTime();
    }
}
