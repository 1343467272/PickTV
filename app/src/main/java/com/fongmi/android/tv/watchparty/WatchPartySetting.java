package com.fongmi.android.tv.watchparty;

import android.content.ContentResolver;
import android.content.Context;
import android.os.Build;
import android.provider.Settings;

import com.fongmi.android.tv.App;
import com.github.catvod.utils.Prefers;

import java.util.Locale;
import java.util.UUID;

public final class WatchPartySetting {

    private static final String SERVER = "watch_party_server";
    private static final String NICKNAME = "watch_party_nickname";
    private static final String CREATE_KEY = "watch_party_create_key";
    private static final String DEVICE_ID = "watch_party_device_id";
    private static final String DUCK = "watch_party_duck";
    private static final String MIX = "watch_party_mix";
    private static final String SHARE_SOURCES = "watch_party_share_sources";
    private static final String CHAT_POPUPS = "watch_party_chat_popups";
    static final String REMOVED_P2P_COORDINATOR = "watch_party_p2p_coordinator";
    static final String REMOVED_P2P_CREATE_KEY = "watch_party_p2p_create_key";

    private WatchPartySetting() {
    }

    public static String getServer() {
        return Prefers.getString(SERVER).replaceAll("/+$", "");
    }

    public static void setServer(String value) {
        Prefers.put(SERVER, value == null ? "" : value.trim().replaceAll("/+$", ""));
    }

    public static boolean isValidServer(String value) {
        return WatchPartyServerAddress.isValid(value);
    }

    /** Normalizes a user entered server address, or returns "" when invalid. */
    public static String normalizeServer(String value) {
        return WatchPartyServerAddress.normalize(value);
    }

    public static String getNickname() {
        String stored = Prefers.getString(NICKNAME, "");
        String detected = detectedDeviceName();
        if (stored.isEmpty()) return detected;
        // 旧版懒人包把昵称固定成 Build.MODEL（如 PHK110）；用户没改过时升级为可读的设备名。
        if (stored.equals(Build.MODEL) && !detected.equals(stored)) return detected;
        return stored;
    }

    /** 自动识别设备名：系统设备名 → 蓝牙名 → 厂商+型号 → 型号，限制为服务端允许的 24 个字符。 */
    public static String detectedDeviceName() {
        String name = "";
        try {
            ContentResolver resolver = App.get().getContentResolver();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                name = Settings.Global.getString(resolver, Settings.Global.DEVICE_NAME);
            }
            if (name == null || name.trim().isEmpty()) {
                name = Settings.Secure.getString(resolver, "bluetooth_name");
            }
        } catch (Throwable ignored) {
        }
        if (name == null || name.trim().isEmpty()) {
            String manufacturer = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER.trim();
            String model = Build.MODEL == null ? "" : Build.MODEL.trim();
            boolean prefixed = !manufacturer.isEmpty() && model.toLowerCase(Locale.ROOT).startsWith(manufacturer.toLowerCase(Locale.ROOT));
            name = (!manufacturer.isEmpty() && !prefixed) ? manufacturer + " " + model : model;
        }
        String value = name == null ? "" : name.trim();
        return value.length() > 24 ? value.substring(0, 24) : value;
    }

    public static void setNickname(String value) {
        Prefers.put(NICKNAME, value == null ? "" : value.trim());
    }

    public static String getCreateKey(Context context) {
        return SecretStore.get(context, CREATE_KEY);
    }

    public static void setCreateKey(Context context, String value) {
        SecretStore.put(context, CREATE_KEY, value == null ? "" : value);
    }

    public static String getDeviceId() {
        String value = Prefers.getString(DEVICE_ID);
        if (value.length() >= 8) return value;
        Prefers.put(DEVICE_ID, value = UUID.randomUUID().toString());
        return value;
    }

    public static boolean isDuckingEnabled() {
        return Prefers.getBoolean(DUCK, false);
    }

    public static void setDuckingEnabled(boolean value) {
        Prefers.put(DUCK, value);
    }

    /** Voice/video balance stored as the 0-100 slider value; see {@link WatchPartyMix}. */
    public static int getMix() {
        return WatchPartyMix.clamp(Prefers.getInt(MIX, WatchPartyMix.NEUTRAL));
    }

    public static void setMix(int percent) {
        Prefers.put(MIX, WatchPartyMix.clamp(percent));
    }

    public static boolean isSourceSharingEnabled() {
        return Prefers.getBoolean(SHARE_SOURCES, true);
    }

    public static void setSourceSharingEnabled(boolean value) {
        Prefers.put(SHARE_SOURCES, value);
    }

    public static boolean isChatPopupsEnabled() {
        return Prefers.getBoolean(CHAT_POPUPS, true);
    }

    public static void setChatPopupsEnabled(boolean value) {
        Prefers.put(CHAT_POPUPS, value);
    }

    public static void cleanupRemovedSettings() {
        Prefers.remove(REMOVED_P2P_COORDINATOR);
        Prefers.remove(REMOVED_P2P_CREATE_KEY);
    }

    public static void exportTo(Context context, com.fongmi.android.tv.migration.MigrationArchiveV2.WatchPartySecrets target) {
        target.server = getServer();
        target.nickname = getNickname();
        target.duck = isDuckingEnabled();
        target.mix = getMix();
        target.shareSources = isSourceSharingEnabled();
        target.chatPopups = isChatPopupsEnabled();
        target.createKey = getCreateKey(context);
    }

    public static void importFrom(Context context, com.fongmi.android.tv.migration.MigrationArchiveV2.WatchPartySecrets source) {
        if (source == null) return;
        setServer(source.server);
        setNickname(source.nickname);
        setDuckingEnabled(source.duck);
        setMix(source.mix);
        setSourceSharingEnabled(source.shareSources);
        setChatPopupsEnabled(source.chatPopups);
        setCreateKey(context, source.createKey);
    }
}
