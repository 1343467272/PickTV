package com.fongmi.android.tv.offline;

/** One episode of a show, as offered to the range picker. */
public class OfflineEpisode {

    private final String name;
    private final String url;
    private final int number;

    public OfflineEpisode(String name, String url, int number) {
        this.name = name == null ? "" : name;
        this.url = url == null ? "" : url;
        this.number = number;
    }

    public String getName() { return name; }
    public String getUrl() { return url; }
    public int getNumber() { return number; }
}
