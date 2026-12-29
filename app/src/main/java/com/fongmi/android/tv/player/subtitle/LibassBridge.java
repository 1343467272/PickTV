package com.fongmi.android.tv.player.subtitle;

import androidx.annotation.Nullable;

/** Optional libass JNI bridge. The player falls back to Media3 when unavailable. */
public final class LibassBridge implements AutoCloseable {
    private long handle;

    /** True when the native library and its backend are available. */
    public static boolean isAvailable() {
        return nativeAvailable;
    }

    private static volatile boolean nativeAvailable;

    static {
        try { System.loadLibrary("picktv_ass"); nativeAvailable = nativeHasLibass(); }
        catch (UnsatisfiedLinkError ignored) { nativeAvailable = false; }
    }

    private LibassBridge(long handle) { this.handle = handle; }

    @Nullable
    public static LibassBridge create(int width, int height, String fontDirectories) {
        if (!nativeAvailable || !AssSubtitleSupport.isValidDimensions(width, height)) return null;
        try {
            long handle = nativeCreate(width, height, fontDirectories == null ? "" : fontDirectories);
            return handle == 0 ? null : new LibassBridge(handle);
        } catch (UnsatisfiedLinkError | RuntimeException ignored) {
            return null;
        }
    }

    public synchronized boolean setScript(byte[] assBytes) {
        return setSubtitleTrack("default", assBytes);
    }

    public synchronized boolean setSubtitleTrack(String trackId, byte[] assBytes) {
        if (handle == 0 || !AssSubtitleSupport.isValidPayload(assBytes, false) ||
                !AssSubtitleSupport.isValidTrackId(trackId)) return false;
        try { return nativeSetSubtitleTrack(handle, trackId, assBytes); }
        catch (UnsatisfiedLinkError | RuntimeException ignored) { return false; }
    }

    public synchronized boolean appendSample(long timeUs, long durationUs, byte[] sample) {
        if (handle == 0 || sample == null || sample.length == 0 ||
                sample.length > AssSubtitleSupport.MAX_SAMPLE_BYTES) return false;
        try {
            return nativeAppendSample(handle, Math.max(0, timeUs), Math.max(0, durationUs), sample);
        } catch (UnsatisfiedLinkError | RuntimeException ignored) { return false; }
    }

    public synchronized boolean setFontAttachment(String name, byte[] bytes) {
        if (handle == 0 || !AssSubtitleSupport.isValidTrackId(name) ||
                !AssSubtitleSupport.isValidPayload(bytes, false)) return false;
        try { return nativeSetFontAttachment(handle, name, bytes); }
        catch (UnsatisfiedLinkError | RuntimeException ignored) { return false; }
    }

    /** libass renderInto status: the frame is unchanged, so nothing has to be repainted. */
    public static final int RENDER_UNCHANGED = 0;
    /** libass renderInto status: the dirty rectangle describes freshly composed pixels. */
    public static final int RENDER_UPDATED = 1;
    /** libass renderInto status: the pass only erased pixels, no image was produced. */
    public static final int RENDER_CLEARED = 2;
    /** libass renderInto status: the overlay can not be rendered and must be cleared. */
    public static final int RENDER_FAILED = -1;

    /**
     * Composes one libass frame into {@code pixels} and reports the rectangle that
     * has to be pushed into the overlay bitmap and invalidated. Frames that libass
     * reports as identical to the previous one return
     * {@link #RENDER_UNCHANGED} without touching any pixel, so a static subtitle
     * costs one guarded JNI call per frame instead of a full screen copy.
     *
     * @param pixels scratch ARGB pixels; must hold at least the returned dirty
     *               rectangle ({@code (right - left) * (bottom - top)} elements)
     * @param bounds receives {@code left, top, right, bottom}; must hold 4 elements
     * @param force  true when the overlay bitmap was just created and every pixel
     *               has to be composed again
     */
    public synchronized int renderInto(long timeUs, int width, int height, int[] pixels, int[] bounds, boolean force) {
        if (handle == 0 || pixels == null || bounds == null || bounds.length < 4 ||
                !AssSubtitleSupport.isValidDimensions(width, height)) return RENDER_FAILED;
        try { return nativeRenderInto(handle, Math.max(0, timeUs), width, height, pixels, bounds, force); }
        catch (UnsatisfiedLinkError | RuntimeException ignored) { return RENDER_FAILED; }
    }

    public synchronized boolean setStyle(float scale, float bottomFraction) {
        if (handle == 0 || !Float.isFinite(scale) || !Float.isFinite(bottomFraction) ||
                scale < 0.25f || scale > 4f || bottomFraction < 0f || bottomFraction > 1f) {
            return false;
        }
        try { return nativeSetStyle(handle, scale, bottomFraction); }
        catch (UnsatisfiedLinkError | RuntimeException ignored) { return false; }
    }

    /**
     * Appends one converted text event (Matroska-style ASS chunk). libass takes the
     * event end time as its {@code duration} argument, so both times are passed.
     */
    public synchronized boolean appendTextEvent(long startUs, long endUs, byte[] chunk) {
        if (handle == 0 || chunk == null || chunk.length == 0 ||
                chunk.length > AssSubtitleSupport.MAX_SAMPLE_BYTES) return false;
        try { return nativeAppendTextEvent(handle, Math.max(0, startUs), Math.max(0, endUs), chunk); }
        catch (UnsatisfiedLinkError | RuntimeException ignored) { return false; }
    }

    /** Re-scans the font directory so newly imported fonts become usable. */
    public synchronized boolean reloadFonts(String fontDirectories) {
        if (handle == 0) return false;
        String directories = fontDirectories == null ? "" : fontDirectories;
        try { return nativeReloadFonts(handle, directories); }
        catch (UnsatisfiedLinkError | RuntimeException ignored) { return false; }
    }

    public synchronized void reset() {
        if (handle == 0) return;
        try { nativeReset(handle); }
        catch (UnsatisfiedLinkError | RuntimeException ignored) { }
    }

    public synchronized void flushEvents() {
        if (handle == 0) return;
        try { nativeFlushEvents(handle); }
        catch (UnsatisfiedLinkError | RuntimeException ignored) { }
    }

    @Override public synchronized void close() {
        if (handle == 0) return;
        try { nativeRelease(handle); }
        catch (UnsatisfiedLinkError | RuntimeException ignored) { }
        finally { handle = 0; }
    }

    private static native long nativeCreate(int width, int height, String fontDirectories);
    private static native boolean nativeHasLibass();
    private static native boolean nativeSetScript(long handle, byte[] assBytes);
    private static native boolean nativeSetSubtitleTrack(long handle, String trackId, byte[] assBytes);
    private static native boolean nativeAppendSample(long handle, long timeUs, long durationUs, byte[] sample);
    private static native boolean nativeSetFontAttachment(long handle, String name, byte[] bytes);
    private static native int nativeRenderInto(long handle, long timeUs, int width, int height, int[] pixels, int[] bounds, boolean force);
    private static native boolean nativeSetStyle(long handle, float scale, float bottomFraction);
    private static native boolean nativeReloadFonts(long handle, String fontDirectories);
    private static native boolean nativeAppendTextEvent(long handle, long startUs, long endUs, byte[] chunk);
    private static native void nativeReset(long handle);
    private static native void nativeFlushEvents(long handle);
    private static native void nativeRelease(long handle);
}
