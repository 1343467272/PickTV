package com.fongmi.android.tv.player.subtitle;

/**
 * Owns one libass track and its bitmap view. A player should create one
 * session for the primary track and another for the optional secondary track.
 * All native failures are converted to false/null so Media3 can remain the
 * fallback renderer.
 */
public final class AssSubtitleSession implements AutoCloseable {
    private final AssSubtitleView view;
    private LibassBridge bridge;
    private String trackId = "default";
    private String fontDirectories = "";
    private String pendingTrackId;
    private byte[] pendingScript;
    private int width;
    private int height;

    public AssSubtitleSession(AssSubtitleView view) {
        this.view = view;
    }

    public synchronized boolean isAvailable() {
        // A renderer must not claim an ASS track until this particular
        // session owns a live native handle.  The library can be present
        // while allocation/configuration fails; reporting availability in
        // that state would suppress Media3's normal text fallback.
        return bridge != null && LibassBridge.isAvailable();
    }

    public synchronized boolean configure(int width, int height, String fontDirectories) {
        if (!AssSubtitleSupport.isValidDimensions(width, height)) return false;
        String directories = fontDirectories == null ? "" : fontDirectories;
        if (bridge != null && this.fontDirectories.equals(directories)) {
            this.width = width;
            this.height = height;
            view.setBridge(bridge);
            if (pendingScript != null) {
                if (!bridge.setSubtitleTrack(pendingTrackId, pendingScript)) {
                    closeBridge();
                    return false;
                }
                trackId = pendingTrackId;
                pendingTrackId = null;
                pendingScript = null;
            }
            // LibassBridge.nativeRenderInto updates frame/storage size lazily
            // while retaining the loaded track and glyph/font caches.
            // Repaint at the current clock, but report the configuration itself:
            // an overlay that is still disabled (the secondary one is disabled
            // until a secondary subtitle is loaded) or has no size yet must not
            // look like a configuration failure, or loading that subtitle would
            // abort and report "can not load".
            view.render(0);
            return true;
        }
        closeBridge();
        bridge = LibassBridge.create(width, height, directories);
        if (bridge == null) return false;
        this.width = width;
        this.height = height;
        this.fontDirectories = directories;
        view.setBridge(bridge);
        if (pendingScript != null) {
            if (!bridge.setSubtitleTrack(pendingTrackId, pendingScript)) {
                closeBridge();
                return false;
            }
            trackId = pendingTrackId;
            pendingTrackId = null;
            pendingScript = null;
        }
        return true;
    }

    public synchronized boolean setTrack(String trackId, byte[] assBytes) {
        this.trackId = trackId == null || trackId.isEmpty() ? "default" : trackId;
        if (bridge == null) {
            if (!LibassBridge.isAvailable() || assBytes == null || assBytes.length == 0 ||
                    assBytes.length > 16 * 1024 * 1024) return false;
            pendingTrackId = this.trackId;
            pendingScript = assBytes.clone();
            return true;
        }
        return bridge.setSubtitleTrack(this.trackId, assBytes);
    }

    public synchronized boolean appendSample(long timeUs, long durationUs, byte[] sample) {
        return bridge != null && bridge.appendSample(timeUs, durationUs, sample);
    }

    /** Appends one converted text event (see {@link LibassBridge#appendTextEvent}). */
    public synchronized boolean appendTextEvent(long startUs, long endUs, byte[] chunk) {
        return bridge != null && bridge.appendTextEvent(startUs, endUs, chunk);
    }

    public synchronized boolean setFontAttachment(String name, byte[] bytes) {
        return bridge != null && bridge.setFontAttachment(name, bytes);
    }

    /** Applies a font directory change without rebuilding the parsed track. */
    public synchronized boolean reloadFonts(String fontDirectories) {
        String directories = fontDirectories == null ? "" : fontDirectories;
        this.fontDirectories = directories;
        boolean reloaded = bridge != null && bridge.reloadFonts(directories);
        view.render(0);
        return reloaded;
    }

    public synchronized boolean render(long timeUs) {
        return bridge != null && view.render(timeUs);
    }

    public synchronized void reset() {
        if (bridge != null) bridge.reset();
        pendingTrackId = null;
        pendingScript = null;
        view.render(0);
    }

    /** Clears timed events while retaining the parsed ASS styles and caches. */
    public synchronized void clearEvents() {
        if (bridge != null) bridge.flushEvents();
        view.render(0);
    }

    public synchronized int getWidth() { return width; }
    public synchronized int getHeight() { return height; }
    public synchronized String getTrackId() { return trackId; }

    private synchronized void closeBridge() {
        if (bridge != null) {
            view.setBridge(null);
            bridge.close();
            bridge = null;
        }
        pendingTrackId = null;
        pendingScript = null;
    }

    @Override public synchronized void close() {
        closeBridge();
    }
}
