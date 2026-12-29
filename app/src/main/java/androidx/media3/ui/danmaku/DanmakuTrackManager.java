/*
 * Patched copy of DanmakuTrackManager from the vendored danmaku engine AAR (app/libs/lib-ui-danmaku-release.aar,
 * Media3 danmaku UI module, Apache License 2.0). Kept in-tree as source because PickTV adds the
 * "rolling danmaku fixed speed" option (scrollFixedVelocity), which the prebuilt AAR cannot express:
 * its scrolling duration is global, while the fixed-speed mode (same semantics as PiliPlus
 * canvas_danmaku's scrollFixedVelocity) needs a per-danmaku duration of
 * (viewWidth + measuredWidth) / (viewWidth / durationMs).
 *
 * The replaced classes are stripped from that AAR at build time by the
 * stripDanmakuEngineClasses Gradle task; re-verify this file if the AAR is ever upgraded.
 */
package androidx.media3.ui.danmaku;

import androidx.annotation.Nullable;
import androidx.media3.ui.danmaku.DanmakuConfig;
import androidx.media3.ui.danmaku.DanmakuRenderItem;
import java.util.Arrays;

final class DanmakuTrackManager {
    private DanmakuConfig config = DanmakuConfig.DEFAULT;
    private DanmakuRenderItem[] scrollTails = new DanmakuRenderItem[0];
    private DanmakuRenderItem[] reverseTails = new DanmakuRenderItem[0];
    private long[] topExpiries = new long[0];
    private long[] bottomExpiries = new long[0];
    private int viewWidth;
    private float textSizePx;
    private float trackHeight;
    private int nextScrollTrack;
    private int nextReverseTrack;
    private int nextTopTrack;
    private int nextBottomTrack;

    DanmakuTrackManager() {
    }

    private static int configuredCount(int automaticCount, int configuredCount) {
        if (configuredCount <= 0) {
            return Math.max(1, automaticCount);
        }
        return Math.max(1, Math.min(automaticCount, configuredCount));
    }

    private static void activate(DanmakuRenderItem item, long currentMs, int trackIndex, int trackSpan) {
        item.trackIndex = trackIndex;
        item.trackSpan = trackSpan;
        item.activatedTimeMs = currentMs;
        item.active = true;
    }

    private static void recordLatest(DanmakuRenderItem[] tracks, DanmakuRenderItem item, int start, int end) {
        for (int i = start; i < end; ++i) {
            DanmakuRenderItem previous = tracks[i];
            if (previous != null && item.activatedTimeMs <= previous.activatedTimeMs) continue;
            tracks[i] = item;
        }
    }

    void setConfig(DanmakuConfig config) {
        this.config = config;
    }

    void update(DanmakuConfig config, int viewWidth, int viewHeight, float textSizePx, float trackHeight) {
        this.setConfig(config);
        this.viewWidth = viewWidth;
        this.textSizePx = textSizePx;
        this.trackHeight = trackHeight;
        if (viewHeight <= 0 || trackHeight <= 0.0f) {
            return;
        }
        int availableTracks = (int)((float)viewHeight / trackHeight);
        int scrollTracks = (int)((float)availableTracks * config.scrollAreaRatio);
        int autoFixedTracks = Math.max(1, availableTracks / 3);
        int scrollTrackCount = DanmakuTrackManager.configuredCount(scrollTracks, config.maxScrollLines);
        int topTrackCount = DanmakuTrackManager.configuredCount(autoFixedTracks, config.maxTopLines);
        int bottomTrackCount = DanmakuTrackManager.configuredCount(autoFixedTracks, config.maxBottomLines);
        if (this.scrollTails.length != scrollTrackCount) {
            this.scrollTails = new DanmakuRenderItem[scrollTrackCount];
        }
        if (this.reverseTails.length != scrollTrackCount) {
            this.reverseTails = new DanmakuRenderItem[scrollTrackCount];
        }
        if (this.topExpiries.length != topTrackCount) {
            this.topExpiries = new long[topTrackCount];
        }
        if (this.bottomExpiries.length != bottomTrackCount) {
            this.bottomExpiries = new long[bottomTrackCount];
        }
        this.clearOccupancy();
        this.resetIndexes();
    }

