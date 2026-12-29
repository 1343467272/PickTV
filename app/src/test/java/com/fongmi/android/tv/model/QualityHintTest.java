package com.fongmi.android.tv.model;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class QualityHintTest {

    @Test
    public void readsExplicitResolutionTags() {
        assertEquals(2160, QualityHint.of("更新至20集 4K"));
        assertEquals(1080, QualityHint.of("1080P 高清"));
        assertEquals(720, QualityHint.of("第12集 720p"));
        assertEquals(480, QualityHint.of("标清 480P"));
    }

    @Test
    public void aliasesMapToNominalHeights() {
        assertEquals(1080, QualityHint.of("蓝光原盘"));
        assertEquals(1080, QualityHint.of("超清"));
        assertEquals(720, QualityHint.of("高清"));
        assertEquals(2160, QualityHint.of("UHD"));
        assertEquals(1440, QualityHint.of("2K"));
    }

    @Test
    public void prefersTheBestHintAcrossTexts() {
        assertEquals(2160, QualityHint.of("更新至8集", "4K", "/4k/index.m3u8"));
        assertEquals(1080, QualityHint.of("完结", "/hls/1080/index.m3u8"));
    }

    @Test
    public void unmarkedTextIsUnknown() {
        assertEquals(ResultScore.UNKNOWN_HEIGHT, QualityHint.of("更新至20集"));
        assertEquals(ResultScore.UNKNOWN_HEIGHT, QualityHint.of(""));
        assertEquals(ResultScore.UNKNOWN_HEIGHT, QualityHint.of((String[]) null));
        assertEquals(ResultScore.UNKNOWN_HEIGHT, QualityHint.of((String) null));
    }
}
