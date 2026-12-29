package com.fongmi.android.tv.player.subtitle;

import android.content.Context;
import android.os.Looper;

import androidx.media3.exoplayer.Renderer;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider;
import androidx.media3.exoplayer.audio.DefaultAudioSink;
import androidx.media3.exoplayer.text.TextOutput;
import androidx.media3.exoplayer.text.TextRenderer;

import com.fongmi.android.tv.setting.DecodeSetting;

import java.util.ArrayList;

import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.NextRenderersFactory;

/** Adds the optional ASS renderer ahead of Media3's normal text renderer. */
public final class AssRenderersFactory extends NextRenderersFactory {
    private final AssSubtitleSession session;

    public AssRenderersFactory(Context context, AssSubtitleSession session) {
        super(context);
        this.session = session;
    }

    @Override
    protected void buildTextRenderers(Context context, TextOutput output, Looper looper,
                                      int extensionRendererMode, ArrayList<Renderer> out) {
        // Keep this renderer in the chain even before a view/session is wired.
        // It reports FORMAT_UNSUPPORTED_TYPE in that state, preserving the
        // stock Media3 text renderer as the fallback path.
        out.add(new AssSubtitleRenderer(session));
        super.buildTextRenderers(context, output, looper, extensionRendererMode, out);
        // Renderers for the second (secondary) embedded text track: the libass one is
        // used by default so the embedded secondary gets the same styling and the
        // independent delay as a secondary file; the Media3 one covers the
        // "use Media3 renderer" preference. DualTextTrackSelector picks one.
        out.add(new AssSubtitleRenderer(AssSubtitleRenderer.Target.SECONDARY));
        out.add(new TextRenderer(SecondaryTextOutput.get(), looper));
    }

    public AssRenderersFactory setDecoderFallback(boolean enabled) {
        setEnableDecoderFallback(enabled);
        return this;
    }

    public AssRenderersFactory setExtensionsMode(int mode) {
        setExtensionRendererMode(mode);
        return this;
    }

    /**
     * Chainable wrapper around media3's experimental MediaCodec video prewarming: while a next
     * episode is preloaded, the codec is configured ahead of the switch.
     */
    public AssRenderersFactory setDecoderPrewarming(boolean enabled) {
        experimentalSetEnableMediaCodecVideoRendererPrewarming(enabled);
        return this;
    }

    /**
     * Chainable wrapper around {@code DefaultRenderersFactory.setDolbyVisionOutputPolicy(int)}.
     * The parent method is final and returns the parent type, so the chain keeps its own name.
     */
    public AssRenderersFactory setDolbyVisionPolicy(int mode) {
        setDolbyVisionOutputPolicy(mode);
        return this;
    }

    /**
     * Stock Media3 sink plus the audio passthrough switch: when the user turns passthrough off the
     * sink is pinned to the plain AudioTrack output provider instead of letting encoded audio go
     * out untouched (offload / HDMI passthrough).
     */
    @Override
    protected AudioSink buildAudioSink(Context context, boolean enableFloatOutput, boolean enableAudioOutputPlaybackParams) {
        DefaultAudioSink.Builder builder = new DefaultAudioSink.Builder(context).setEnableFloatOutput(enableFloatOutput).setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams);
        if (!DecodeSetting.isAudioPassThrough()) builder.setAudioOutputProvider(new AudioTrackAudioOutputProvider.Builder(context).build());
        return builder.build();
    }
}
