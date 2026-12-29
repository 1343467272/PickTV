package com.fongmi.android.tv.player;

import static org.junit.Assert.assertEquals;

import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;

import org.junit.Test;

public class VideoProbeTest {

    private static Format.Builder video(int width, int height) {
        return new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265).setWidth(width).setHeight(height);
    }

    private static ColorInfo hdr10(int depth) {
        return new ColorInfo.Builder()
                .setColorSpace(C.COLOR_SPACE_BT2020)
                .setColorRange(C.COLOR_RANGE_LIMITED)
                .setColorTransfer(C.COLOR_TRANSFER_ST2084)
                .setHdrStaticInfo(new byte[]{0x00, 0x00})
                .setLumaBitdepth(depth)
                .setChromaBitdepth(depth)
                .build();
    }

    @Test
    public void qualityTagFollowsTheMeasuredHeight() {
        assertEquals("4320P", VideoProbe.quality(video(7680, 4320).build()));
        assertEquals("2160P", VideoProbe.quality(video(3840, 2160).build()));
        assertEquals("1080P", VideoProbe.quality(video(1920, 1080).build()));
        assertEquals("720P", VideoProbe.quality(video(1280, 720).build()));
        assertEquals("480P", VideoProbe.quality(video(854, 480).build()));
        assertEquals("", VideoProbe.quality(new Format.Builder().build()));
    }

    @Test
    public void titleKeepsTheLabelOnlyWhenItAgrees() {
        Format format = video(1920, 1080).build();
        // A site label survives, with the measured height appended.
        assertEquals("蓝光 · 1080P", VideoProbe.title(format, "蓝光"));
        // A label that already names the height is not repeated.
        assertEquals("1080p", VideoProbe.title(format, "1080p"));
        assertEquals("4K", VideoProbe.title(video(3840, 2160).build(), "4K"));
        // The provider's own "1920x1080@30" fallback is replaced by the tag.
        assertEquals("1080P", VideoProbe.title(format, "1920x1080@30"));
        assertEquals("1080P", VideoProbe.title(format, null));
        assertEquals("1080P", VideoProbe.title(format, " "));
    }

    @Test
    public void detailListsTheProvenFactsOnly() {
        Format format = video(3840, 2160)
                .setFrameRate(23.976f)
                .setAverageBitrate(15_600_000)
                .setColorInfo(hdr10(10))
                .build();
        assertEquals("3840×2160 · 23.976 fps · HEVC · 10-bit HDR10 · 15.6 Mbps", VideoProbe.detail(format));
    }

    @Test
    public void filmRatesAreNotRoundedToIntegers() {
        assertEquals("23.976 fps", VideoProbe.detail(new Format.Builder().setFrameRate(23.976f).build()));
        assertEquals("29.97 fps", VideoProbe.detail(new Format.Builder().setFrameRate(29.97f).build()));
        assertEquals("60 fps", VideoProbe.detail(new Format.Builder().setFrameRate(60f).build()));
    }

    @Test
    public void dolbyVisionWinsOverTheUnderlyingCodec() {
        Format format = video(3840, 2160).setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION).setCodecs("dvh.08.06").build();
        assertEquals("3840×2160 · Dolby Vision", VideoProbe.detail(format));
    }

    @Test
    public void sdrStreamsCarryNoHdrTag() {
        assertEquals("1920×1080 · H.264", VideoProbe.detail(video(1920, 1080).setSampleMimeType(MimeTypes.VIDEO_H264).build()));
    }

    @Test
    public void peakBitrateIsUsedWhenAverageIsMissing() {
        // A peak-only stream still tells the user how heavy the file is.
        Format format = video(1920, 1080).setPeakBitrate(6_000_000).build();
        assertEquals("1920×1080 · HEVC · 6.0 Mbps", VideoProbe.detail(format));
    }

    @Test
    public void noBitrateMeansTheLineIsOmitted() {
        // Single-rendition HLS and proxied remuxes declare nothing at all.
        assertEquals("1920×1080 · HEVC", VideoProbe.detail(video(1920, 1080).build()));
    }

    @Test
    public void hlgIsReportedAsItself() {
        ColorInfo hlg = new ColorInfo.Builder()
                .setColorSpace(C.COLOR_SPACE_BT2020)
                .setColorRange(C.COLOR_RANGE_LIMITED)
                .setColorTransfer(C.COLOR_TRANSFER_HLG)
                .setLumaBitdepth(10)
                .setChromaBitdepth(10)
                .build();
        assertEquals("1920×1080 · HEVC · 10-bit HLG", VideoProbe.detail(video(1920, 1080).setColorInfo(hlg).build()));
    }
}
