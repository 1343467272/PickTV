package com.fongmi.android.tv.setting;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import org.junit.Test;

import java.util.List;

public class DanmakuSettingTest {

    @Test
    public void parsesOrderedServerList() {
        assertEquals(List.of("https://a", "https://b"),
                DanmakuSetting.parseApiUrls("https://a, https://b"));
    }

    @Test
    public void splitsServersOnNewlines() {
        // The fallback-node and search-API fields are edited one URL per line, so a newline is
        // the primary separator (commas stay supported for backwards compatibility).
        assertEquals(List.of("https://dmku.hls.one", "https://danmaku-api.152468.xyz", "http://127.0.0.1:9321/87654321"),
                DanmakuSetting.parseApiUrls("https://dmku.hls.one\nhttps://danmaku-api.152468.xyz\nhttp://127.0.0.1:9321/87654321"));
    }

    @Test
    public void dropsBlanksAndDuplicates() {
        assertEquals(List.of("https://a"),
                DanmakuSetting.parseApiUrls(" https://a , , https://a\n"));
    }

    @Test
    public void emptyInputYieldsEmptyList() {
        assertEquals(List.of(), DanmakuSetting.parseApiUrls(null));
        assertEquals(List.of(), DanmakuSetting.parseApiUrls("  "));
    }

    /**
     * The APK ships with font scale 1.4, row gap 1.0 and fixed scroll speed off. These are pinned
     * because they deliberately differ from the engine's {@code DanmakuConfig.DEFAULT}
     * (1.0 / 0 / false): the settings screen, the reset buttons and the bundled
     * {@code lazy_default.json} must all agree on them.
     */
    @Test
    public void apkDanmakuDefaults() {
        assertEquals(1.4f, DanmakuSetting.DEFAULT_TEXT_SCALE, 0f);
        assertEquals(1.0f, DanmakuSetting.DEFAULT_SCROLL_GAP_RATIO, 0f);
        assertFalse(DanmakuSetting.DEFAULT_SCROLL_FIXED_VELOCITY);
        // The getters fall back to those same constants when nothing is stored.
        assertEquals(1.4f, DanmakuSetting.getTextScale(), 0f);
        assertEquals(1.0f, DanmakuSetting.getScrollGapRatio(), 0f);
        assertFalse(DanmakuSetting.isScrollFixedVelocity());
    }
}
