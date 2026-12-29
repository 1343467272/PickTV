package com.fongmi.android.tv.migration;

import com.fongmi.android.tv.bean.Config;
import com.fongmi.android.tv.bean.Device;
import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.bean.Keep;
import com.fongmi.android.tv.bean.Live;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.bean.Track;
import com.google.gson.annotations.SerializedName;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class MigrationArchiveV2 {

    @SerializedName("formatVersion")
    public int formatVersion = 2;
    @SerializedName("appVersion")
    public String appVersion = "";
    @SerializedName("exportedAt")
    public long exportedAt;
    @SerializedName("selection")
    public MigrationSelection selection = new MigrationSelection();
    @SerializedName("configs")
    public List<Config> configs = new ArrayList<>();
    @SerializedName("sites")
    public List<Site> sites = new ArrayList<>();
    @SerializedName("lives")
    public List<Live> lives = new ArrayList<>();
    @SerializedName("favorites")
    public List<Keep> favorites = new ArrayList<>();
    @SerializedName("history")
    public List<History> history = new ArrayList<>();
    @SerializedName("tracks")
    public List<Track> tracks = new ArrayList<>();
    @SerializedName("devices")
    public List<Device> devices = new ArrayList<>();
    @SerializedName("preferences")
    public Map<String, Object> preferences = new LinkedHashMap<>();
    @SerializedName("credentials")
    public Map<String, Object> credentials = new LinkedHashMap<>();
    @SerializedName("unknownPreferences")
    public Map<String, Object> unknownPreferences = new LinkedHashMap<>();
    @SerializedName("cookies")
    public Map<String, String> cookies = new LinkedHashMap<>();
    @SerializedName("watchParty")
    public WatchPartySecrets watchParty;
    @SerializedName("cookieRegistryComplete")
    public boolean cookieRegistryComplete;

    public static final class WatchPartySecrets {
        @SerializedName("server")
        public String server = "";
        @SerializedName("nickname")
        public String nickname = "";
        @SerializedName("duck")
        public boolean duck;
        @SerializedName("mix")
        public int mix = com.fongmi.android.tv.watchparty.WatchPartyMix.NEUTRAL;
        @SerializedName("shareSources")
        public boolean shareSources = true;
        @SerializedName("chatPopups")
        public boolean chatPopups = true;
        @SerializedName("createKey")
        public String createKey = "";
    }
}
