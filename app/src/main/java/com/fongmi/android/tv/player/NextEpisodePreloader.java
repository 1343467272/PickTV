package com.fongmi.android.tv.player;

import android.text.TextUtils;
import android.util.Log;

import com.fongmi.android.tv.api.SiteApi;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.setting.PreloadSetting;
import com.fongmi.android.tv.utils.Task;

import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Warms the {@link PreloadCache} with the next episode's resolved play result while the current
 * episode is playing.
 *
 * <p>Resolution runs on a background thread through the ordinary spider API so it produces exactly
 * the same {@link Result} playback would have fetched on demand. Only one preload runs at a time;
 * switching episodes or leaving the player cancels the in-flight one.</p>
 *
 * <p>Extractor-backed episodes (thunder / tvbus / p2p / push / youtube / strm / video) are skipped:
 * those extractors hold exclusive state and running {@code Source.stop()}/{@code fetch()} for a
 * background episode would disturb the episode being watched.</p>
 */
public class NextEpisodePreloader {

    private static final String TAG = "PickTVPreload";
    private static final AtomicInteger GENERATION = new AtomicInteger();
    private static final AtomicReference<Future<?>> PENDING = new AtomicReference<>();

    private NextEpisodePreloader() {
    }

    /**
     * Schedules resolution of {@code nextUrl}.
     *
     * @param siteKey    the active site key
     * @param flag       the active play line flag
     * @param currentUrl the episode currently playing ("" when unknown)
     * @param nextUrl    the following episode's URL
     */
    public static void preload(String siteKey, String flag, String currentUrl, String nextUrl) {
        if (!PreloadSetting.isEnabled()) {
            Log.i(TAG, "skip: preload disabled");
            return;
        }
        if (TextUtils.isEmpty(siteKey) || TextUtils.isEmpty(nextUrl)) {
            Log.i(TAG, "skip: empty siteKey/nextUrl site=" + siteKey + " next=" + nextUrl);
            return;
        }
        if (Source.get().isExtractorUrl(currentUrl) || Source.get().isExtractorUrl(nextUrl)) {
            Log.i(TAG, "skip: extractor current=" + currentUrl + " next=" + nextUrl);
            return;
        }

        final String cacheKey = PreloadCache.key(siteKey, flag, nextUrl);
        if (PreloadCache.get().has(cacheKey)) {
            Log.i(TAG, "skip: already cached key=" + cacheKey + " size=" + PreloadCache.get().getSizeBytes());
            return;
        }

        Log.i(TAG, "resolving next key=" + cacheKey);
        final int generation = GENERATION.incrementAndGet();
        cancelPending();
        Future<?> future = Task.executor().submit(() -> {
            try {
                Result result = SiteApi.playerContent(siteKey, flag, nextUrl);
                if (generation != GENERATION.get()) {
                    Log.i(TAG, "aborted (superseded) key=" + cacheKey);
                    return;
                }
                if (result == null || result.getUrl() == null || TextUtils.isEmpty(result.getUrl().v())) {
                    Log.w(TAG, "resolve returned empty url key=" + cacheKey);
                    return;
                }
                PreloadCache.get().put(cacheKey, result);
                Log.i(TAG, "resolved + cached key=" + cacheKey + " entries=" + PreloadCache.get().size() + " fileSize=" + PreloadCache.get().getSizeBytes());
            } catch (Throwable e) {
                Log.w(TAG, "resolve failed key=" + cacheKey + " : " + e.getClass().getSimpleName() + " " + e.getMessage(), e);
            }
        });
        PENDING.set(future);
    }

    /** Invalidates and cancels any in-flight preload. */
    public static void cancel() {
        GENERATION.incrementAndGet();
        cancelPending();
    }

    private static void cancelPending() {
        Future<?> future = PENDING.getAndSet(null);
        if (future != null) future.cancel(true);
    }
}
