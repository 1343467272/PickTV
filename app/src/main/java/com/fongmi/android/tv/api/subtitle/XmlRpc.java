package com.fongmi.android.tv.api.subtitle;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Minimal XML-RPC support for the keyless OpenSubtitles endpoint: request envelopes plus a
 * tolerant reader for the primitive members the responses contain. A regex reader is enough
 * because the endpoint is machine generated and the fields used here are always flat.
 */
public final class XmlRpc {

    private static final Pattern MEMBER = Pattern.compile(
            "<member>\\s*<name>([^<]+)</name>\\s*<value>\\s*<(string|int|i4|double|boolean|dateTime\\.iso8601)>([^<]*)</\\2>\\s*</value>\\s*</member>",
            Pattern.DOTALL);
    private static final Pattern STRUCT = Pattern.compile("<struct>(.*?)</struct>", Pattern.DOTALL);

    private XmlRpc() {
    }

    public static String body(String method, String params) {
        return "<?xml version=\"1.0\"?><methodCall><methodName>" + method + "</methodName><params>" + params + "</params></methodCall>";
    }

    public static String stringParam(String value) {
        return "<param><value><string>" + escape(value) + "</string></value></param>";
    }

    public static String escape(String value) {
        if (value == null) return "";
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /** Primitive members of every struct in the given fragment, later values winning. */
    public static Map<String, String> members(String xml) {
        Map<String, String> values = new LinkedHashMap<>();
        if (xml == null) return values;
        Matcher matcher = MEMBER.matcher(xml);
        while (matcher.find()) values.put(matcher.group(1), decode(matcher.group(3)));
        return values;
    }

    /**
     * The structs carried by the "data" member (OpenSubtitles search results). The lookup
     * starts after that member so the root struct itself is never mistaken for a record.
     */
    public static List<Map<String, String>> dataStructs(String xml) {
        List<Map<String, String>> records = new ArrayList<>();
        if (xml == null) return records;
        int index = xml.indexOf("<name>data</name>");
        String scope = index < 0 ? xml : xml.substring(index);
        Matcher matcher = STRUCT.matcher(scope);
        while (matcher.find()) records.add(members(matcher.group(1)));
        return records;
    }

    /** Value of one primitive member, or an empty string. */
    public static String member(String xml, String name) {
        String value = members(xml).get(name);
        return value == null ? "" : value;
    }

    public static List<Map<String, String>> emptyRecords() {
        return Collections.emptyList();
    }

    private static String decode(String value) {
        if (value == null) return "";
        return value.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&");
    }
}
