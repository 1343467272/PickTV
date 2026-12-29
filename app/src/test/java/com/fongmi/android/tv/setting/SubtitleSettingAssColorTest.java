package com.fongmi.android.tv.setting;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class SubtitleSettingAssColorTest {

    @Test
    public void convertsOpaqueArgbToAssOrder() {
        assertEquals(0x00FFFFFF, SubtitleSetting.toAssColor(0xFFFFFFFF));
        assertEquals(0x00000000, SubtitleSetting.toAssColor(0xFF000000));
    }

    @Test
    public void invertsAlphaAndSwapsRedBlue() {
        // 50% translucent red -> ASS &H7F0000FF
        assertEquals(0x7F0000FF, SubtitleSetting.toAssColor(0x80FF0000));
        // transparent -> ASS alpha FF
        assertEquals(0xFF0000FF, SubtitleSetting.toAssColor(0x00FF0000));
    }

    @Test
    public void keepsGreenChannelInPlace() {
        assertEquals(0x0000FF00, SubtitleSetting.toAssColor(0xFF00FF00));
    }
}
