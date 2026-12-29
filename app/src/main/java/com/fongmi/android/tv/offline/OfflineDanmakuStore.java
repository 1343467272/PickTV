package com.fongmi.android.tv.offline;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Sidecar danmaku XML for an offline download.
 *
 * <p>A download lives in the media3 cache rather than beside a media file, so the danmaku is keyed
 * by download id under {@code <offline>/danmaku/<id>.xml}. On offline playback it is injected as a
 * {@code file://} danmaku source, so the normal same-name/local-file path and renderer work
 * unchanged and no network call is needed.</p>
 */
public final class OfflineDanmakuStore {

    public static final String DIR = "danmaku";

    private OfflineDanmakuStore() {
    }

    public static File dir(File base) {
        return new File(base, DIR);
    }

    public static File file(File base, String id) {
        return new File(dir(base), safe(id) + ".xml");
    }

    /** Writes the XML, returning the file, or null when there is nothing to persist. */
    public static File save(File base, String id, String xml) throws IOException {
        if (xml == null || xml.isEmpty()) return null;
        return save(base, id, xml.getBytes(StandardCharsets.UTF_8));
    }

    public static File save(File base, String id, byte[] xml) throws IOException {
        if (xml == null || xml.length == 0) return null;
        File file = file(base, id);
        File parent = file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) throw new IOException("Cannot create " + parent);
        try (FileOutputStream output = new FileOutputStream(file)) {
            output.write(xml);
        }
        return file;
    }

    /** The persisted XML, or null when it is missing/empty. */
    public static File find(File base, String id) {
        File file = file(base, id);
        return file.isFile() && file.length() > 0 ? file : null;
    }

    public static boolean delete(File base, String id) {
        File file = file(base, id);
        return file.exists() && file.delete();
    }

    static String safe(String id) {
        if (id == null || id.isEmpty()) return "unknown";
        StringBuilder builder = new StringBuilder(id.length());
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_' || c == '-';
            builder.append(ok ? c : '_');
        }
        return builder.toString();
    }
}
