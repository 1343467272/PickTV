package com.fongmi.android.tv.migration;

import com.google.gson.annotations.SerializedName;

public final class MigrationSelection {

    public static MigrationSelection historyOnly() {
        MigrationSelection value = new MigrationSelection();
        value.sources = false;
        value.favorites = false;
        value.history = true;
        value.preferences = false;
        value.credentials = false;
        value.cookies = false;
        value.watchParty = false;
        value.devices = false;
        value.unknownPreferences = false;
        return value;
    }

    @SerializedName("sources")
    public boolean sources = true;
    @SerializedName("favorites")
    public boolean favorites = true;
    @SerializedName("history")
    public boolean history;
    @SerializedName("preferences")
    public boolean preferences = true;
    @SerializedName("credentials")
    public boolean credentials;
    @SerializedName("cookies")
    public boolean cookies;
    @SerializedName("watchParty")
    public boolean watchParty;
    @SerializedName("devices")
    public boolean devices;
    @SerializedName("unknownPreferences")
    public boolean unknownPreferences;

    public void normalizeDependencies(boolean replace) {
        if (replace && sources) {
            favorites = true;
            history = true;
        }
    }
}
