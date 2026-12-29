package com.fongmi.android.tv.node;

import android.app.Service;
import android.content.Intent;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Process;
import android.util.Log;

import androidx.annotation.Nullable;

import com.fongmi.node.NodeRuntime;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Runs the embedded Node.js runtime for local Node services.
 *
 * <p>It lives in its own {@code :nodelocal} process so it can coexist with
 * {@link NodeRuntimeService}, which serves the remote Node VOD source. Only one
 * Node main script can run per process, so the split is intentional.</p>
 */
public final class LocalNodeRuntimeService extends Service {
    private static final String TAG = "PickTV-LocalNode";
    private final AtomicBoolean running = new AtomicBoolean();
    private Thread nodeThread;

    private final INodeRuntimeService.Stub binder = new INodeRuntimeService.Stub() {
        @Override
        public void start(String bootstrapPath, String configPath, String modulesPath, INodeRuntimeCallback callback) {
            if (!running.compareAndSet(false, true)) return;
            nodeThread = new Thread(() -> {
                int code = -1;
                try {
                    code = NodeRuntime.start(new String[]{"node", bootstrapPath, configPath}, modulesPath);
                } catch (Throwable error) {
                    Log.e(TAG, "Embedded Node runtime failed: " + error.getClass().getSimpleName());
                } finally {
                    running.set(false);
                    try { if (callback != null) callback.onExit(code); } catch (Throwable ignored) {}
                    stopSelf();
                }
            }, "PickTV-LocalNode");
            nodeThread.start();
        }

        @Override
        public void stop() {
            running.set(false);
            new Handler(Looper.getMainLooper()).postDelayed(() -> Process.killProcess(Process.myPid()), 50);
        }

        @Override
        public int pid() { return Process.myPid(); }

        @Override
        public boolean isRunning() { return running.get(); }
    };

    @Nullable
    @Override
    public IBinder onBind(Intent intent) { return binder; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) { return START_NOT_STICKY; }
}
