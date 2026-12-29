package com.fongmi.android.tv.player.subtitle;

import android.net.Uri;
import android.text.TextUtils;

import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Sub;
import com.fongmi.android.tv.player.PlayerHelper;
import com.fongmi.android.tv.utils.SubtitleArchive;

import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Finds subtitle files that sit next to a local video, the way desktop players do.
 *
 * <p>Only file-system paths are handled: a {@code content://} Uri does not expose the directory,
 * and a download folder is where these files are realistically found. Files whose base name matches
 * the video are preferred over every other subtitle in the folder, so a season pack with a dozen
 * subtitle files still picks the right one.</p>
 */
public final class LocalSubtitleScanner {

    private LocalSubtitleScanner() {
    }

    /**
     * Adds sibling subtitles to {@code result} when its URL points at a local video and the result
     * carries no subtitles of its own. Never throws: a folder that cannot be read simply yields none.
     */
    public static void attach(Result result) {
        if (result == null || !result.getSubs().isEmpty()) return;
        String url = result.getUrl() == null ? "" : result.getUrl().v();
        if (TextUtils.isEmpty(url)) return;
        List<Sub> subs = scan(url);
        if (!subs.isEmpty()) result.setSubs(subs);
    }

    /** @return subtitle entries for the neighbours of {@code url}, empty when it is not a local file. */
    public static List<Sub> scan(String url) {
        File video = toFile(url);
        if (video == null) return List.of();
        List<Sub> subs = new ArrayList<>();
        for (File file : findFiles(video)) subs.add(toSub(file));
        return subs;
    }

    static List<File> findFiles(File video) {
        File parent = video.isFile() ? video.getParentFile() : video;
        File[] files = parent == null ? null : parent.listFiles();
        if (files == null) return List.of();
        List<String> names = new ArrayList<>();
        for (File file : files) if (file.isFile()) names.add(file.getName());
        List<String> picked = pick(names, video.isFile() ? video.getName() : "");
        List<File> result = new ArrayList<>();
        for (String name : picked) result.add(new File(parent, name));
        return result;
    }

    /**
     * Pure selection step, kept separate so the picking rules are unit-testable.
     *
     * @param names     file names in the video's folder
     * @param videoName the video's own file name, or "" when unknown
     * @return subtitle names, same-basename matches first, then alphabetical
     */
    static List<String> pick(List<String> names, String videoName) {
        String video = removeExtension(videoName).toLowerCase(Locale.ROOT);
        List<String> subtitles = new ArrayList<>();
        for (String name : names) if (SubtitleArchive.isSubtitleFile(name)) subtitles.add(name);
        List<String> matching = new ArrayList<>();
        for (String name : subtitles) if (matches(video, name)) matching.add(name);
        List<String> selected = matching.isEmpty() ? subtitles : matching;
        selected.sort(Comparator.comparingInt((String name) -> removeExtension(name).equalsIgnoreCase(videoName) ? 0 : 1).thenComparing(name -> name, String.CASE_INSENSITIVE_ORDER));
        return selected;
    }

    private static boolean matches(String video, String subtitleName) {
        if (video.isEmpty()) return false;
        String subtitle = removeExtension(subtitleName).toLowerCase(Locale.ROOT);
        // "movie.srt", "movie.chs.srt" and "movie.zh-CN.ass" all belong to "movie.mkv".
        return subtitle.equals(video) || subtitle.startsWith(video + ".") || subtitle.startsWith(video + "_");
    }

    private static String removeExtension(String name) {
        if (name == null) return "";
        int index = name.lastIndexOf('.');
        return index <= 0 ? name : name.substring(0, index);
    }

    private static Sub toSub(File file) {
        String name = removeExtension(file.getName());
        String uri = Uri.fromFile(file).toString();
        return Sub.create(name, uri, "", PlayerHelper.getSubtitleMimeType(file.getName()));
    }

    private static File toFile(String url) {
        try {
            Uri uri = Uri.parse(url);
            String scheme = uri.getScheme();
            if ("file".equalsIgnoreCase(scheme)) return fileOf(uri.getPath());
            if (scheme == null || scheme.length() == 1) return fileOf(url);
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    private static File fileOf(String path) {
        if (TextUtils.isEmpty(path)) return null;
        File file = new File(path);
        return file.isFile() ? file : null;
    }
}
