package com.fongmi.android.tv.node;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.utils.Task;

/**
 * Foreground keep-alive for running local Node services.
 *
 * <p>Android may reclaim the {@code :nodelocal} process while the app is in the
 * background; a low-importance foreground notification keeps the services
 * alive and gives the user a single "stop all" action.</p>
 */
public final class LocalNodeForegroundService extends Service {
    private static final String CHANNEL = "local_node";
    private static final int ID = 9530;
    private static final String EXTRA_COUNT = "count";
    private static final String ACTION_STOP = "local_node_stop";

    public static void sync(Context context, int count) {
        Intent intent = new Intent(context, LocalNodeForegroundService.class);
        intent.putExtra(EXTRA_COUNT, count);
        ContextCompat.startForegroundService(context, intent);
    }

    public static void stop(Context context) {
        context.stopService(new Intent(context, LocalNodeForegroundService.class));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager != null) manager.createNotificationChannel(
                    new NotificationChannel(CHANNEL, getString(R.string.local_node_title), NotificationManager.IMPORTANCE_LOW));
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            Task.execute(() -> LocalNodeServiceManager.get().shutdown());
            stopSelf();
            return START_NOT_STICKY;
        }
        int count = intent == null ? 0 : intent.getIntExtra(EXTRA_COUNT, 0);
        if (count <= 0) {
            stopSelf();
            return START_NOT_STICKY;
        }
        int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE ? ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC : 0;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) ServiceCompat.startForeground(this, ID, notification(count), type);
        else startForeground(ID, notification(count));
        return START_NOT_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // The user removed the app from recents ("fully exited"): stop every local Node
        // project and shut the runtime down instead of leaving a background process (and
        // its notification) behind. Auto-start projects are launched again on next launch.
        Task.execute(() -> LocalNodeServiceManager.get().shutdown());
        stopSelf();
        super.onTaskRemoved(rootIntent);
    }

    private Notification notification(int count) {
        Intent launch = getPackageManager().getLaunchIntentForPackage(getPackageName());
        PendingIntent content = PendingIntent.getActivity(this, 0, launch == null ? new Intent() : launch,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, getClass()).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(getString(R.string.local_node_title))
                .setContentText(getString(R.string.local_node_foreground_text, count))
                .setContentIntent(content)
                .setOngoing(true)
                .addAction(0, getString(R.string.local_node_stop_all), stop)
                .build();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) { return null; }
}
