package com.fongmi.android.tv.bean;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.google.gson.Gson;

import org.junit.Test;

public class AssrtResponseTest {

    private final Gson gson = new Gson();

    @Test
    public void parsesSearchPayloadWithStringLanguage() {
        String json = "{\"status\":0,\"sub\":{\"subs\":[{\"id\":11,\"native_name\":\"Show S01E01\",\"lang\":{\"desc\":\"chi\"},"
                + "\"filelist\":{\"f\":\"show.srt\",\"url\":\"https://example.com/show.srt\"}}]}}";
        AssrtResponse response = AssrtResponse.from(json, gson);
        assertEquals("", response.getError());
        assertEquals(1, response.getSubtitles().size());
        AssrtResponse.Subtitle subtitle = response.getSubtitles().get(0);
        assertEquals(11, subtitle.getId());
        assertEquals("Show S01E01", subtitle.getNativeName());
        assertEquals("chi", subtitle.getLanguage());
        assertEquals(1, subtitle.getFiles().size());
        assertEquals("show.srt", subtitle.getFiles().get(0).getName());
        assertEquals("https://example.com/show.srt", subtitle.getFiles().get(0).getUrl());
    }

    @Test
    public void toleratesPrimitiveLanguageAndArrayFileList() {
        String json = "{\"status\":0,\"sub\":{\"subs\":[{\"id\":12,\"title\":\"T\",\"lang\":\"jpn\","
                + "\"filelist\":[{\"filename\":\"a.ass\",\"url\":\"https://example.com/a.ass\"}]}]}}";
        AssrtResponse.Subtitle subtitle = AssrtResponse.from(json, gson).getSubtitles().get(0);
        assertEquals("jpn", subtitle.getLanguage());
        assertEquals("a.ass", subtitle.getFiles().get(0).getName());
    }

    @Test
    public void reportsErrorMessageOnFailure() {
        AssrtResponse response = AssrtResponse.from("{\"status\":11000,\"errmsg\":\"invalid token\"}", gson);
        assertEquals("invalid token", response.getError());
        assertTrue(response.getSubtitles().isEmpty());
    }

    @Test
    public void missingPayloadIsEmpty() {
        AssrtResponse response = AssrtResponse.from("{}", gson);
        assertEquals("", response.getError());
        assertTrue(response.getSubtitles().isEmpty());
    }
}
