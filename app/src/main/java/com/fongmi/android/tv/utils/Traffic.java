package com.fongmi.android.tv.utils;

import android.net.TrafficStats;
import android.view.View;
import android.widget.TextView;

import com.fongmi.android.tv.App;

import java.text.DecimalFormat;

/**
 * Live download throughput of this app, read from {@link TrafficStats}.
 *
 * <p>A {@link Sampler} measures the interval between its own calls, so callers drive the refresh
 * rate: the player's buffering overlay polls once a second, and so does the offline download
 * notification. Those two run on separate samplers, so caching while watching does not make either
 * of them see only half the traffic.</p>
 */
public class Traffic {

    private static final DecimalFormat format = new DecimalFormat("#.0");
    private static final int UID = App.get().getApplicationInfo().uid;
    private static final String UNIT_KB = " KB/s";
    private static final String UNIT_MB = " MB/s";

    private static final Sampler shared = new Sampler();

    public static void setSpeed(TextView view) {
        String speed = shared.sample();
        if (speed == null) return;
        view.setVisibility(View.VISIBLE);
        view.setText(speed);
    }

    public static String sampleSpeed() {
        return shared.sample();
    }

    public static void reset() {
        shared.reset();
    }

    /** An independent measurement, for consumers that must not share the player's sampling cadence. */
    public static Sampler newSampler() {
        return new Sampler();
    }

    public static final class Sampler {

        private long lastTotalRxBytes;
        private long lastTimeStamp;
        private boolean sampled;

        /**
         * Receive speed right now, e.g. {@code "1.2 MB/s"}.
         *
         * <p>Returns null when the platform cannot report per-uid traffic, and on the first sample
         * after a reset, where there is no interval to divide by yet. The sample still records its
         * baseline, so the following call yields a real value.</p>
         */
        public String sample() {
            long nowBytes = TrafficStats.getUidRxBytes(UID);
            if (nowBytes == TrafficStats.UNSUPPORTED) return null;
            long nowTimeStamp = System.currentTimeMillis();
            long nowTotalRxBytes = nowBytes / 1024;
            long elapsed = nowTimeStamp - lastTimeStamp;
            long delta = nowTotalRxBytes - lastTotalRxBytes;
            lastTimeStamp = nowTimeStamp;
            lastTotalRxBytes = nowTotalRxBytes;
            if (!sampled) {
                sampled = true;
                return null;
            }
            if (elapsed <= 0 || delta < 0) return null;
            long speed = delta * 1000 / elapsed;
            return speed < 1000 ? speed + UNIT_KB : format.format(speed / 1024f) + UNIT_MB;
        }

        public void reset() {
            lastTotalRxBytes = 0;
            lastTimeStamp = 0;
            sampled = false;
        }
    }
}
