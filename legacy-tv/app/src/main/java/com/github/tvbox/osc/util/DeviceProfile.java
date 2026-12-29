package com.github.tvbox.osc.util;

import android.app.ActivityManager;
import android.content.Context;

/**
 * Detects low-end Android TV boxes (for example a 1GB RAM quad-core Cortex-A7)
 * and exposes one flag used to reduce memory and CPU pressure.
 *
 * <p>Kept free of side effects so {@link #compute(long, int, int)} can be unit
 * tested on the JVM.</p>
 */
public final class DeviceProfile {

    /** Devices at or below 1.5GB reported RAM are treated as low-RAM. */
    private static final long LOW_RAM_THRESHOLD_BYTES = 1536L * 1024L * 1024L;
    /** Dalvik/ART heap class at or below 128MB is treated as low-RAM. */
    private static final int LOW_MEMORY_CLASS_MB = 128;
    /** Four or fewer cores (Cortex-A7 class) is treated as low-CPU. */
    private static final int LOW_CPU_CORES = 4;

    private static volatile boolean initialized;
    private static volatile boolean lowEnd;
    private static volatile long totalMemBytes;
    private static volatile int memoryClassMb;
    private static volatile int cpuCores;

    private DeviceProfile() {
    }

    /** Must be called once, early in {@code Application.onCreate()}. */
    public static synchronized void init(Context context) {
        long total = 0L;
        int memClass = 0;
        int cores = Runtime.getRuntime().availableProcessors();
        try {
            ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(info);
                total = info.totalMem;
                memClass = am.getMemoryClass();
            }
        } catch (Throwable ignored) {
            // Some vendor ROMs misreport these values; fall back to CPU/core detection.
        }
        totalMemBytes = total;
        memoryClassMb = memClass;
        cpuCores = cores;
        lowEnd = compute(total, memClass, cores);
        initialized = true;
        LOG.i("echo-device-profile lowEnd=" + lowEnd + ", totalMem=" + total
                + ", memoryClass=" + memClass + ", cores=" + cores);
    }

    static boolean compute(long totalMemBytes, int memoryClassMb, int cpuCores) {
        boolean lowRam = (totalMemBytes > 0L && totalMemBytes <= LOW_RAM_THRESHOLD_BYTES)
                || (memoryClassMb > 0 && memoryClassMb <= LOW_MEMORY_CLASS_MB);
        boolean lowCpu = cpuCores > 0 && cpuCores <= LOW_CPU_CORES;
        return lowRam || lowCpu;
    }

    /** True when the box should run with reduced caches, danmaku and buffers. */
    public static boolean isLowEnd() {
        return lowEnd;
    }

    public static boolean isInitialized() {
        return initialized;
    }

    public static long getTotalMemBytes() {
        return totalMemBytes;
    }

    public static int getMemoryClassMb() {
        return memoryClassMb;
    }

    public static int getCpuCores() {
        return cpuCores;
    }
}
