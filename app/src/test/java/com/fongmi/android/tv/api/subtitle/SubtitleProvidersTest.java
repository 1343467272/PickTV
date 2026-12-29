package com.fongmi.android.tv.api.subtitle;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.fongmi.android.tv.bean.OpenSubtitlesResponse;
import com.fongmi.android.tv.bean.SubdlResponse;
import com.fongmi.android.tv.bean.SubtitleSearchItem;
import com.fongmi.android.tv.bean.SubtitleSearchPage;
import com.google.gson.Gson;

import org.junit.Test;

import java.io.IOException;
import java.util.List;

/** Url building and response mapping of the online subtitle providers. */
public class SubtitleProvidersTest {

    private final Gson gson = new Gson();

    @Test
    public void subdlSearchUrlCarriesKeyAndPage() {
        String url = SubdlProvider.searchUrl("KEY123", "百年孤独", 30);
        assertTrue(url.startsWith("https://api.subdl.com/api/v1/subtitles?"));
        assertTrue(url.contains("api_key=KEY123"));
        assertTrue(url.contains("subs_per_page=30"));
        assertTrue(url.contains("page=2"));
    }

    @Test
    public void subdlDownloadUrlUsesTheDownloadHost() {
        assertEquals("https://dl.subdl.com/subtitle/abc.zip", SubdlProvider.downloadUrl("/subtitle/abc.zip"));
        assertEquals("https://dl.subdl.com/subtitle/abc.zip", SubdlProvider.downloadUrl("subtitle/abc.zip"));
        assertEquals("https://cdn.example.com/a.srt", SubdlProvider.downloadUrl("https://cdn.example.com/a.srt"));
        assertEquals("", SubdlProvider.downloadUrl(""));
    }

    @Test
    public void subdlParsesResultsAndSkipsUnsupportedFiles() throws IOException {
        String json = "{\"status\":true,\"subtitles\":["
                + "{\"name\":\"Show S01E01\",\"language\":\"ZH\",\"url\":\"/subtitle/a.zip\",\"downloads\":5},"
                + "{\"release\":\"Show.S01E01\",\"language\":\"EN\",\"url\":\"/subtitle/b.rar\"}]}";
        SubtitleSearchPage page = SubdlProvider.parse(json, gson);
        assertEquals(2, page.getResultCount());
        assertEquals(1, page.getItems().size());
        SubtitleSearchItem item = page.getItems().get(0);
        assertEquals("Show S01E01", item.getName());
        assertEquals("ZH", item.getLang());
        assertEquals("https://dl.subdl.com/subtitle/a.zip", item.getUrl());
        assertTrue(item.isZip());
    }

    @Test
    public void subdlReportsApiErrors() {
        assertThrows(IOException.class, () -> SubdlProvider.parse("{\"status\":false,\"error\":\"invalid api key\"}", gson));
        assertEquals("invalid api key", SubdlResponse.from("{\"status\":false,\"error\":\"invalid api key\"}", gson).getError());
    }

    @Test
    public void openSubtitlesSearchUrlUsesPaging() {
        String first = OpenSubtitlesProvider.searchUrl("Inception", 0);
        assertTrue(first.startsWith("https://api.opensubtitles.com/api/v1/subtitles?"));
        assertTrue(first.contains("query=Inception"));
        assertTrue(first.contains("per_page=20"));
        // The gateway redirects page=1 and non alphabetical parameters, so neither is sent.
        assertEquals("https://api.opensubtitles.com/api/v1/subtitles?order_by=download_count&per_page=20&query=Inception", first);
        String third = OpenSubtitlesProvider.searchUrl("Inception", 40);
        assertTrue(third.contains("page=3"));
    }

    @Test
    public void openSubtitlesParsesResultsIntoFileIds() throws IOException {
        String json = "{\"data\":[{\"id\":\"123\",\"attributes\":{"
                + "\"language\":\"zh-cn\",\"download_count\":42,\"release\":\"WEB\","
                + "\"feature_details\":{\"title\":\"Show\",\"season_number\":1,\"episode_number\":2},"
                + "\"files\":[{\"file_id\":456,\"file_name\":\"show.srt\"}]}}]}";
        SubtitleSearchPage page = OpenSubtitlesProvider.parse(json, gson);
        assertEquals(1, page.getItems().size());
        SubtitleSearchItem item = page.getItems().get(0);
        assertEquals(456, item.getId());
        assertEquals("zh-cn", item.getLang());
        assertEquals("Show S01E02 · WEB", item.getName());
        assertTrue(item.getUrl().isEmpty());
    }

