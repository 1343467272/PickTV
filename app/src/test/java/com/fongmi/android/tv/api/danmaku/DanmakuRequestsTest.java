package com.fongmi.android.tv.api.danmaku;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

public class DanmakuRequestsTest {

    @Test
    public void urlEncodeMatchesTheLuaUnreservedSet() {
        assertEquals("https%3A%2F%2Fv.qq.com%2Fa%20b", DanmakuRequests.urlEncode("https://v.qq.com/a b"));
        assertEquals("a-b_c.d~e", DanmakuRequests.urlEncode("a-b_c.d~e"));
        assertEquals("%E4%B8%AD%E6%96%87", DanmakuRequests.urlEncode("中文"));
    }

    @Test
    public void percentDecodeHandlesUtf8AndDanglingSequences() {
        assertEquals("a b中", DanmakuRequests.percentDecode("a%20b%E4%B8%AD"));
        assertEquals("%zz", DanmakuRequests.percentDecode("%zz"));
        assertEquals("100%", DanmakuRequests.percentDecode("100%"));
    }

    @Test
    public void matchesUsesSubstringDispatch() {
        assertTrue(DanmakuRequests.matches("https://v.qq.com/x", "v.qq.com", "iqiyi.com"));
        assertFalse(DanmakuRequests.matches("https://v.qq.com/x", "iqiyi.com"));
        assertFalse(DanmakuRequests.matches(null, "v.qq.com"));
    }

    @Test
    public void collectReturnsResponsesInOrderAndSwallowsFailures() {
        FakeDanmakuHttp http = new FakeDanmakuHttp().on("ok1", "a").on("ok2", "b").throwingOn("boom");
        List<DanmakuHttp.Call> calls = List.of(
                DanmakuHttp.Call.get("https://host/ok1"),
                DanmakuHttp.Call.get("https://host/boom"),
                DanmakuHttp.Call.get("https://host/ok2"));
        List<DanmakuHttp.Response> responses = DanmakuRequests.collect(http, calls, 3);
        assertEquals(3, responses.size());
        assertEquals("a", responses.get(0).text());
        assertNull(responses.get(1));
        assertEquals("b", responses.get(2).text());
    }
}
