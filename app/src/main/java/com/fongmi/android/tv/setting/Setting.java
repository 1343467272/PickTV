package com.fongmi.android.tv.setting;

import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.model.ResultScore;
import com.github.catvod.utils.Prefers;

public class Setting {

    public static String getDoh() {
        return Prefers.getString("doh");
    }

    public static void putDoh(String doh) {
        Prefers.put("doh", doh);
    }

    /** A plain DNS server ("1.1.1.1" or "1.1.1.1:53"); empty means the system resolver. */
    public static String getDnsServer() {
        return Prefers.getString("dns_server");
    }

    public static void putDnsServer(String server) {
        Prefers.put("dns_server", server);
    }

    public static String getKeyword() {
        return Prefers.getString("keyword");
    }

    public static void putKeyword(String keyword) {
        Prefers.put("keyword", keyword);
    }

    public static String getHot() {
        return Prefers.getString("hot");
    }

    public static void putHot(String hot) {
        Prefers.put("hot", hot);
    }

    /** How the search result list is ordered; see {@link ResultScore.Mode}. */
    public static ResultScore.Mode getSearchSort() {
        return ResultScore.Mode.of(Prefers.getInt("search_sort", ResultScore.Mode.COMPOSITE.ordinal()));
    }

    public static void putSearchSort(ResultScore.Mode mode) {
        Prefers.put("search_sort", mode.ordinal());
    }

    public static String getUa() {
        return Prefers.getString("ua");
    }

    public static void putUa(String ua) {
        Prefers.put("ua", ua);
    }

    public static String getRemoteQuality() {
        return Prefers.getString("remote_transcode_quality", "auto");
    }

    public static void putRemoteQuality(String quality) {
        Prefers.put("remote_transcode_quality", quality);
    }

    public static int getWall() {
        return Prefers.getInt("wall", 1);
    }

    public static void putWall(int wall) {
        Prefers.put("wall", wall);
    }

    public static int getWallType() {
        return Prefers.getInt("wall_type", 0);
    }

    public static void putWallType(int type) {
        Prefers.put("wall_type", type);
    }

    public static int getReset() {
        return Prefers.getInt("reset", 0);
    }

    public static void putReset(int reset) {
        Prefers.put("reset", reset);
    }

    public static int getSiteMode() {
        return Prefers.getInt("site_mode");
    }

    public static void putSiteMode(int mode) {
        Prefers.put("site_mode", mode);
    }

    public static int getSyncMode() {
        return Prefers.getInt("sync_mode");
    }

    public static void putSyncMode(int mode) {
        Prefers.put("sync_mode", mode);
    }


    public static String getSyncAddress() {
        return Prefers.getString("sync_address");
    }

    public static void putSyncAddress(String address) {
        Prefers.put("sync_address", address);
    }

    public static String getSyncServer() {
        return Prefers.getString("sync_server");
    }

    public static void putSyncServer(String server) {
        Prefers.put("sync_server", server);
    }

    /** 主流式自动同步开关：默认开启（对齐爱奇艺/腾讯视频"默认开启，可在设置中关闭"）。 */
    public static boolean isAutoSync() {
        return Prefers.getBoolean("auto_sync", true);
    }

    public static void putAutoSync(boolean auto) {
        Prefers.put("auto_sync", auto);
    }

    public static boolean isIncognito() {
        return Prefers.getBoolean("incognito");
    }

    public static void putIncognito(boolean incognito) {
        Prefers.put("incognito", incognito);
    }

    public static boolean isAdblock() {
        return Prefers.getBoolean("adblock", true);
    }

    public static void putAdblock(boolean adblock) {
        Prefers.put("adblock", adblock);
    }

    public static boolean isZhuyin() {
        return Prefers.getBoolean("zhuyin");
    }

    public static void putZhuyin(boolean zhuyin) {
        Prefers.put("zhuyin", zhuyin);
    }

    public static int getThemeColor() {
        return Prefers.getInt("theme_color", -1);
    }

    public static void putThemeColor(int color) {
        Prefers.put("theme_color", color);
    }

    public static int getWallColor() {
        return Prefers.getInt("wall_color", 0);
    }

    public static void putWallColor(int color) {
        Prefers.put("wall_color", color);
    }

    public static int getDynamicColor() {
        int color = getThemeColor();
        if (color == -1) return 0;
        return color != 0 ? color : getWallColor();
    }

    public static boolean hasFileManager() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false;
        return new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + App.get().getPackageName())).resolveActivity(App.get().getPackageManager()) != null || new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION).resolveActivity(App.get().getPackageManager()) != null;
    }
}