    @Test
    public void openSubtitlesDownloadResponseCarriesLinkAndQuota() {
        OpenSubtitlesResponse.Download download = OpenSubtitlesResponse.Download.from(
                "{\"link\":\"https://dl.opensubtitles.com/abc\",\"file_name\":\"show.srt\",\"remaining\":4}", gson);
        assertEquals("https://dl.opensubtitles.com/abc", download.getLink());
        assertEquals("show.srt", download.getFileName());
        assertEquals(4, download.getRemaining());
        assertThrows(IOException.class, () -> OpenSubtitlesProvider.parse("{\"message\":\"quota reached\"}", gson));
    }
@Test
    public void jimakuUrlsAndHeadersUseTheApiKey() {
        assertTrue(JimakuProvider.searchUrl("葬送のフリーレン").startsWith("https://jimaku.cc/api/entries/search?query="));
        assertEquals("https://jimaku.cc/api/entries/42/files", JimakuProvider.filesUrl(42));
        assertEquals("KEY", JimakuProvider.authorization("KEY").get("Authorization"));
    }

    @Test
    public void jimakuParsesEntriesAndFiles() throws IOException {
        String entries = "[{\"id\":7,\"name\":\"Frieren\",\"english_name\":\"Frieren: Beyond Journey's End\"},"
                + "{\"id\":0,\"name\":\"skip\"}]";
        SubtitleSearchPage page = JimakuProvider.parseEntries(entries, gson);
        assertEquals(1, page.getItems().size());
        SubtitleSearchItem entry = page.getItems().get(0);
        assertEquals(7, entry.getId());
        assertEquals("Frieren: Beyond Journey's End", entry.getName());
        assertTrue(entry.getUrl().isEmpty());

        String files = "[{\"url\":\"https://jimaku.cc/api/entries/7/files/1/download\",\"name\":\"ep01.srt\"}]";
        List<SubtitleSearchItem> items = JimakuProvider.parseFiles(files, gson);
        assertEquals(1, items.size());
        assertEquals("ep01.srt", items.get(0).getName());
        assertEquals("https://jimaku.cc/api/entries/7/files/1/download", items.get(0).getUrl());
        assertTrue(JimakuProvider.parseFiles("[]", gson).isEmpty());
        // A rejected request answers with an error object, which must not look like "no results".
        assertEquals("unauthorized", assertThrows(IOException.class,
                () -> JimakuProvider.parseEntries("{\"error\":\"unauthorized\",\"code\":7}", gson)).getMessage());
    }

    @Test
    public void xmlRpcLoginAndSearchBodies() {
        String login = OpenSubtitlesXmlRpcProvider.loginBody();
        assertTrue(login.contains("<methodName>LogIn</methodName>"));
        assertTrue(login.contains("<string>PickTV v"));
        String search = OpenSubtitlesXmlRpcProvider.searchBody("TOKEN", "Inception & Co");
        assertTrue(search.contains("<methodName>SearchSubtitles</methodName>"));
        assertTrue(search.contains("<string>TOKEN</string>"));
        assertTrue(search.contains("<name>query</name><value><string>Inception &amp; Co</string></value>"));
        assertTrue(search.contains("<name>limit</name><value><int>30</int></value>"));
    }