    boolean tryActivate(DanmakuRenderItem item, long currentMs) {
        switch (item.type) {
            case 1: {
                return this.assignMoving(item, currentMs, false);
            }
            case 6: {
                return this.assignMoving(item, currentMs, true);
            }
            case 5: {
                return this.assignFixed(item, currentMs, false);
            }
            case 4: {
                return this.assignFixed(item, currentMs, true);
            }
            case 7: {
                DanmakuTrackManager.activate(item, currentMs, 0, 1);
                return true;
            }
        }
        return false;
    }

    void forceActivate(DanmakuRenderItem item, long currentMs) {
        switch (item.type) {
            case 1: 
            case 6: {
                this.assignWithoutCollision(item, currentMs, this.scrollTails.length, false);
                break;
            }
            case 5: {
                this.assignWithoutCollision(item, currentMs, this.topExpiries.length, false);
                break;
            }
            case 4: {
                this.assignWithoutCollision(item, currentMs, this.bottomExpiries.length, true);
                break;
            }
        }
    }

    int resolveSpan(DanmakuRenderItem item) {
        return this.resolveSpan(item, this.trackCount(item.type));
    }

    int trackCount(int type) {
        switch (type) {
            case 1: 
            case 6: {
                return this.scrollTails.length;
            }
            case 5: {
                return this.topExpiries.length;
            }
            case 4: {
                return this.bottomExpiries.length;
            }
        }
        return Integer.MAX_VALUE;
    }

    void clear() {
        this.clearOccupancy();
        this.resetIndexes();
    }

    void clearOccupancy() {
        Arrays.fill(this.scrollTails, null);
        Arrays.fill(this.reverseTails, null);
        Arrays.fill(this.topExpiries, 0L);
        Arrays.fill(this.bottomExpiries, 0L);
    }

    void record(DanmakuRenderItem item) {
        int start = item.trackIndex;
        int end = start + item.trackSpan;
        switch (item.type) {
            case 1: {
                DanmakuTrackManager.recordLatest(this.scrollTails, item, start, end);
                break;
            }
            case 6: {
                DanmakuTrackManager.recordLatest(this.reverseTails, item, start, end);
                break;
            }
            case 5: {
                this.recordExpiry(this.topExpiries, item, start, end);
                break;
            }
            case 4: {
                this.recordExpiry(this.bottomExpiries, item, start, end);
                break;
            }
        }
    }

    private boolean assignMoving(DanmakuRenderItem item, long currentMs, boolean reverse) {
        boolean allowOverlap;
        boolean bl = allowOverlap = reverse ? this.config.allowReverseOverlap : this.config.allowScrollOverlap;
        if (allowOverlap) {
            return this.assignWithoutCollision(item, currentMs, this.scrollTails.length, false);
        }
        Object[] sameDirection = reverse ? this.reverseTails : this.scrollTails;
        DanmakuRenderItem[] oppositeDirection = reverse ? this.scrollTails : this.reverseTails;
        int span = this.resolveSpan(item, sameDirection.length);
        int i = 0;
        while (i + span <= sameDirection.length) {
            if (this.areMovingTracksAvailable((DanmakuRenderItem[])sameDirection, oppositeDirection, item, currentMs, i, span)) {
                DanmakuTrackManager.activate(item, currentMs, i, span);
                Arrays.fill(sameDirection, i, i + span, item);
                return true;
            }
            ++i;
        }
        return false;
    }

    private boolean areMovingTracksAvailable(DanmakuRenderItem[] sameDirection, DanmakuRenderItem[] oppositeDirection, DanmakuRenderItem item, long currentMs, int start, int span) {
        for (int i = start; i < start + span; ++i) {
            DanmakuRenderItem tail = sameDirection[i];
            if ((tail == null || this.canFollow(tail, item, currentMs)) && !this.isMoving(oppositeDirection[i], currentMs)) continue;
            return false;
        }
        return true;
    }

    private boolean assignFixed(DanmakuRenderItem item, long currentMs, boolean bottom) {
        long[] expiries;
        boolean allowOverlap = bottom ? this.config.allowBottomOverlap : this.config.allowTopOverlap;
        long[] lArray = expiries = bottom ? this.bottomExpiries : this.topExpiries;
        if (allowOverlap) {
            return this.assignWithoutCollision(item, currentMs, expiries.length, bottom);
        }
        int span = this.resolveSpan(item, expiries.length);
        int i = 0;
        while (i + span <= expiries.length) {
            if (DanmakuTrackManager.areFixedTracksAvailable(expiries, currentMs, i, span)) {
                DanmakuTrackManager.activate(item, currentMs, i, span);
                Arrays.fill(expiries, i, i + span, currentMs + this.config.fixedDurationMs);
                return true;
            }
            ++i;
        }
        return false;
    }

