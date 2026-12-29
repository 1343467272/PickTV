package com.fongmi.android.tv.setting;

/**
 * Pure rules that turn a show's 片头/片尾 marks into the main-content window the Android preload
 * and pre-cache work on.
 *
 * <p>{@code opening} is where the intro ends — the position playback resumes from when it is set.
 * {@code ending} is the length of the outro (playback jumps to the next episode once it is
 * {@code ending} from the end). The part a viewer actually watches is therefore
 * {@code [opening, duration - ending]}. When a mark is unset ({@code <= 0}) or inconsistent the
 * full episode is used, so a bad mark can never postpone the trigger or shrink the cache to
 * nothing.</p>
 */
public final class PreloadPolicy {

    private PreloadPolicy() {
    }

    /** Where the main content starts; {@code 0} when there is no usable intro mark. */
    public static long contentStart(long duration, long opening) {
        if (duration <= 0 || opening <= 0 || opening >= duration) return 0;
        return opening;
    }

    /** Length of the main content; the full episode when the marks are unusable. */
    public static long contentDuration(long duration, long opening, long ending) {
        if (duration <= 0) return duration;
        long start = contentStart(duration, opening);
        long outro = ending > 0 ? Math.min(ending, duration - start) : 0;
        long content = duration - start - outro;
        return content > 0 ? content : duration;
    }

    /** Whether the marks actually carve a smaller window out of the full episode. */
    public static boolean hasContentWindow(long duration, long opening, long ending) {
        return duration > 0 && (opening > 0 || ending > 0) && contentDuration(duration, opening, ending) < duration;
    }

    /** Playback position at which {@code percent}% of the main content has been watched. */
    public static long triggerPosition(long duration, long opening, long ending, int percent) {
        if (duration <= 0) return 0;
        long start = contentStart(duration, opening);
        long content = contentDuration(duration, opening, ending);
        // Overlapping marks leave no content; fall back to the whole timeline instead of a trigger
        // that sits past the end.
        if (start > 0 && content >= duration) start = 0;
        return Math.min(start + content * percent / 100, duration);
    }

    /** Whether playback has reached the point where {@code percent}% of the main content is seen. */
    public static boolean triggerReached(long position, long duration, long opening, long ending, int percent) {
        return duration > 0 && position >= triggerPosition(duration, opening, ending, percent);
    }

    /** Start of the window to pre-cache, measured from the beginning of the stream. */
    public static long precacheStart(long duration, long opening) {
        return contentStart(duration, opening);
    }

    /** Length of the window to pre-cache so {@code percent}% of the main content is covered. */
    public static long precacheSpan(long duration, long opening, long ending, int percent) {
        return contentDuration(duration, opening, ending) * percent / 100;
    }
}
