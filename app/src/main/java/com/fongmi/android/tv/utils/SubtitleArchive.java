package com.fongmi.android.tv.utils;

import androidx.annotation.Nullable;

import com.github.catvod.utils.Path;
import com.github.catvod.utils.Util;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Download/extract helpers for subtitles, including the zip archives some providers return. */
public final class SubtitleArchive {

    private static final String ZIP = ".zip";
    private static final String CACHE_DIR = "subtitle/";
    private static final int MAX_ENTRIES = 256;
    private static final long MAX_DOWNLOAD_BYTES = 32L * 1024 * 1024;
    private static final long MAX_EXTRACTED_BYTES = 128L * 1024 * 1024;
    private static final String[] EXTENSIONS = {".srt", ".ass", ".ssa", ".vtt", ".ttml", ".xml", ".dfxp"};

    private SubtitleArchive() {
    }

    public static boolean isZip(String name, String url) {
        return hasExtension(name, ZIP) || hasExtension(url, ZIP);
    }

    public static boolean isSupported(String name, String url) {
        return isSubtitle(name) || isSubtitle(url) || isZip(name, url);
    }

    /** True when {@code name} looks like a subtitle file this app can render. */
    public static boolean isSubtitleFile(String name) {
        return isSubtitle(name);
    }

    public static File getDir(String url) {
        File dir = Path.cache(CACHE_DIR + getKey(url));
        if (!dir.isDirectory()) dir.mkdirs();
        return dir;
    }

    public static Download createDownload(String name, String url) {
        return Download.create(url, getFile(name, url)).maxBytes(MAX_DOWNLOAD_BYTES);
    }

    public static List<File> unzip(File archive, File dir) {
        Path.clear(dir);
        if (!FileUtil.zipDecompress(archive, dir, MAX_ENTRIES, MAX_EXTRACTED_BYTES)) Path.clear(dir);
        return findSubtitles(dir);
    }

    private static List<File> findSubtitles(File dir) {
        List<File> items = new ArrayList<>();
        collect(dir, items);
        return items;
    }

    private static void collect(File dir, List<File> items) {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File file : files) {
            if (file.isDirectory()) collect(file, items);
            else if (isSubtitle(file.getName())) items.add(file);
        }
    }

    private static String getKey(String url) {
        return Util.md5(url == null ? "" : url);
    }

    private static File getFile(String name, String url) {
        String extension = isZip(name, url) ? ZIP : getSubtitleExtension(name, url);
        return Path.cache(CACHE_DIR + getKey(url) + extension);
    }

    private static String getSubtitleExtension(String name, String url) {
        for (String extension : EXTENSIONS) if (hasExtension(name, extension)) return extension;
        for (String extension : EXTENSIONS) if (hasExtension(url, extension)) return extension;
        return "";
    }

    private static boolean isSubtitle(String text) {
        for (String extension : EXTENSIONS) if (hasExtension(text, extension)) return true;
        return false;
    }

    private static boolean hasExtension(String text, String extension) {
        if (text == null || text.isEmpty()) return false;
        String lower = stripUrlSuffix(text.trim().toLowerCase(Locale.ROOT));
        return lower.endsWith(extension);
    }

    private static String stripUrlSuffix(String url) {
        if (url == null || url.isEmpty()) return "";
        int query = url.indexOf('?');
        int fragment = url.indexOf('#');
        int end = query < 0 ? url.length() : query;
        if (fragment >= 0) end = Math.min(end, fragment);
        return url.substring(0, end);
    }
}
