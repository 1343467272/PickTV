package com.fongmi.android.tv.api.danmaku;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class DanmakuBase64Test {

    @Test
    public void encodesAndDecodesStandardVectors() {
        assertEquals("YWJj", DanmakuBase64.encode("abc"));
        assertEquals("YQ==", DanmakuBase64.encode("a"));
        assertEquals("YWI=", DanmakuBase64.encode("ab"));
        assertEquals("YWJjZA==", DanmakuBase64.encode("abcd"));
        assertEquals("", DanmakuBase64.encode(""));
        assertEquals("abc", DanmakuBase64.decodeToString("YWJj"));
        assertEquals("abcd", DanmakuBase64.decodeToString("YWJjZA=="));
    }

    @Test
    public void roundTripsUtf8() {
        String text = "中文·测试";
        assertEquals(text, DanmakuBase64.decodeToString(DanmakuBase64.encode(text)));
    }
}
