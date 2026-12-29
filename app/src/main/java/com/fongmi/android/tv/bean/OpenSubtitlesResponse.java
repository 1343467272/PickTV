package com.fongmi.android.tv.bean;

import com.fongmi.android.tv.App;
import com.google.gson.Gson;
import com.google.gson.annotations.SerializedName;

import java.util.Collections;
import java.util.List;

/** Responses of the OpenSubtitles REST API (api.opensubtitles.com/api/v1). */
public final class OpenSubtitlesResponse {

    @SerializedName("data")
    private List<Item> data;
    @SerializedName(value = "message", alternate = "error")
    private String message;
    @SerializedName("errors")
    private Object errors;

    public static OpenSubtitlesResponse from(String text) {
        return from(text, App.gson());
    }

    public static OpenSubtitlesResponse from(String text, Gson gson) {
        OpenSubtitlesResponse response = gson.fromJson(text, OpenSubtitlesResponse.class);
        return response == null ? new OpenSubtitlesResponse() : response;
    }

    /** Empty when the request succeeded, otherwise the message to show the user. */
    public String getError() {
        if (message != null && !message.trim().isEmpty()) return message.trim();
        if (errors != null) {
            String text = String.valueOf(errors).trim();
            if (!text.isEmpty() && !"null".equals(text)) return text;
        }
        return "";
    }

    public List<Item> getItems() {
        return data == null ? Collections.emptyList() : data;
    }

    public static final class Item {

        @SerializedName("id")
        private String id;
        @SerializedName("attributes")
        private Attributes attributes;

        public String getId() {
            return id == null ? "" : id.trim();
        }

        public Attributes getAttributes() {
            return attributes;
        }

        public String getLanguage() {
            return attributes == null ? "" : attributes.getLanguage();
        }

        public String getName() {
            if (attributes == null) return "";
            String title = attributes.getTitle();
            String release = attributes.getRelease();
            if (!release.isEmpty()) return title.isEmpty() ? release : title + " · " + release;
            return title;
        }

        /** First subtitle file of this result; OpenSubtitles downloads are per file. */
        public long getFileId() {
            if (attributes == null) return 0;
            List<File> files = attributes.getFiles();
            return files.isEmpty() ? 0 : files.get(0).getFileId();
        }
    }

    public static final class Attributes {

        @SerializedName("language")
        private String language;
        @SerializedName("download_count")
        private int downloads;
        @SerializedName("release")
        private String release;
        @SerializedName("feature_details")
        private FeatureDetails feature;
        @SerializedName("files")
        private List<File> files;

        public String getLanguage() {
            return language == null ? "" : language.trim();
        }

        public int getDownloads() {
            return downloads;
        }

        public String getRelease() {
            return release == null ? "" : release.trim();
        }

        public List<File> getFiles() {
            return files == null ? Collections.emptyList() : files;
        }

        public String getTitle() {
            return feature == null ? "" : feature.getTitle();
        }
    }

    public static final class FeatureDetails {

        @SerializedName("title")
        private String title;
        @SerializedName("movie_name")
        private String movieName;
        @SerializedName("season_number")
        private Integer season;
        @SerializedName("episode_number")
        private Integer episode;
        @SerializedName("year")
        private Integer year;

        public String getTitle() {
            String name = title != null && !title.trim().isEmpty() ? title.trim() : (movieName == null ? "" : movieName.trim());
            if (season == null || episode == null) return name;
            String suffix = "S" + String.format("%02d", season) + "E" + String.format("%02d", episode);
            return name.isEmpty() ? suffix : name + " " + suffix;
        }
    }

    public static final class File {

        @SerializedName("file_id")
        private long fileId;
        @SerializedName("file_name")
        private String fileName;

        public long getFileId() {
            return fileId;
        }

        public String getFileName() {
            return fileName == null ? "" : fileName.trim();
        }
    }

    /** Response of POST /download: a short lived link plus the remaining daily quota. */
    public static final class Download {

        @SerializedName("link")
        private String link;
        @SerializedName("file_name")
        private String fileName;
        @SerializedName("remaining")
        private Integer remaining;
        @SerializedName("requests")
        private Integer requests;
        @SerializedName(value = "message", alternate = "error")
        private String message;

        public static Download from(String text) {
            return from(text, App.gson());
        }

        public static Download from(String text, Gson gson) {
            Download download = gson.fromJson(text, Download.class);
            return download == null ? new Download() : download;
        }

        public String getLink() {
            return link == null ? "" : link.trim();
        }

        public String getFileName() {
            return fileName == null ? "" : fileName.trim();
        }

        public int getRemaining() {
            return remaining == null ? -1 : remaining;
        }

        public String getError() {
            return message == null ? "" : message.trim();
        }
    }
}
