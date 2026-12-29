package com.fongmi.android.tv.player.subtitle;

import androidx.annotation.Nullable;
import androidx.media3.common.MimeTypes;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Converts SRT / WebVTT subtitles into ASS so the libass overlay can render them.
 * Already-ASS/SSA payloads are returned unchanged.
 *
 * <p>Also exposes the parsed cue list and the ASS header/chunk builders used by
 * the renderer when text subtitles are handed to libass.</p>
 */
public final class SubtitleConverter {

    private static final String EVENTS_FORMAT = "Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text";

    private SubtitleConverter() {
    }

    /** One subtitle cue with millisecond timing. */
    public record Cue(long start, long end, String text) {
    }

    /**
     * ASS style values. Colours use the ASS byte order (AABBGGRR, with an
     * inverted alpha: 00 is opaque, FF is transparent).
     */
    public record Style(String fontName, int fontSize, int primary, int outline, int back, int borderStyle, float outlineWidth, float shadow, int marginV) {

        public static Style standard() {
            return new Style("sans-serif", 64, 0x00FFFFFF, 0x00000000, 0x00000000, 1, 2f, 1f, 30);
        }
    }

    /** True for text formats the converter understands. */
    public static boolean canConvert(@Nullable String mimeType) {
        return MimeTypes.APPLICATION_SUBRIP.equals(mimeType)
                || MimeTypes.TEXT_VTT.equals(mimeType)
                || MimeTypes.TEXT_SSA.equals(mimeType)
                || "text/x-ass".equals(mimeType);
    }

    /** Text formats that are not ASS but can be converted. */
    public static boolean isConvertibleText(@Nullable String mimeType) {
        return MimeTypes.APPLICATION_SUBRIP.equals(mimeType) || MimeTypes.TEXT_VTT.equals(mimeType);
    }

    /** Returns an ASS script for the given payload, or null when it cannot be understood. */
    @Nullable
    public static byte[] toAss(@Nullable String name, @Nullable byte[] data) {
        return toAss(name, data, Style.standard());
    }

    @Nullable
    public static byte[] toAss(@Nullable String name, @Nullable byte[] data, Style style) {
        if (data == null || data.length == 0) return null;
        String text = decode(data);
        if (text.isEmpty()) return null;
        if (isAss(text)) return data;
        List<Cue> cues = parse(text.toLowerCase(Locale.ROOT).startsWith("webvtt"), text);
        if (cues.isEmpty()) return null;
        return buildAss(cues, style);
    }

    /** Parses SRT / WebVTT payloads into cues; null for ASS/SSA or unusable payloads. */
    @Nullable
    public static List<Cue> parseCues(@Nullable byte[] data) {
        if (data == null || data.length == 0) return null;
        String text = decode(data);
        if (text.isEmpty() || isAss(text)) return null;
        List<Cue> cues = parse(text.toLowerCase(Locale.ROOT).startsWith("webvtt"), text);
        return cues.isEmpty() ? null : cues;
    }

    /** True when the payload is a complete SRT/WebVTT script rather than a single cue. */
    public static boolean looksLikeScript(@Nullable byte[] data) {
        return parseCues(data) != null;
    }

    public static boolean isAss(String text) {
        String head = text.length() > 512 ? text.substring(0, 512) : text;
        return head.contains("[Script Info]") || head.contains("[V4+ Styles]") || head.contains("[V4 Styles]");
    }

    /** ASS header (script info + one style + events format) for converted text subtitles. */
    public static byte[] assHeader(Style style) {
        String builder = "[Script Info]\n" +
                "ScriptType: v4.00+\n" +
                "WrapStyle: 0\n" +
                "ScaledBorderAndShadow: yes\n" +
                "PlayResX: 1920\n" +
                "PlayResY: 1080\n" +
                "\n" +
                "[V4+ Styles]\n" +
                "Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding\n" +
                "Style: Default," + style.fontName() + "," + style.fontSize() +
                ",&H" + hex(style.primary()) + ",&H000000FF" +
                ",&H" + hex(style.outline()) + ",&H" + hex(style.back()) +
                ",0,0,0,0,100,100,0,0," + style.borderStyle() + "," + decimal(style.outlineWidth()) + "," + decimal(style.shadow()) + ",2,20,20," + style.marginV() + ",1\n" +
                "\n" +
                "[Events]\n" +
                EVENTS_FORMAT + "\n";
        return builder.getBytes(StandardCharsets.UTF_8);
    }

    /** Builds an ASS script from cues using the default style. */
    public static byte[] buildAss(List<Cue> cues) {
        return buildAss(cues, Style.standard());
    }

