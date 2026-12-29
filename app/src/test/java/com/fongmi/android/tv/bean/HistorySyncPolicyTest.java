package com.fongmi.android.tv.bean;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class HistorySyncPolicyTest {

    @Test
    public void normalizesWhitespaceAndCaseForSameSourceTitles() {
        assertEquals("the show 第二季", HistorySyncPolicy.normalizeName("  THE  SHOW\u3000第二季 "));
        assertEquals(
                HistorySyncPolicy.identity("The Show", "site-a@@@vod-1"),
                HistorySyncPolicy.identity(" the   show ", "site-b@@@vod-9")
        );
    }

    @Test
    public void emptyTitlesFallBackToExactHistoryKey() {
        assertEquals("key:site-a@@@vod-1", HistorySyncPolicy.identity("  ", "site-a@@@vod-1"));
        assertFalse(HistorySyncPolicy.identity("", "site-a@@@vod-1")
                .equals(HistorySyncPolicy.identity("", "site-a@@@vod-2")));
    }

    @Test
    public void newerThenFurtherThenStableKeyWins() {
        assertTrue(HistorySyncPolicy.preferCandidate(20, 1, "z", 10, 999, "a"));
        assertTrue(HistorySyncPolicy.preferCandidate(20, 200, "z", 20, 100, "a"));
        assertTrue(HistorySyncPolicy.preferCandidate(20, 200, "a", 20, 200, "z"));
        assertFalse(HistorySyncPolicy.preferCandidate(10, 999, "a", 20, 1, "z"));
    }

    @Test
    public void canonicalizesWindowsAndAndroidHistoryKeys() {
        assertEquals("site-a@@@vod-1@@@9", HistorySyncPolicy.canonicalKey("vod-1", "site-a", 9));
        assertEquals("site-a@@@vod-1@@@9", HistorySyncPolicy.canonicalKey("site-a@@@vod-1", "", 9));
        assertEquals("site-a@@@vod-1@@@9", HistorySyncPolicy.canonicalKey("site-a@@@vod-1@@@3", "ignored", 9));
    }

    @Test
    public void rejectsHistoryKeysWithoutSiteOrVodIdentity() {
        assertEquals("", HistorySyncPolicy.canonicalKey("vod-1", "", 9));
        assertEquals("", HistorySyncPolicy.canonicalKey("", "site-a", 9));
        assertNull(HistorySyncPolicy.parseKey("vod-1"));
        assertNull(HistorySyncPolicy.parseKey("site-a@@@"));
    }

    @Test
    public void progressMergeKeepsLocalLinePosterAndTrimRanges() {
        History local = new History();
        local.setKey("site-a@@@vod-1@@@1");
        local.setVodName("剧");
        local.setVodFlag("本机线路");
        local.setVodPic("local-poster");
        local.setPosition(10);
        local.setDuration(100);
        local.setOpening(5);
        local.setEnding(90);

        History remote = new History();
        remote.setKey("site-a@@@vod-1@@@1");
        remote.setVodName("剧");
        remote.setVodFlag("对方线路");
        remote.setVodPic("remote-poster");
        remote.setPosition(500);
        remote.setDuration(1000);
        remote.setVodRemarks("第08集");
        remote.setOpening(0);
        remote.setEnding(0);

        History merged = History.mergeProgress(local, remote);
        // 只同步进度与集数
        assertEquals(500L, merged.getPosition());
        assertEquals(1000L, merged.getDuration());
        assertEquals("第08集", merged.getVodRemarks());
        // 本机线路/封面/片头片尾保持不变
        assertEquals("本机线路", merged.getVodFlag());
        assertEquals("local-poster", merged.getVodPic());
        assertEquals(5L, merged.getOpening());
        assertEquals(90L, merged.getEnding());
    }
}
