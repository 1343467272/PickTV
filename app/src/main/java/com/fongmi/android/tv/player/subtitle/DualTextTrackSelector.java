package com.fongmi.android.tv.player.subtitle;

import androidx.annotation.Nullable;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.Timeline;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.exoplayer.ExoPlaybackException;
import androidx.media3.exoplayer.RendererCapabilities;
import androidx.media3.exoplayer.RendererConfiguration;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.TrackGroupArray;
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector;
import androidx.media3.exoplayer.trackselection.ExoTrackSelection;
import androidx.media3.exoplayer.trackselection.FixedTrackSelection;
import androidx.media3.exoplayer.trackselection.TrackSelector;
import androidx.media3.exoplayer.trackselection.TrackSelectorResult;
import androidx.media3.exoplayer.upstream.BandwidthMeter;

import com.fongmi.android.tv.setting.SubtitleSetting;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Keeps Media3's full adaptive behaviour for video/audio by delegating to a
 * {@link DefaultTrackSelector}, then additionally assigns a second embedded
 * text track to the dedicated secondary text renderer (the last text renderer
 * built by {@link AssRenderersFactory}). Media3 only selects one text track by
 * default, so dual subtitles require this extra assignment.
 */
public final class DualTextTrackSelector extends TrackSelector {

    private static final WeakReference<DualTextTrackSelector> NONE = new WeakReference<>(null);
    private static volatile WeakReference<DualTextTrackSelector> active = NONE;
    private static volatile Format secondaryFormat;
    /** Renderers appended by AssRenderersFactory for the secondary track. */
    private static final int SECONDARY_RENDERER_COUNT = 2;

    private final DefaultTrackSelector delegate;

    public DualTextTrackSelector(DefaultTrackSelector delegate) {
        this.delegate = delegate;
        active = new WeakReference<>(this);
    }

    @Nullable
    public static DualTextTrackSelector getActive() {
        return active.get();
    }

    /** Stable identity of one embedded text track, used for explicit secondary selection. */
    public static String keyOf(@Nullable Format format) {
        if (format == null) return "";
        String id = format.id == null ? "" : format.id;
        String language = format.language == null ? "" : format.language;
        String label = format.label == null ? "" : format.label;
        return language + "|" + label + "|" + id;
    }

    /** The track currently playing as the embedded secondary subtitle, or null. */
    @Nullable
    public static Format getSecondaryFormat() {
        return secondaryFormat;
    }

    /** The Media3 selector underneath; output settings such as tunneling are applied to it. */
    public DefaultTrackSelector delegate() {
        return delegate;
    }

    /** Re-runs track selection, e.g. after the embedded-secondary setting changed. */
    public void refresh() {
        try {
            invalidate(delegate.getParameters());
        } catch (RuntimeException ignored) {
            // A stale selector must never interrupt playback.
        }
    }

    @Override
    public TrackSelectorResult selectTracks(RendererCapabilities[] rendererCapabilities, TrackGroupArray trackGroups, MediaSource.MediaPeriodId mediaPeriodId, Timeline timeline) throws ExoPlaybackException {
        TrackSelectorResult base = delegate.selectTracks(rendererCapabilities, trackGroups, mediaPeriodId, timeline);
        secondaryFormat = null;
        if (!SubtitleSetting.isEmbeddedSecondaryEnabled()) return base;
        // An explicitly loaded secondary file owns the secondary overlay; do not
        // also promote an embedded track (that would stack three subtitle layers).
        if (SubtitleSetting.isSecondaryEnabled() && !SubtitleSetting.getSecondaryTrackId().isEmpty()) return base;
        int secondary = -1;
        TrackGroup group = null;
        for (int index : secondaryRenderers(rendererCapabilities, base)) {
            TrackGroup candidate = chooseSecondaryGroup(rendererCapabilities, trackGroups, base, index);
            if (candidate != null) {
                secondary = index;
                group = candidate;
                break;
            }
        }
        if (secondary < 0 || group == null) return base;
        secondaryFormat = group.getFormat(0);
        RendererConfiguration[] configurations = base.rendererConfigurations.clone();
        ExoTrackSelection[] selections = base.selections.clone();
        configurations[secondary] = RendererConfiguration.DEFAULT;
        selections[secondary] = new FixedTrackSelection(group, 0);
        // MUST keep base.tracks: the 3-arg constructor would publish an EMPTY Tracks,
        // which makes Player.getCurrentTracks() (and the subtitle list / summary) blank.
        return new TrackSelectorResult(configurations, selections, base.tracks, base.info);
    }

