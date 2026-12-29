package com.fongmi.android.tv.player;

import android.annotation.SuppressLint;
import android.view.Display;

import androidx.annotation.Nullable;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.utils.ResUtil;

import java.util.ArrayList;
import java.util.List;

/**
 * What the physical display can do with HDR, as opposed to what the stream carries.
 *
 * <p>The source side ({@link VideoProbe}) and the panel side answer different questions: a disc
 * rip may be HDR10 while the phone is an SDR panel, and the other way round. Reading the panel's
 * {@link Display.HdrCapabilities} makes that visible instead of leaving the user to guess why an
 * HDR badge does or does not change anything on screen.</p>
 *
 * <p>Only capability and the system's own current state are reported. Whether the player actually
 * tone-maps, whether Dolby Vision falls back to HDR10, and what the panel really outputs are not
 * public API, so they are not claimed.</p>
 */
public final class DisplayHdr {

    private DisplayHdr() {
    }

    /** "HDR10 · HLG · HDR 已启用", or "不支持 HDR" for an SDR panel; "" when there is no display. */
    public static String describe(@Nullable Display display) {
        if (display == null) return "";
        List<String> types = new ArrayList<>();
        Display.HdrCapabilities capabilities = display.getHdrCapabilities();
        if (capabilities != null) for (int type : capabilities.getSupportedHdrTypes()) {
            String label = label(type);
            if (!label.isEmpty()) types.add(label);
        }
        if (types.isEmpty()) return ResUtil.getString(R.string.video_info_display_sdr);
        String value = String.join(" · ", types);
        if (isHdrActive(display)) value = value + " · " + ResUtil.getString(R.string.video_info_display_active);
        return value;
    }

    /** Human name of a {@link Display.HdrCapabilities} type, or "" for an unknown one. */
    @SuppressLint("InlinedApi")
    public static String label(int type) {
        return switch (type) {
            case Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION -> "Dolby Vision";
            case Display.HdrCapabilities.HDR_TYPE_HDR10 -> "HDR10";
            case Display.HdrCapabilities.HDR_TYPE_HLG -> "HLG";
            case Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS -> "HDR10+";
            default -> "";
        };
    }

    /** True when the system reports the display is currently rendering in HDR mode. */
    @SuppressWarnings("deprecation")
    private static boolean isHdrActive(Display display) {
        try {
            return display.isHdr();
        } catch (Throwable ignored) {
            return false;
        }
    }
}
