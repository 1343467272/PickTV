package com.fongmi.android.tv.player.engine;

/**
 * Bounded retry policy for streams whose real container differs from what the URL/extension
 * suggests — an HLS manifest served from a {@code .mp4} or extension-less URL, or the opposite.
 *
 * <p>A parse error suggests the container type to try next; this policy decides whether that
 * suggestion is worth another attempt. It only allows a retry while it actually changes the
 * container, and never more than {@link #MAX_ATTEMPTS} times, so a permanently broken stream (or a
 * pair of container guesses that keep failing) ends up as a real error instead of restarting
 * playback forever.</p>
 *
 * <p>Pure logic on purpose: no player or Android dependency, so it is covered by JVM unit tests.</p>
 */
public final class FormatRetryPolicy {

    public static final int MAX_ATTEMPTS = 2;

    private int attempts;

    /** Forgets previous attempts; call whenever a new media item starts. */
    public void reset() {
        attempts = 0;
    }

    public int attempts() {
        return attempts;
    }

    /**
     * @param currentFormat   format the failed attempt was using, may be {@code null}
     * @param suggestedFormat format the error suggests, may be {@code null}
     * @return the container format to retry with, or {@code null} when the stream should be
     * reported as a real error
     */
    public String next(String currentFormat, String suggestedFormat) {
        if (suggestedFormat == null || suggestedFormat.isEmpty()) return null;
        if (suggestedFormat.equals(currentFormat)) return null;
        if (attempts >= MAX_ATTEMPTS) return null;
        attempts++;
        return suggestedFormat;
    }
}
