package com.fongmi.android.tv.api.danmaku;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Serialises {@link Comment} lists into the bilibili-compatible XML payload that both Android
 * renderers already accept (the vendored media3 {@code BiliParser} and {@code RichDanmakuParser}).
 *
 * <p>This is the Android counterpart of {@code convert_danmaku_to_xml} plus
 * {@code save_danmaku_xml} in {@code uosc_danmaku}: it lets sources that only have data in memory
 * (extcomment nodes, fallback nodes, every site extractor, the 360kan association) reuse the
 * existing URL-based rendering pipeline without patching the vendored AAR.
 */
public final class DanmakuXmlWriter {

    private DanmakuXmlWriter() {
    }

    public static String toXml(List<Comment> comments) {
        StringBuilder builder = new StringBuilder(comments == null ? 32 : comments.size() * 64 + 32);
        builder.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?><i>");
        if (comments != null) {
            for (Comment comment : comments) {
                if (comment == null || comment.isEmpty()) continue;
                builder.append("<d p=\"").append(escape(comment.toXmlP())).append("\">")
                        .append(escape(comment.text)).append("</d>");
            }
        }
        builder.append("</i>");
        return builder.toString();
    }

    public static byte[] toBytes(List<Comment> comments) {
        return toXml(comments).getBytes(StandardCharsets.UTF_8);
    }

    /** Writes the payload, creating parent directories; the caller owns the file lifecycle. */
    public static File write(File target, List<Comment> comments) throws IOException {
        File parent = target.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.isDirectory()) {
            throw new IOException("无法创建弹幕缓存目录: " + parent);
        }
        try (OutputStream output = new FileOutputStream(target)) {
            output.write(toBytes(comments));
        }
        return target;
    }

    /** XML text escaping; comment bodies must survive {@code <}, {@code &}, quotes and newlines. */
    static String escape(String value) {
        if (value == null) return "";
        StringBuilder builder = new StringBuilder(value.length() + 16);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '&' -> builder.append("&amp;");
                case '<' -> builder.append("&lt;");
                case '>' -> builder.append("&gt;");
                case '"' -> builder.append("&quot;");
                case '\'' -> builder.append("&apos;");
                case '\r' -> builder.append("&#13;");
                case '\n' -> builder.append("&#10;");
                case '\t' -> builder.append("&#9;");
                default -> {
                    // Control characters are illegal in XML 1.0; the script strips them too.
                    if (c < 0x20) builder.append(' ');
                    else builder.append(c);
                }
            }
        }
        return builder.toString();
    }
}
