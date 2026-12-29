package com.fongmi.android.tv.setting;

import com.github.catvod.utils.Prefers;

/**
 * 安卓蜘蛛代理：把本机 JarLoader（DexClassLoader）加载的 dex 蜘蛛，以 TVBox 的
 * {@code /spider/<key>/3/<method>} 协议暴露给同一局域网内的电脑（WinUI 等）。
 *
 * <p>PC 端没有 Dalvik/ART，无法执行 {@code csp_*Amns} 这类 Android dex 蜘蛛；打开本开关后，
 * 电脑可以把这些站点的 apiBase 指向本机的 9978 端口。默认关闭，避免无谓地把 dex 蜘蛛暴露到局域网。</p>
 */
public class SpiderProxySetting {

    public static boolean isEnabled() {
        return Prefers.getBoolean("spider_proxy_enabled", false);
    }

    public static void putEnabled(boolean enabled) {
        Prefers.put("spider_proxy_enabled", enabled);
    }
}
