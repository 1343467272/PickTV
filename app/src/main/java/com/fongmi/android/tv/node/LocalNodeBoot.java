package com.fongmi.android.tv.node;

import android.app.Application;
import android.os.Build;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.setting.BuiltinDefaults;
import com.fongmi.android.tv.utils.Task;

import java.io.BufferedReader;
import java.io.FileReader;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Kicks off auto-start for local Node services when the app is launched.
 *
 * <p>The {@link Application} is created for every process, so this only runs in
 * the main process; service processes (":node", ":nodelocal", ...) are ignored.
 * Work is deferred so it never delays the first frame.</p>
 */
public final class LocalNodeBoot {
    private static final long START_DELAY_MILLIS = 1500;
    private static final AtomicBoolean SCHEDULED = new AtomicBoolean();

    private LocalNodeBoot() {
    }

    public static void schedule() {
        if (!isMainProcessName(currentProcessName())) return;
        if (!SCHEDULED.compareAndSet(false, true)) return;
        App.post(() -> Task.execute(() -> {
            try {
                // 懒人版首次启动会后台解压内置项目，先等它就绪再自启。
                BuiltinDefaults.awaitReady();
                LocalNodeServiceManager.get().autoStartAll();
            } catch (Throwable ignored) {
            }
        }), START_DELAY_MILLIS);
    }

    public static boolean isMainProcessName(String name) {
        return name != null && !name.contains(":");
    }

    public static String currentProcessName() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                String name = Application.getProcessName();
                if (name != null && !name.isEmpty()) return name;
            } catch (Throwable ignored) {
            }
        }
        try (BufferedReader reader = new BufferedReader(new FileReader("/proc/self/cmdline"))) {
            String line = reader.readLine();
            if (line == null) return null;
            int terminator = line.indexOf('\0');
            return terminator >= 0 ? line.substring(0, terminator) : line.trim();
        } catch (Throwable error) {
            return null;
        }
    }
}