    /** Builds an ASS script from cues. */
    public static byte[] buildAss(List<Cue> cues, Style style) {
        StringBuilder builder = new StringBuilder(cues.size() * 96 + 512);
        builder.append(new String(assHeader(style), StandardCharsets.UTF_8));
        for (Cue cue : cues) appendDialogue(builder, 0, formatTime(cue.start()), formatTime(cue.end()), cue.text());
        return builder.toString().getBytes(StandardCharsets.UTF_8);
    }

    /**
     * One Matroska-style ASS event chunk for libass {@code ass_process_chunk}:
     * ReadOrder, Layer, then the fields after the ignored Start/End columns.
     */
    public static byte[] dialogueChunk(int readOrder, String text) {
        return (readOrder + ",0,Default,,0,0,0,," + escape(text)).getBytes(StandardCharsets.UTF_8);
    }

    private static void appendDialogue(StringBuilder builder, int layer, String start, String end, String text) {
        builder.append("Dialogue: ").append(layer).append(',').append(start).append(',').append(end)
                .append(",Default,,0,0,0,,").append(escape(text)).append('\n');
    }

    public static String decode(byte[] data) {
        int offset = data.length >= 3 && (data[0] & 0xff) == 0xEF && (data[1] & 0xff) == 0xBB && (data[2] & 0xff) == 0xBF ? 3 : 0;
        String utf8 = decodeStrict(data, offset, StandardCharsets.UTF_8);
        if (utf8 != null) return utf8;
        String gb = decodeStrict(data, offset, Charset.forName("GB18030"));
        if (gb != null) return gb;
        return new String(data, offset, data.length - offset, StandardCharsets.ISO_8859_1);
    }

    @Nullable
    private static String decodeStrict(byte[] data, int offset, Charset charset) {
        try {
            return charset.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(data, offset, data.length - offset))
                    .toString();
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    private static List<Cue> parse(boolean vtt, String text) {
        String normalized = text.replace("\r\n", "\n").replace('\r', '\n');
        String[] blocks = normalized.split("\n[ \t]*\n");
        List<Cue> cues = new ArrayList<>();
        for (String block : blocks) {
            if (block.isBlank()) continue;
            String[] lines = block.split("\n");
            int head = 0;
            if (vtt && isVttMeta(lines[0])) continue;
            if (!lines[head].contains("-->") && lines.length > 1 && lines[head + 1].contains("-->")) head++;
            if (head >= lines.length || !lines[head].contains("-->")) continue;
            String[] times = lines[head].split("-->");
            if (times.length < 2) continue;
            long start = parseTime(times[0]);
            long end = parseTime(times[1].trim().split("\\s+")[0]);
            if (start < 0 || end < 0) continue;
            if (end <= start) end = start + 1000;
            StringBuilder body = new StringBuilder();
            for (int i = head + 1; i < lines.length; i++) {
                if (body.length() > 0) body.append('\n');
                body.append(vtt ? stripTags(lines[i]) : lines[i].trim());
            }
            String content = body.toString().trim();
            if (content.isEmpty()) continue;
            cues.add(new Cue(start, end, content));
        }
        return cues;
    }

    private static boolean isVttMeta(String line) {
        String upper = line.trim().toUpperCase(Locale.ROOT);
        return upper.startsWith("WEBVTT") || upper.startsWith("NOTE") || upper.startsWith("STYLE") || upper.startsWith("REGION");
    }

    private static String stripTags(String line) {
        String value = line.replaceAll("<[^>]*>", "");
        return value.replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&");
    }

    private static long parseTime(String value) {
        String text = value.trim().replace(',', '.');
        String[] parts = text.split(":");
        try {
            double hours = 0, minutes = 0, seconds;
            if (parts.length == 3) {
                hours = Double.parseDouble(parts[0].trim());
                minutes = Double.parseDouble(parts[1].trim());
                seconds = Double.parseDouble(parts[2].trim());
            } else if (parts.length == 2) {
                minutes = Double.parseDouble(parts[0].trim());
                seconds = Double.parseDouble(parts[1].trim());
            } else {
                seconds = Double.parseDouble(parts[0].trim());
            }
            return Math.max(0, Math.round((hours * 3600 + minutes * 60 + seconds) * 1000));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    public static String formatTime(long millis) {
        long total = Math.max(0, millis);
        long hours = total / 3600000;
        long minutes = total % 3600000 / 60000;
        long seconds = total % 60000 / 1000;
        long centis = total % 1000 / 10;
        return String.format(Locale.US, "%d:%02d:%02d.%02d", hours, minutes, seconds, centis);
    }

    public static String escape(String text) {
        return text.replace('{', '(').replace('}', ')').replace("\n", "\\N");
    }

    private static String hex(int color) {
        return String.format(Locale.US, "%08X", color);
    }

    private static String decimal(float value) {
        if (value == Math.round(value)) return String.valueOf((int) value);
        return String.format(Locale.US, "%.1f", value);
    }
}
