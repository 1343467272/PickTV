package com.fongmi.android.tv.api.danmaku;

import java.nio.charset.StandardCharsets;

/**
 * Minimal standard Base64 codec.
 *
 * <p>The danmaku sources need Base64 for the Youku request signature and for the TMDB API key.
 * {@code java.util.Base64} is API 26+ and {@code android.util.Base64} is not available to JVM unit
 * tests, so the pure source layer carries its own small implementation.
 */
public final class DanmakuBase64 {

    private static final char[] ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();
    private static final int[] LOOKUP = new int[128];

    static {
        java.util.Arrays.fill(LOOKUP, -1);
        for (int i = 0; i < ALPHABET.length; i++) LOOKUP[ALPHABET[i]] = i;
    }

    private DanmakuBase64() {
    }

    public static String encode(String text) {
        return encode(text == null ? new byte[0] : text.getBytes(StandardCharsets.UTF_8));
    }

    public static String encode(byte[] data) {
        if (data == null || data.length == 0) return "";
        StringBuilder builder = new StringBuilder(((data.length + 2) / 3) * 4);
        for (int i = 0; i < data.length; i += 3) {
            int b0 = data[i] & 0xff;
            int b1 = i + 1 < data.length ? data[i + 1] & 0xff : 0;
            int b2 = i + 2 < data.length ? data[i + 2] & 0xff : 0;
            builder.append(ALPHABET[b0 >> 2]);
            builder.append(ALPHABET[((b0 & 0x03) << 4) | (b1 >> 4)]);
            builder.append(i + 1 < data.length ? ALPHABET[((b1 & 0x0f) << 2) | (b2 >> 6)] : '=');
            builder.append(i + 2 < data.length ? ALPHABET[b2 & 0x3f] : '=');
        }
        return builder.toString();
    }

    public static byte[] decode(String text) {
        if (text == null) return new byte[0];
        java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream(text.length());
        int buffer = 0;
        int bits = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '=') break;
            if (c >= LOOKUP.length || LOOKUP[c] < 0) continue;
            buffer = (buffer << 6) | LOOKUP[c];
            bits += 6;
            if (bits >= 8) {
                bits -= 8;
                output.write((buffer >> bits) & 0xff);
            }
        }
        return output.toByteArray();
    }

    public static String decodeToString(String text) {
        return new String(decode(text), StandardCharsets.UTF_8);
    }
}
