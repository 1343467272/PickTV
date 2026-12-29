package com.fongmi.android.tv.bean;

import com.fongmi.android.tv.App;
import com.google.gson.Gson;
import com.google.gson.annotations.SerializedName;

import java.util.Collections;
import java.util.List;

/** Response of the SubDL search API (api.subdl.com/api/v1/subtitles). */
public final class SubdlResponse {

    @SerializedName("status")
    private boolean status;
    @SerializedName(value = "error", alternate = "message")
    private String error;
    @SerializedName("subtitles")
    private List<Subtitle> subtitles;

    public static SubdlResponse from(String text) {
        return from(text, App.gson());
    }

    public static SubdlResponse from(String text, Gson gson) {
        SubdlResponse response = gson.fromJson(text, SubdlResponse.class);
        return response == null ? new SubdlResponse() : response;
    }

    /** Empty when the request succeeded, otherwise the message to show the user. */
    public String getError() {
        if (status) return "";
        return error == null || error.trim().isEmpty() ? "SubDL request failed" : error.trim();
    }

    public List<Subtitle> getSubtitles() {
        return subtitles == null ? Collections.emptyList() : subtitles;
    }

    public static final class Subtitle {

        @SerializedName("name")
        private String name;
        @SerializedName(value = "language", alternate = "lang")
        private String language;
        @SerializedName("url")
        private String url;
        @SerializedName("release")
        private String release;
        @SerializedName("downloads")
        private int downloads;

        public String getName() {
            if (name != null && !name.trim().isEmpty()) return name.trim();
            if (release != null && !release.trim().isEmpty()) return release.trim();
            return url == null ? "" : url.trim();
        }

        public String getLanguage() {
            return language == null ? "" : language.trim();
        }

        public String getUrl() {
            return url == null ? "" : url.trim();
        }

        public int getDownloads() {
            return downloads;
        }
    }
}