    @Test
    public void xmlRpcTokenAndSearchParsing() throws IOException {
        String login = "<methodResponse><params><param><value><struct>"
                + "<member><name>token</name><value><string>TOK123</string></value></member>"
                + "<member><name>status</name><value><string>200 OK</string></value></member>"
                + "</struct></value></param></params></methodResponse>";
        assertEquals("TOK123", OpenSubtitlesXmlRpcProvider.tokenOf(login));
        assertThrows(IOException.class, () -> OpenSubtitlesXmlRpcProvider.tokenOf(
                "<methodResponse><params><param><value><struct><member><name>status</name><value><string>401 Unauthorized</string></value></member></struct></value></param></params></methodResponse>"));

        String search = "<methodResponse><params><param><value><struct>"
                + "<member><name>status</name><value><string>200 OK</string></value></member>"
                + "<member><name>data</name><value><array><data>"
                + "<value><struct>"
                + "<member><name>IDSubtitle</name><value><string>111</string></value></member>"
                + "<member><name>IDSubtitleFile</name><value><string>111</string></value></member>"
                + "<member><name>SubFileName</name><value><string>Show.S01E01.srt</string></value></member>"
                + "<member><name>SubLanguageID</name><value><string>chi</string></value></member>"
                + "<member><name>MovieName</name><value><string>Show S01E01</string></value></member>"
                + "<member><name>SubDownloadLink</name><value><string>http://dl.opensubtitles.org/en/download/sub/111</string></value></member>"
                + "</struct></value>"
                + "<value><struct><member><name>MovieName</name><value><string>no link</string></value></member></struct></value>"
                + "</data></array></value></member>"
                + "</struct></value></param></params></methodResponse>";
        SubtitleSearchPage page = OpenSubtitlesXmlRpcProvider.parseSearch(search);
        assertEquals(1, page.getItems().size());
        SubtitleSearchItem item = page.getItems().get(0);
        assertEquals("Show.S01E01.srt", item.getName());
        assertEquals("chi", item.getLang());
        // The search payload only describes the file; the link comes from DownloadSubtitles.
        assertEquals(111, item.getId());
        assertEquals("https://dl.opensubtitles.org/en/download/sub/111", item.getUrl());

        // DownloadSubtitles returns the subtitle itself, base64 encoded gzip, in its data member.
        String payload = "<methodResponse><params><param><value><struct>"
                + "<member><name>status</name><value><string>200 OK</string></value></member>"
                + "<member><name>data</name><value><array><data><value><struct>"
                + "<member><name>idsubtitlefile</name><value><int>111</int></value></member>"
                + "<member><name>data</name><value><string>" + gzipBase64("1\n00:00:01,000 --> 00:00:02,000\nHi\n") + "</string></value></member>"
                + "</struct></value></data></array></value></member>"
                + "</struct></value></param></params></methodResponse>";
        assertEquals("1\n00:00:01,000 --> 00:00:02,000\nHi\n",
                new String(OpenSubtitlesXmlRpcProvider.decode(OpenSubtitlesXmlRpcProvider.payload(payload)), java.nio.charset.StandardCharsets.UTF_8));
        assertTrue(OpenSubtitlesXmlRpcProvider.downloadBody("TOKEN", 111)
                .contains("<methodName>DownloadSubtitles</methodName><params><param><value><string>TOKEN</string></value></param>"
                        + "<param><value><array><data><value><int>111</int></value></data></array></value></param></params>"));
        assertThrows(IOException.class, () -> OpenSubtitlesXmlRpcProvider.payload(
                "<methodResponse><params><param><value><struct><member><name>status</name><value><string>200 OK</string></value></member></struct></value></param></params></methodResponse>"));
        assertThrows(IOException.class, () -> OpenSubtitlesXmlRpcProvider.parseSearch(
                "<methodResponse><params><param><value><struct><member><name>status</name><value><string>503 Service Unavailable</string></value></member></struct></value></param></params></methodResponse>"));
    }

    /** A gzip stream with a known payload, base64 encoded, mirroring the real response. */
    private static String gzipBase64(String text) throws IOException {
        java.io.ByteArrayOutputStream raw = new java.io.ByteArrayOutputStream();
        try (java.util.zip.GZIPOutputStream gzip = new java.util.zip.GZIPOutputStream(raw)) {
            gzip.write(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        return java.util.Base64.getEncoder().encodeToString(raw.toByteArray());
    }

    @Test
    public void xmlRpcNormalisesCleartextLinks() {
        assertEquals("https://dl.opensubtitles.org/a", OpenSubtitlesXmlRpcProvider.normalize("http://dl.opensubtitles.org/a"));
        assertEquals("https://dl.opensubtitles.org/a", OpenSubtitlesXmlRpcProvider.normalize("https://dl.opensubtitles.org/a"));
        assertEquals("", OpenSubtitlesXmlRpcProvider.normalize(""));
    }
}