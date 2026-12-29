package com.fongmi.android.tv.bean;

import android.text.TextUtils;

import androidx.room.Entity;
import androidx.room.Ignore;
import androidx.room.Index;
import androidx.room.PrimaryKey;

import com.fongmi.android.tv.db.AppDatabase;
import com.google.gson.annotations.SerializedName;

import java.util.Collections;
import java.util.List;

@Entity(indices = @Index(value = {"key", "type"}, unique = true))
public class Track {

    @PrimaryKey(autoGenerate = true)
    @SerializedName("id")
    private int id;
    @SerializedName("type")
    private int type;
    @SerializedName("key")
    private String key;
    @SerializedName("name")
    private String name;
    @SerializedName("format")
    private String format;
    @SerializedName("selected")
    private boolean selected;
    /** Transient UI badge ("主"/"副"); never persisted. */
    @Ignore
    @SerializedName("mark")
    private String mark;
    /** Transient identity of the source format, used to pick a secondary track. */
    @Ignore
    @SerializedName("formatKey")
    private String formatKey;
    /**
     * Transient second line shown under the track name (measured picture details for video rows).
     * Never persisted: {@link #format} is the identity used to restore a saved selection.
     */
    @Ignore
    @SerializedName("detail")
    private String detail;

    public Track(int type, String name, String format) {
        this.type = type;
        this.name = name;
        this.format = format;
    }

    public static List<Track> find(String key) {
        return TextUtils.isEmpty(key) ? Collections.emptyList() : AppDatabase.get().getTrackDao().find(key);
    }

    public static void delete(String key) {
        if (TextUtils.isEmpty(key)) return;
        AppDatabase.get().getTrackDao().delete(key);
    }

    public int getId() {
        return id;
    }

    public void setId(int id) {
        this.id = id;
    }

    public int getType() {
        return type;
    }

    public void setType(int type) {
        this.type = type;
    }

    public String getKey() {
        return key;
    }

    public void setKey(String key) {
        this.key = key;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getFormat() {
        return format;
    }

    public void setFormat(String format) {
        this.format = format;
    }

    public boolean isSelected() {
        return selected;
    }

    public void setSelected(boolean selected) {
        this.selected = selected;
    }

    public String getMark() {
        return TextUtils.isEmpty(mark) ? "" : mark;
    }

    public void setMark(String mark) {
        this.mark = mark;
    }

    public Track mark(String mark) {
        setMark(mark);
        return this;
    }

    public String getFormatKey() {
        return TextUtils.isEmpty(formatKey) ? "" : formatKey;
    }

    public void setFormatKey(String formatKey) {
        this.formatKey = formatKey;
    }

    public Track formatKey(String formatKey) {
        setFormatKey(formatKey);
        return this;
    }

    public String getDetail() {
        return TextUtils.isEmpty(detail) ? "" : detail;
    }

    public void setDetail(String detail) {
        this.detail = detail;
    }

    public Track detail(String detail) {
        setDetail(detail);
        return this;
    }

    public Track key(String key) {
        setKey(key);
        return this;
    }

    public Track toggle() {
        setSelected(!isSelected());
        return this;
    }

    public Track save() {
        if (TextUtils.isEmpty(getKey())) return this;
        AppDatabase.get().getTrackDao().insert(this);
        return this;
    }
}
