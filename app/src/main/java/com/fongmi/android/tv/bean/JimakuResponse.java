package com.fongmi.android.tv.bean;

import com.google.gson.Gson;
import com.google.gson.annotations.SerializedName;
import com.google.gson.reflect.TypeToken;

import java.util.Collections;
import java.util.List;

/** Responses of the Jimaku API (jimaku.cc/api): anime entries and their subtitle files. */
public final class JimakuResponse {

    private JimakuResponse() {
    }

    public static List<Entry> entries(String text, Gson gson) {
        return list(text, gson, new TypeToken<List<Entry>>() {
        }.getType());
    }

    public static List<File> files(String text, Gson gson) {
        return list(text, gson, new TypeToken<List<File>>() {
        }.getType());
    }

    private static <T> List<T> list(String text, Gson gson, java.lang.reflect.Type type) {
        try {
            List<T> items = gson.fromJson(text, type);
            return items == null ? Collections.emptyList() : items;
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }

    public static final class Entry {

        @SerializedName("id")
        private long id;
        @SerializedName("name")
        private String name;
        @SerializedName("english_name")
        private String englishName;
        @SerializedName("japanese_name")
        private String japaneseName;

        public long getId() {
            return id;
        }

        public String getName() {
            if (englishName != null && !englishName.trim().isEmpty()) return englishName.trim();
            if (name != null && !name.trim().isEmpty()) return name.trim();
            return japaneseName == null ? "" : japaneseName.trim();
        }
    }

    public static final class File {

        @SerializedName("url")
        private String url;
        @SerializedName("name")
        private String name;

        public String getUrl() {
            return url == null ? "" : url.trim();
        }

        public String getName() {
            return name == null ? "" : name.trim();
        }
    }
}
