package com.fongmi.android.tv.bean;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.fongmi.android.tv.gson.SkipAdapter;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.annotations.JsonAdapter;
import com.google.gson.reflect.TypeToken;

import org.junit.Test;

import java.util.List;

/** The skips field is written by third-party sites, so parsing must never break the result. */
public class SkipAdapterTest {

    private static final Gson GSON = new GsonBuilder()
            .registerTypeAdapter(new TypeToken<List<SkipSegment>>() {
            }.getType(), new SkipAdapter())
            .create();

    private static List<SkipSegment> parse(String json) {
        return GSON.fromJson(json, new TypeToken<List<SkipSegment>>() {
        }.getType());
    }

    @Test
    public void parsesObjectList() {
        List<SkipSegment> segments = parse("[{\"type\":\"opening\",\"start\":90000,\"end\":180000},{\"type\":\"ending\",\"start\":1300000}]");
        assertEquals(2, segments.size());
        assertEquals(90_000, segments.get(0).getStart());
        assertEquals(180_000, segments.get(0).getEnd());
        assertTrue(segments.get(1).isToEnd());
    }

    @Test
    public void parsesKeyedObject() {
        List<SkipSegment> segments = parse("{\"opening\":[90000,180000],\"ending\":[1300000,null]}");
        assertEquals(2, segments.size());
        assertEquals("opening", segments.get(0).getType());
        assertTrue(segments.get(1).isEnding());
    }

    @Test
    public void parsesNumericStrings() {
        List<SkipSegment> segments = parse("[{\"type\":\"opening\",\"start\":\"90000\",\"end\":\"180000\"}]");
        assertEquals(1, segments.size());
        assertEquals(90_000, segments.get(0).getStart());
    }

    @Test
    public void dropsInvalidEntriesInsteadOfFailingTheResult() {
        List<SkipSegment> segments = parse("[{\"type\":\"opening\",\"start\":180000,\"end\":90000},{\"type\":\"unknown\",\"start\":1,\"end\":2},{\"start\":10,\"end\":20}]");
        assertTrue(segments.isEmpty());
    }

    @Test
    public void toleratesMissingField() {
        List<SkipSegment> missing = parse("null");
        assertTrue(missing == null || missing.isEmpty());
        assertTrue(parse("[]").isEmpty());
        assertTrue(parse("\"\"").isEmpty());
    }

    @Test
    public void entryIsValidOnlyWithAUsableRange() {
        assertTrue(new SkipSegment("opening", 10, 20L).isValid());
        assertTrue(new SkipSegment("ending", 10, null).isValid());
        assertTrue(!new SkipSegment("ending", 0, null).isValid());
        assertTrue(!new SkipSegment("middle", 20, 20L).isValid());
    }

    /** The annotation on {@link Result} is what playback actually uses. */
    @Test
    public void resultFieldUsesTheSameAdapter() {
        Holder holder = GSON.fromJson("{\"skips\":[{\"type\":\"middle\",\"start\":1000,\"end\":2000}]}", Holder.class);
        assertEquals(1, holder.skips.size());
        assertEquals(2_000, holder.skips.get(0).getEnd());
    }

    static class Holder {
        @JsonAdapter(SkipAdapter.class)
        List<SkipSegment> skips;
    }
}
