package com.fongmi.android.tv.api.danmaku;

import java.io.File;
import java.io.IOException;
import java.util.List;

/**
 * Pure-Java port of {@code uosc_danmaku}'s {@code save_danmaku}: writes the current catalogue as a
 * bilibili-compatible XML file next to the local media ({@code <name>.xml}) so the next load finds
 * it through the same-name lookup.
 *
 * <p>It is Android-free (only {@code java.io} plus the pure parser/colour/writer helpers), so the
 * naming and round-trip behaviour is unit tested.
 */
public final class DanmakuLocalSaver {

    private DanmakuLocalSaver() {
    }

    /**
     * @param media     the local media file (the XML is written beside it)
     * @param sourceXml any danmaku payload the normaliser understands (XML or JSON)
     * @return the written file, or null when there is nothing to write
     */
    public static File save(File media, String sourceXml) throws IOException {
        if (media == null || sourceXml == null || sourceXml.isEmpty()) return null;
        List<Comment> comments = DanmakuParser.normalize(sourceXml).comments;
        if (comments.isEmpty()) return null;
        return DanmakuXmlWriter.write(sibling(media), comments);
    }

    /** {@code video.mp4} → {@code video.xml}; a name without extension just gets {@code .xml}. */
    static File sibling(File media) {
        String name = media.getName();
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        if (base.isEmpty()) base = "danmaku";
        return new File(media.getParentFile(), base + ".xml");
    }
}
