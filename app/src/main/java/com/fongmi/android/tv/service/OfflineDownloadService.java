package com.fongmi.android.tv.service;

import android.app.Notification;
import android.content.Context;

import androidx.media3.exoplayer.offline.Download;
import androidx.media3.exoplayer.offline.DownloadManager;
import androidx.media3.exoplayer.offline.DownloadNotificationHelper;
import androidx.media3.exoplayer.offline.DownloadRequest;
import androidx.media3.exoplayer.offline.DownloadService;
import androidx.media3.exoplayer.scheduler.Scheduler;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.offline.OfflineDownloader;
import com.fongmi.android.tv.utils.Traffic;

import java.util.List;

/**
 * Foreground-service host for the offline download manager.
 *
 * <p>media3 performs the transfers itself; this service exists so the process is not reclaimed
 * while a download is running and so a progress notification is shown. Requests are sent with
 * {@link #sendAdd} from {@link OfflineDownloader}.</p>
 *
 * <p>While bytes are actually moving, the notification also carries the current transfer speed, so
 * the cache progress can be judged from the notification shade without opening the app.</p>
 */
public class OfflineDownloadService extends DownloadService {

    private static final String CHANNEL_ID = "picktv_offline_download";
    private static final int NOTIFICATION_ID = 1002;

    private static DownloadNotificationHelper helper;
    private static final Traffic.Sampler sampler = Traffic.newSampler();

    public OfflineDownloadService() {
        super(NOTIFICATION_ID, DEFAULT_FOREGROUND_NOTIFICATION_UPDATE_INTERVAL, CHANNEL_ID,
                R.string.offline_notification_channel, R.string.offline_notification_channel_desc);
    }

    public static void sendAdd(Context context, DownloadRequest request) {
        DownloadService.sendAddDownload(context, OfflineDownloadService.class, request, true);
    }

    @Override
    protected DownloadManager getDownloadManager() {
        return OfflineDownloader.get().manager();
    }

    @Override
    protected Scheduler getScheduler() {
        // No scheduling requirements; downloads run whenever the user asked for them.
        return null;
    }

    @Override
    protected Notification getForegroundNotification(List<Download> downloads, int notMetRequirements) {
        Notification notification = helper().buildProgressNotification(this, R.drawable.ic_notification, null,
                getString(R.string.offline_notification_title), downloads, notMetRequirements);
        // media3 re-asks for this notification once a second while the service is in the foreground,
        // which is also what paces the sampler; paused or finished downloads read as no speed.
        String speed = hasDownloading(downloads) ? sampler.sample() : null;
        return speed == null ? notification : withSpeed(notification, speed);
    }

    private static boolean hasDownloading(List<Download> downloads) {
        for (Download download : downloads) if (download.state == Download.STATE_DOWNLOADING) return true;
        return false;
    }

    /**
     * Puts the speed on an already built notification rather than rebuilding the progress text, which
     * media3 localises and formats per download: the collapsed shade gains it as the summary line and
     * the expanded view keeps its per-download lines with the speed appended.
     */
    private Notification withSpeed(Notification notification, String speed) {
        try {
            // recoverBuilder copies the fields but not the style, so the BigText written by the helper
            // is read back from the extras and re-applied with the speed appended.
            Notification.Builder builder = Notification.Builder.recoverBuilder(this, notification);
            CharSequence title = notification.extras.getCharSequence(Notification.EXTRA_TITLE);
            CharSequence progress = notification.extras.getCharSequence(Notification.EXTRA_BIG_TEXT);
            builder.setContentText(speed);
            if (title != null && progress != null) builder.setStyle(new Notification.BigTextStyle().setBigContentTitle(title).bigText(progress + " · " + speed));
            return builder.build();
        } catch (Exception e) {
            return notification;
        }
    }

    private static synchronized DownloadNotificationHelper helper() {
        if (helper == null) helper = new DownloadNotificationHelper(App.get(), CHANNEL_ID);
        return helper;
    }
}
