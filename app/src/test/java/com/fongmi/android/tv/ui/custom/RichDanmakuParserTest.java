package com.fongmi.android.tv.ui.custom;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

public final class RichDanmakuParserTest {
    @Test
    public void readsWhitelistedNestedEffectData() throws Exception {
        String json = "[{\"time\":1,\"text\":\"hello\",\"effect\":\"badge\"," +
                "\"effectData\":{\"prefix\":\"VIP 6\",\"level\":6," +
                "\"particleCount\":24,\"unknown\":\"ignored\"}}]";
        List<RichDanmakuView.Item> items = RichDanmakuParser.parse(json);
        assertEquals(1, items.size());
        assertEquals("VIP 6", items.get(0).data.get("prefix"));
        assertEquals(6.0, (Double) items.get(0).data.get("level"), 0.0);
        assertEquals(24.0, (Double) items.get(0).data.get("particleCount"), 0.0);
        assertFalse(items.get(0).data.containsKey("unknown"));
    }

    @Test
    public void rejectsOutOfRangeEffectValues() throws Exception {
        String json = "[{\"time\":1,\"text\":\"hello\",\"effect\":\"particle\"," +
                "\"effectData\":{\"particleCount\":129,\"alpha\":2," +
                "\"scaleFrom\":0.1,\"rotate\":361}}]";
        RichDanmakuView.Item item = RichDanmakuParser.parse(json).get(0);
        assertTrue(item.data.isEmpty());
    }

    @Test
    public void readsRemoteBadgeImageFields() throws Exception {
        String json = "[{\"time\":1,\"text\":\"star\",\"effect\":\"badge\",\"effectData\":{" +
                "\"avatar\":\"https://example.com/star.jpg\",\"icon\":\"https://example.com/icon.png\"}}]";
        RichDanmakuView.Item item = RichDanmakuParser.parse(json).get(0);
        assertEquals("https://example.com/star.jpg", item.data.get("avatar"));
        assertEquals("https://example.com/icon.png", item.data.get("icon"));
    }
}
