package com.fongmi.android.tv.bean;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class SubtitleSearchItemTest {

    @Test
    public void textCombinesNameAndLanguage() {
        assertEquals("中文.ass - chi", SubtitleSearchItem.from(1, "中文.ass", "", "chi").getText());
        assertEquals("中文.ass", SubtitleSearchItem.from(1, "中文.ass", "", "").getText());
    }

    @Test
    public void fallsBackToTheProviderIdWhenNameIsMissing() {
        assertEquals("7", SubtitleSearchItem.from(7, "", "", "").getName());
    }

    @Test
    public void detectsZipAndUrlPresence() {
        assertTrue(SubtitleSearchItem.from(1, "b.zip", "https://example.com/b.zip", "chi").isZip());
        assertFalse(SubtitleSearchItem.from(1, "b.srt", "https://example.com/b.srt", "chi").isZip());
        assertTrue(SubtitleSearchItem.from(1, "b.srt", "https://example.com/b.srt", "chi").hasUrl());
        assertFalse(SubtitleSearchItem.from(1, "b.srt", "", "chi").hasUrl());
    }
}