    private static boolean areFixedTracksAvailable(long[] expiries, long currentMs, int start, int span) {
        for (int i = start; i < start + span; ++i) {
            if (expiries[i] <= currentMs) continue;
            return false;
        }
        return true;
    }

    private boolean assignWithoutCollision(DanmakuRenderItem item, long currentMs, int trackCount, boolean bottom) {
        if (trackCount <= 0) {
            return false;
        }
        int span = this.resolveSpan(item, trackCount);
        int startCount = trackCount - span + 1;
        int track = this.nextTrack(item, bottom, startCount);
        DanmakuTrackManager.activate(item, currentMs, track, span);
        this.record(item);
        return true;
    }

    private int nextTrack(DanmakuRenderItem item, boolean bottom, int startCount) {
        if (item.type == 5) {
            int track = this.nextTopTrack % startCount;
            this.nextTopTrack = (track + 1) % startCount;
            return track;
        }
        if (bottom) {
            int track = this.nextBottomTrack % startCount;
            this.nextBottomTrack = (track + 1) % startCount;
            return track;
        }
        if (item.type == 6) {
            int track = this.nextReverseTrack % startCount;
            this.nextReverseTrack = (track + 1) % startCount;
            return track;
        }
        int track = this.nextScrollTrack % startCount;
        this.nextScrollTrack = (track + 1) % startCount;
        return track;
    }

    private boolean canFollow(DanmakuRenderItem previous, DanmakuRenderItem next, long currentMs) {
        float minimumGap;
        long previousElapsed;
        float previousSpeed = ((float)this.viewWidth + previous.measuredWidth) / (float)this.scrollDurationMs(previous.measuredWidth);
        float previousRight = (float)this.viewWidth + previous.measuredWidth - previousSpeed * (float)(previousElapsed = currentMs - previous.activatedTimeMs);
        if (previousRight > (float)this.viewWidth - (minimumGap = this.textSizePx * this.config.scrollGapRatio)) {
            return false;
        }
        float nextSpeed = ((float)this.viewWidth + next.measuredWidth) / (float)this.scrollDurationMs(next.measuredWidth);
        if (nextSpeed <= previousSpeed) {
            return true;
        }
        float catchUpTime = ((float)this.viewWidth - previousRight) / (nextSpeed - previousSpeed);
        float previousExitTime = previousRight / previousSpeed;
        return catchUpTime >= previousExitTime;
    }

    private boolean isMoving(@Nullable DanmakuRenderItem item, long currentMs) {
        return item != null && item.active && currentMs - item.activatedTimeMs < this.scrollDurationMs(item.measuredWidth);
    }

    private int resolveSpan(DanmakuRenderItem item, int trackCount) {
        float sizePx = item.textSizeSp > 0.0f ? this.scaledTextSize(item.textSizeSp) : this.textSizePx;
        int span = Math.max(1, (int)Math.ceil(sizePx / this.trackHeight));
        return Math.min(Math.max(1, trackCount), span);
    }

    private float scaledTextSize(float textSizeSp) {
        return this.textSizePx * textSizeSp / this.config.textSizeSp;
    }

    private long effectiveScrollDurationMs() {
        return Math.max(1L, (long)((float)this.config.durationMs / Math.max(0.01f, this.config.scrollSpeedFactor)));
    }

    /** Per-danmaku on-screen duration; see {@code DanmakuPainter.scrollDurationMs}. */
    private long scrollDurationMs(float measuredWidth) {
        long base = this.effectiveScrollDurationMs();
        return DanmakuScrollTiming.scrollDurationMs(base, this.config.scrollFixedVelocity, this.viewWidth, measuredWidth);
    }

    private void recordExpiry(long[] tracks, DanmakuRenderItem item, int start, int end) {
        long expiry = item.activatedTimeMs + this.config.fixedDurationMs;
        for (int i = start; i < end; ++i) {
            tracks[i] = Math.max(tracks[i], expiry);
        }
    }

    private void resetIndexes() {
        this.nextScrollTrack = 0;
        this.nextReverseTrack = 0;
        this.nextTopTrack = 0;
        this.nextBottomTrack = 0;
    }
}

