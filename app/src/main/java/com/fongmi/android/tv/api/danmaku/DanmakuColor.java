package com.fongmi.android.tv.api.danmaku;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java port of {@code uosc_danmaku/modules/color.lua}.
 *
 * <p>Covers the two things the source pipeline needs: turning the many colour spellings the
 * site extractors emit into a 0xRRGGBB integer, and the deterministic smart_color accent
 * (same palette, same byte hash and same monotonic percentage rule as the script).
 */
public final class DanmakuColor {

    public static final int WHITE = 0xFFFFFF;
    private static final int HASH_MOD = 2147483647;
    /** Pink/blue/cyan accents softened to sit beside authored colours and white. */
    private static final int[] PALETTE = {0xA8D8F5, 0x9BDDDD, 0xB4DFC5, 0xF2CCB0, 0xF1BCD1, 0xCFC4EF};

    private static final Pattern ASS = Pattern.compile("^&[hH]([0-9a-fA-F]+)&?$");
    private static final Pattern HASH3 = Pattern.compile("^#([0-9a-fA-F]{3})$");
    private static final Pattern HASH6 = Pattern.compile("^(?:#|0[xX])([0-9a-fA-F]{6})$");
    private static final Pattern RGB = Pattern.compile("^rgb\\(\\s*(\\d+)\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)\\s*\\)$");
    private static final Pattern BARE_HEX6 = Pattern.compile("^[0-9a-fA-F]{6}$");
    private static final Pattern DECIMAL = Pattern.compile("^\\d+$");

    private DanmakuColor() {
    }

    /** {@code true} for a finite integral colour inside the 24-bit range. */
    public static boolean valid(Integer value) {
        return value != null && value >= 0 && value <= WHITE;
    }

    public static Integer normalize(Object value) {
        return normalize(value, false);
    }

    /**
     * @param hexHint when set, a bare six digit token is read as hexadecimal even without
     *                {@code #} / {@code 0x} and without an alpha character
     *                (site extractors emit {@code "FF1964"} this way).
     */
    public static Integer normalize(Object value, boolean hexHint) {
        if (value == null) return null;
        if (value instanceof Number number) {
            int intValue = number.intValue();
            if (number.doubleValue() != intValue) return null;
            return valid(intValue) ? intValue : null;
        }
        if (!(value instanceof String raw)) return null;
        String s = raw.trim();
        if (s.isEmpty()) return null;

        Matcher ass = ASS.matcher(s);
        if (ass.matches()) {
            String body = ass.group(1);
            if (body.length() != 6 && body.length() != 8) return null;
            body = body.substring(body.length() - 6);
            // ASS stores BGR; the optional alpha byte must not override global opacity.
            return parseHex(body.substring(4, 6) + body.substring(2, 4) + body.substring(0, 2));
        }

        Matcher hash3 = HASH3.matcher(s);
        if (hash3.matches()) {
            String body = hash3.group(1);
            StringBuilder expanded = new StringBuilder(6);
            for (int i = 0; i < 3; i++) expanded.append(body.charAt(i)).append(body.charAt(i));
            return parseHex(expanded.toString());
        }

        Matcher hash6 = HASH6.matcher(s);
        if (hash6.matches()) return parseHex(hash6.group(1));

        Matcher rgb = RGB.matcher(s.toLowerCase());
        if (rgb.matches()) {
            int r = intOf(rgb.group(1));
            int g = intOf(rgb.group(2));
            int b = intOf(rgb.group(3));
            if (r > 255 || g > 255 || b > 255) return null;
            return r * 65536 + g * 256 + b;
        }

        if (hexHint || s.matches(".*[a-fA-F].*")) {
            return BARE_HEX6.matcher(s).matches() ? parseHex(s) : null;
        }

        if (!DECIMAL.matcher(s).matches()) return null;
        int decimal = intOf(s);
        return valid(decimal) ? decimal : null;
    }

    /** Deterministic accent for one comment, mirroring {@code supplement()} in color.lua. */
    public static final class Supplement {
        public final int rank;
        public final int color;

        Supplement(int rank, int color) {
            this.rank = rank;
            this.color = color;
        }
    }

    public static Supplement supplement(String key) {
        String value = key == null ? "" : key;
        long hash = 5381;
        byte[] bytes = value.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        for (byte b : bytes) hash = (hash * 33 + (b & 0xff)) % HASH_MOD;
        int rank = (int) ((hash % 4) * 25 + (hash / 24) % 25);
        int color = PALETTE[(int) ((hash / 4) % PALETTE.length)];
        return new Supplement(rank, color);
    }

    /** Clamped smart_color coverage percentage (25 by default, like the script). */
    public static int percentage(int value) {
        return Math.clamp(value, 0, 100);
    }

    public static int percentage(Object value) {
        Integer parsed = intOrNull(value);
        return parsed == null ? 25 : percentage(parsed);
    }

    /**
     * Resolves the colour a comment should be rendered with, preserving authored non-white
     * colours and falling back to the deterministic accent only for white/missing ones.
     */
    public static int resolve(Integer color, boolean enabled, int percent, String supplementKey) {
        Integer original = normalize(color);
        if (original != null && original != WHITE) return original;
        if (!enabled) return original == null ? WHITE : original;
        Supplement supplement = supplement(supplementKey);
        return supplement.rank < percentage(percent) ? supplement.color : WHITE;
    }

    /** Euclidean distance in RGB space, used by the duplicate merge tolerance. */
    public static double distance(int left, int right) {
        double r1 = (left / 65536) % 256;
        double g1 = (left / 256) % 256;
        double b1 = left % 256;
        double r2 = (right / 65536) % 256;
        double g2 = (right / 256) % 256;
        double b2 = right % 256;
        return Math.sqrt(Math.pow(r1 - r2, 2) + Math.pow(g1 - g2, 2) + Math.pow(b1 - b2, 2));
    }

    public static int toInt(String hex) {
        return Integer.parseInt(hex, 16);
    }

    private static Integer parseHex(String hex) {
        try {
            return Integer.parseInt(hex, 16);
        } catch (Exception e) {
            return null;
        }
    }

    private static int intOf(String value) {
        try {
            return Integer.parseInt(value);
        } catch (Exception e) {
            return Integer.MAX_VALUE;
        }
    }

    private static Integer intOrNull(Object value) {
        if (value == null) return null;
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (Exception e) {
            return null;
        }
    }
}