    /**
     * Idle text renderers that could take the secondary track. The dedicated libass
     * secondary renderer is tried first in the default (libass) mode; the Media3
     * text renderer is tried first when the user prefers Media3 rendering.
     */
    private int[] secondaryRenderers(RendererCapabilities[] rendererCapabilities, TrackSelectorResult base) {
        List<Integer> text = new ArrayList<>();
        for (int i = 0; i < rendererCapabilities.length; i++) {
            if (rendererCapabilities[i].getTrackType() == C.TRACK_TYPE_TEXT) text.add(i);
        }
        // AssRenderersFactory appends exactly two dedicated secondary renderers
        // (libass first, Media3 fallback second); everything before them belongs to
        // the primary track.
        int from = Math.max(0, text.size() - SECONDARY_RENDERER_COUNT);
        List<Integer> candidates = new ArrayList<>();
        for (int i = from; i < text.size(); i++) {
            int index = text.get(i);
            if (index < base.selections.length && base.selections[index] != null) continue;
            candidates.add(index);
        }
        if (SubtitleSetting.isMedia3RendererEnabled()) Collections.reverse(candidates);
        int[] result = new int[candidates.size()];
        for (int i = 0; i < result.length; i++) result[i] = candidates.get(i);
        return result;
    }

    @Nullable
    private TrackGroup chooseSecondaryGroup(RendererCapabilities[] rendererCapabilities, TrackGroupArray trackGroups, TrackSelectorResult base, int secondary) throws ExoPlaybackException {
        String primaryLanguage = findPrimaryLanguage(base);
        String explicit = SubtitleSetting.getEmbeddedSecondaryKey();
        TrackGroup best = null;
        int bestScore = Integer.MIN_VALUE;
        for (int i = 0; i < trackGroups.length; i++) {
            TrackGroup group = trackGroups.get(i);
            if (group.length == 0 || isAlreadySelected(base, group)) continue;
            Format format = group.getFormat(0);
            if (!isTextSubtitle(format.sampleMimeType)) continue;
            int support = rendererCapabilities[secondary].supportsFormat(format);
            if (RendererCapabilities.getFormatSupport(support) != C.FORMAT_HANDLED) continue;
            if (!explicit.isEmpty() && explicit.equals(keyOf(format))) return group;
            int score = scoreOf(format, primaryLanguage);
            if (score > bestScore) {
                bestScore = score;
                best = group;
            }
        }
        return best;
    }

    private boolean isAlreadySelected(TrackSelectorResult base, TrackGroup group) {
        for (ExoTrackSelection selection : base.selections) {
            if (selection != null && selection.getTrackGroup() == group) return true;
        }
        return false;
    }

    @Nullable
    private String findPrimaryLanguage(TrackSelectorResult base) {
        for (ExoTrackSelection selection : base.selections) {
            if (selection == null) continue;
            Format format = selection.getSelectedFormat();
            if (format != null && isTextSubtitle(format.sampleMimeType)) return format.language;
        }
        return null;
    }

    static int scoreOf(Format format, @Nullable String primaryLanguage) {
        return scoreOf(format.language, format.selectionFlags, format.sampleMimeType, primaryLanguage);
    }

    static int scoreOf(@Nullable String language, int selectionFlags, @Nullable String mimeType, @Nullable String primaryLanguage) {
        int score = 0;
        String value = language == null ? "" : language;
        if (!value.isEmpty() && !value.equalsIgnoreCase(primaryLanguage == null ? "" : primaryLanguage)) score += 4;
        if ((selectionFlags & C.SELECTION_FLAG_FORCED) == 0) score += 2;
        if (MimeTypes.TEXT_SSA.equals(mimeType)) score += 1;
        return score;
    }

    static boolean isTextSubtitle(@Nullable String mimeType) {
        if (mimeType == null) return false;
        if (MimeTypes.APPLICATION_PGS.equals(mimeType) || MimeTypes.APPLICATION_VOBSUB.equals(mimeType) || MimeTypes.APPLICATION_DVBSUBS.equals(mimeType)) return false;
        return MimeTypes.isText(mimeType) || "text/x-ass".equals(mimeType) || "text/x-ssa".equals(mimeType);
    }

    @Override
    public void init(InvalidationListener listener, BandwidthMeter bandwidthMeter) {
        super.init(listener, bandwidthMeter);
        delegate.init(listener, bandwidthMeter);
    }

    @Override
    public void release() {
        if (active.get() == this) active = NONE;
        delegate.release();
        super.release();
    }

    @Override
    public void onSelectionActivated(Object info) {
        delegate.onSelectionActivated(info);
    }

    @Override
    public void onParametersActivated(TrackSelectionParameters parameters) {
        delegate.onParametersActivated(parameters);
    }

    @Override
    public void setParameters(TrackSelectionParameters parameters) {
        delegate.setParameters(parameters);
    }

    @Override
    public TrackSelectionParameters getParameters() {
        return delegate.getParameters();
    }

    @Override
    public boolean isSetParametersSupported() {
        return delegate.isSetParametersSupported();
    }

    @Override
    public void setAudioAttributes(AudioAttributes audioAttributes) {
        delegate.setAudioAttributes(audioAttributes);
    }

    @Override
    public RendererCapabilities.Listener getRendererCapabilitiesListener() {
        return delegate.getRendererCapabilitiesListener();
    }
}
