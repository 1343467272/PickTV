package com.fongmi.android.tv.offline;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class OfflineHistoryTest {

    private OfflineItem item() {
        return OfflineItem.create("庆余年", "第3集", 3, "https://cdn.example.com/e/3.m3u8",
                "application/x-mpegURL", "site_a", "line1", "https://site.example.com/ep3",
                "https://img/3.jpg", null);
    }

    @Test
    public void realKeyCombinesSiteShowAndConfigId() {
        assertEquals("site_a@@@3306@@@7", OfflineHistory.key(item(), "3306", 7));
    }

    @Test
    public void missingOrSyntheticShowIdHasNoRealKey() {
        OfflineItem item = item();
        assertEquals("", OfflineHistory.key(item, "", 7));
        assertEquals("", OfflineHistory.key(item, null, 7));
        assertEquals("", OfflineHistory.key(item, "offline:abc", 7));
        assertEquals("", OfflineHistory.key(null, "3306", 7));
    }

    @Test
    public void cachedShowIdProducesRealKey() {
        OfflineItem item = item();
        item.setVodId("3306");
        assertEquals("site_a@@@3306@@@1", OfflineHistory.key(item, item.getVodId(), 1));
    }
}
