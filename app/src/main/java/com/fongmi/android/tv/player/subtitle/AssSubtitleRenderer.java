package com.fongmi.android.tv.player.subtitle;

import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.exoplayer.BaseRenderer;
import androidx.media3.exoplayer.ExoPlaybackException;
import androidx.media3.exoplayer.FormatHolder;

import com.fongmi.android.tv.setting.SubtitleSetting;

import java.nio.ByteBuffer;
import java.io.ByteArrayOutputStream;
import java.lang.ref.WeakReference;
import java.util.List;

/**
 * Optional raw ASS/SSA sample renderer. It is deliberately inert until a
 * configured AssSubtitleSession is supplied by the host view layer; all other
 * text formats remain owned by Media3's normal text renderer.
 */
public final class AssSubtitleRenderer extends BaseRenderer {
    private static final int MAX_SAMPLES = 512;
    private static final int MAX_SAMPLE_BYTES = AssSubtitleSupport.MAX_SAMPLE_BYTES;
    private static final String TEXT_TRACK_ID = "libass-text";
    // The factory is created before the Activity's subtitle view is wired.
    // Keep only a weak fallback reference so a destroyed Activity/session is
    // never retained by Media3's renderer factory.
    private static volatile WeakReference<AssSubtitleSession> defaultSession =
            new WeakReference<>(null);
    private static volatile WeakReference<AssSubtitleSession> secondarySession =
            new WeakReference<>(null);
    private static volatile boolean externalPrimaryOwner;
    private static volatile boolean externalSecondaryOwner;
    private final AssSubtitleSession session;
    private final Target target;
    private final FormatHolder formatHolder = new FormatHolder();
    private final DecoderInputBuffer inputBuffer = new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DIRECT);
    private boolean scriptLoaded;
    private boolean inputEnded;
    private boolean textTrack;
    private long lastSampleUs;
    private int sampleCount;
    private int textReadOrder;
    private byte[] initializationScript;

    /** Which overlay this renderer drives. */
    public enum Target {
        PRIMARY, SECONDARY
    }

    public AssSubtitleRenderer(@Nullable AssSubtitleSession session) {
        super(C.TRACK_TYPE_TEXT);
        this.session = session;
        this.target = Target.PRIMARY;
    }

    public AssSubtitleRenderer(Target target) {
        super(C.TRACK_TYPE_TEXT);
        this.session = null;
        this.target = target;
    }

    public static void setDefaultSession(@Nullable AssSubtitleSession value) {
        defaultSession = new WeakReference<>(value);
    }

    public static void setSecondarySession(@Nullable AssSubtitleSession value) {
        secondarySession = new WeakReference<>(value);
    }

    /**
     * Marks whether an externally loaded file currently owns one of the overlays.
     * The embedded renderer and the direct file feed share a single session per
     * overlay, and libass drops every parsed event on a flush. Without this the
     * teardown of the embedded renderer (for example when the text track type is
     * disabled right after a file is applied) would wipe the external script and
     * the subtitle would vanish even though it applied successfully.
     */
    public static void setExternalOwner(Target target, boolean value) {
        if (target == Target.SECONDARY) externalSecondaryOwner = value;
        else externalPrimaryOwner = value;
    }

    private boolean externallyOwned() {
        return target == Target.SECONDARY ? externalSecondaryOwner : externalPrimaryOwner;
    }

    private AssSubtitleSession activeSession() {
        if (target == Target.SECONDARY) {
            WeakReference<AssSubtitleSession> reference = secondarySession;
            return reference == null ? null : reference.get();
        }
        if (session != null) return session;
        WeakReference<AssSubtitleSession> reference = defaultSession;
        return reference == null ? null : reference.get();
    }

    public static boolean supportsMimeType(@Nullable String mimeType) {
        return MimeTypes.TEXT_SSA.equals(mimeType) || "text/x-ass".equals(mimeType);
    }

    @Override
    public int supportsFormat(Format format) {
        // ASS/SSA plus the text formats we convert to ASS (SubRip/WebVTT).
        if (format == null || !SubtitleConverter.canConvert(format.sampleMimeType)) return C.FORMAT_UNSUPPORTED_TYPE;
        // With the Media3 preference enabled every text track goes back to Media3.
        if (SubtitleSetting.isMedia3RendererEnabled()) return C.FORMAT_UNSUPPORTED_TYPE;
        // An external file owns this overlay: the embedded renderer must not take
        // the track and start rewriting the session the direct feed is using.
        if (externallyOwned()) return C.FORMAT_UNSUPPORTED_TYPE;
        // An explicitly loaded secondary file owns the secondary overlay.
        if (target == Target.SECONDARY && SubtitleSetting.isSecondaryEnabled() && !SubtitleSetting.getSecondaryTrackId().isEmpty()) return C.FORMAT_UNSUPPORTED_TYPE;
        AssSubtitleSession active = activeSession();
        return active != null && active.isAvailable() ? C.FORMAT_HANDLED : C.FORMAT_UNSUPPORTED_TYPE;
    }

    @Override
    public String getName() {
        return target == Target.SECONDARY ? "PickTVLibassSecondaryRenderer" : "PickTVLibassRenderer";
    }

    @Override
    protected void onStreamChanged(Format[] formats, long startPositionUs, long offsetUs,
                                   androidx.media3.exoplayer.source.MediaSource.MediaPeriodId mediaPeriodId) {
        scriptLoaded = false;
        inputEnded = false;
        initializationScript = null;
        lastSampleUs = startPositionUs;
        sampleCount = 0;
        textReadOrder = 0;
        AssSubtitleSession active = activeSession();
        // A session owned by an external file must keep that script untouched.
        if (active == null || externallyOwned()) {
            textTrack = false;
            return;
        }
        active.reset();
        textTrack = isTextTrack(formats);
        if (textTrack) {
            // Text subtitles are converted cue by cue into a style-only ASS track.
            scriptLoaded = active.setTrack(TEXT_TRACK_ID, SubtitleConverter.assHeader(SubtitleSetting.assStyle()));
            return;
        }
        if (active != null && formats != null) {
            for (Format format : formats) {
                if (format == null || !supportsMimeType(format.sampleMimeType) ||
                        format.initializationData == null) continue;
                byte[] initialization = combineInitializationData(format.initializationData);
                if (initialization == null) continue;
                if (active.setTrack("media3", initialization)) {
                    scriptLoaded = true;
                    initializationScript = initialization;
                }
                if (scriptLoaded) break;
            }
        }
    }

    @Override
    protected void onEnabled(boolean joining, boolean mayRenderStartOfStream) {
        scriptLoaded = false;
        inputEnded = false;
        initializationScript = null;
        sampleCount = 0;
    }

    @Override
    protected void onPositionReset(long positionUs, boolean joining, boolean
                                   mayRenderStartOfStream) {
        lastSampleUs = positionUs;
        inputEnded = false;
        sampleCount = 0;
        scriptLoaded = false;
        textReadOrder = 0;
        AssSubtitleSession active = activeSession();
        // Flushing here would erase the script an external file just loaded.
        if (active == null || externallyOwned()) return;
        active.clearEvents();
        if (textTrack) {
            // The converted text track keeps its styles across a flush.
            scriptLoaded = true;
        } else if (initializationScript != null) {
            scriptLoaded = active.setTrack("media3", initializationScript);
        }
    }

    @Override
    protected void onDisabled() {
        scriptLoaded = false;
        inputEnded = false;
        initializationScript = null;
        sampleCount = 0;
        AssSubtitleSession active = activeSession();
        if (active != null && !externallyOwned()) active.reset();
    }

    @Override
    protected void onReset() {
        scriptLoaded = false;
        inputEnded = false;
        initializationScript = null;
        sampleCount = 0;
        lastSampleUs = 0;
        AssSubtitleSession active = activeSession();
        if (active != null && !externallyOwned()) active.reset();
    }

    @Override
    public boolean isEnded() {
        return inputEnded;
    }

    @Override
    public boolean isReady() {
        AssSubtitleSession active = activeSession();
        return inputEnded || active != null && active.isAvailable();
    }

    @Override
    public void render(long positionUs, long elapsedRealtimeUs) throws ExoPlaybackException {
        // The direct file feed drives this overlay itself.
        if (externallyOwned()) return;
        AssSubtitleSession active = activeSession();
        if (active == null || !active.isAvailable()) return;
        while (!inputEnded) {
            inputBuffer.clear();
            int result = readSource(formatHolder, inputBuffer, 0);
            if (result == C.RESULT_NOTHING_READ) break;
            if (result == C.RESULT_FORMAT_READ) continue;
            if (result == C.RESULT_BUFFER_READ) {
                if (inputBuffer.isEndOfStream()) {
                    inputEnded = true;
                    break;
                }
                ByteBuffer data = inputBuffer.data;
                if (data == null) continue;
                byte[] bytes = new byte[data.remaining()];
                data.get(bytes);
                long durationUs = inputBuffer.timeUs > lastSampleUs
                        ? inputBuffer.timeUs - lastSampleUs : 5_000_000L;
                // Keep malformed/very long gaps bounded; a zero duration
                // makes a standalone ASS event disappear immediately.
                durationUs = Math.max(1_000_000L, Math.min(durationUs, 30_000_000L));
                if (textTrack) {
                    if (!scriptLoaded) {
                        scriptLoaded = active.setTrack(TEXT_TRACK_ID, SubtitleConverter.assHeader(SubtitleSetting.assStyle()));
                    }
                    if (scriptLoaded) appendText(inputBuffer.timeUs, durationUs, bytes);
                } else if (!scriptLoaded) {
                    if (bytes.length <= 16 * 1024 * 1024) {
                        scriptLoaded = active.setTrack("media3", bytes);
                        if (scriptLoaded) initializationScript = bytes.clone();
                    }
                } else {
                    if (sampleCount >= MAX_SAMPLES || bytes.length > MAX_SAMPLE_BYTES) {
                        lastSampleUs = inputBuffer.timeUs;
                        continue;
                    }
                    active.appendSample(inputBuffer.timeUs, durationUs, bytes);
                    sampleCount++;
                }
                lastSampleUs = inputBuffer.timeUs;
            }
        }
        // The player position is authoritative. Using lastSampleUs here
        // breaks seeks backwards by pinning libass to the newest sample read.
        active.render(positionUs);
    }

    private static boolean isTextTrack(@Nullable Format[] formats) {
        if (formats == null) return false;
        for (Format format : formats) {
            if (format != null && SubtitleConverter.isConvertibleText(format.sampleMimeType)) return true;
        }
        return false;
    }

    /**
     * Converts one SubRip/WebVTT sample into ASS events. A sample either carries a
     * complete script (sideloaded file / HLS segment) or a single cue whose timing
     * comes from the sample itself (Matroska style payloads).
     */
    private void appendText(long timeUs, long durationUs, byte[] bytes) {
        AssSubtitleSession active = activeSession();
        if (active == null) return;
        List<SubtitleConverter.Cue> cues = SubtitleConverter.parseCues(bytes);
        if (cues != null) {
            for (SubtitleConverter.Cue cue : cues) appendTextCue(active, cue.start() * 1000L, cue.end() * 1000L, cue.text());
            return;
        }
        String text = SubtitleConverter.decode(bytes).trim();
        if (!text.isEmpty()) appendTextCue(active, timeUs, timeUs + durationUs, text);
    }

    private void appendTextCue(AssSubtitleSession active, long startUs, long endUs, String text) {
        if (text == null || text.isEmpty()) return;
        // A stable, unique ReadOrder lets libass drop duplicated events after seeks.
        int readOrder = ++textReadOrder;
        active.appendTextEvent(startUs, endUs, SubtitleConverter.dialogueChunk(readOrder, text));
    }

    static byte[] combineInitializationData(@Nullable List<byte[]> parts) {
        if (parts == null || parts.isEmpty()) return null;
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            if (part == null || part.length == 0) continue;
            boolean separator = output.size() > 0 && output.toByteArray()[output.size() - 1] != '\n'
                    && part[0] != '\n';
            long nextSize = (long) output.size() + part.length + (separator ? 1 : 0);
            if (nextSize > AssSubtitleSupport.MAX_SCRIPT_BYTES) return null;
            if (separator) output.write('\n');
            output.write(part, 0, part.length);
        }
        return output.size() == 0 ? null : output.toByteArray();
    }
}
