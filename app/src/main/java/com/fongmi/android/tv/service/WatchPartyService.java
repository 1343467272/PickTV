package com.fongmi.android.tv.service;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.IBinder;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.watchparty.WatchPartyManager;

public class WatchPartyService extends Service {

    private static final String CHANNEL = "watch_party";
    private static final int ID = 9487;
    private static final String ACTION_MIC = "watch_party_mic";
    private static final String ACTION_LEAVE = "watch_party_leave";

    public static void update(Context context) {
        ContextCompat.startForegroundService(context, new Intent(context, WatchPartyService.class));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager manager = getSystemService(NotificationManager.class);
            manager.createNotificationChannel(new NotificationChannel(CHANNEL, getString(R.string.party_title), NotificationManager.IMPORTANCE_LOW));
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        WatchPartyManager party = WatchPartyManager.get();
        if (intent != null && ACTION_LEAVE.equals(intent.getAction())) party.leave();
        else if (intent != null && ACTION_MIC.equals(intent.getAction())) {
            boolean canEnable = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
            if (party.isMicrophoneEnabled() || canEnable) party.setMicrophoneEnabled(!party.isMicrophoneEnabled());
        }
        // A service started through startForegroundService must call startForeground within a few
        // seconds even when it is about to stop; otherwise the system raises
        // ForegroundServiceDidNotStartInTimeException. Always promote first, then stop when idle.
        int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE ? ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING : 0;
        if (party.isMicrophoneEnabled()) type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) ServiceCompat.startForeground(this, ID, notification(), type);
        else startForeground(ID, notification());
        if (!party.isJoined()) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    private Notification notification() {
        WatchPartyManager party = WatchPartyManager.get();
        Intent launch = getPackageManager().getLaunchIntentForPackage(getPackageName());
        PendingIntent content = PendingIntent.getActivity(this, 0, launch == null ? new Intent() : launch, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent mic = PendingIntent.getService(this, 1, new Intent(this, getClass()).setAction(ACTION_MIC), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent leave = PendingIntent.getService(this, 2, new Intent(this, getClass()).setAction(ACTION_LEAVE), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        NotificationCompat.Builder builder = new NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(getString(R.string.party_room, party.getRoomCode()))
                .setContentText(getString(party.isMicrophoneEnabled() ? R.string.party_mic_on : R.string.party_mic_off)).setContentIntent(content).setOngoing(true);
        if (party.isMicrophoneEnabled() || checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            builder.addAction(0, getString(party.isMicrophoneEnabled() ? R.string.party_mute : R.string.party_unmute), mic);
        }
        return builder.addAction(0, getString(R.string.party_leave), leave).build();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) { return null; }
}
