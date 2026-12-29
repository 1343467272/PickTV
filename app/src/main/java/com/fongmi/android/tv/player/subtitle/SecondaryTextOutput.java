package com.fongmi.android.tv.player.subtitle;

import androidx.annotation.Nullable;
import androidx.media3.common.text.CueGroup;
import androidx.media3.exoplayer.text.TextOutput;
import androidx.media3.ui.SubtitleView;

import java.lang.ref.WeakReference;

/**
 * Cue sink for the dedicated secondary text renderer. The view is owned by the
 * player activity and only borrowed here, so playback never retains a
 * destroyed view.
 */
public final class SecondaryTextOutput implements TextOutput {

    private static final SecondaryTextOutput INSTANCE = new SecondaryTextOutput();
    private static volatile WeakReference<SubtitleView> view = new WeakReference<>(null);

    private SecondaryTextOutput() {
    }

    public static SecondaryTextOutput get() {
        return INSTANCE;
    }

    public static void setView(@Nullable SubtitleView value) {
        view = new WeakReference<>(value);
    }

    @Override
    public void onCues(CueGroup cueGroup) {
        SubtitleView target = view.get();
        if (target == null) return;
        target.post(() -> target.setCues(cueGroup.cues));
    }
}
