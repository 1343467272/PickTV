package com.fongmi.android.tv.api.danmaku;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.zip.GZIPInputStream;
import java.util.zip.Inflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Pure-Java port of {@code uosc_danmaku/modules/inflate.lua}, used by the iQiyi extractor.
 *
 * <p>An iQiyi bullet segment ({@code *.z}) is a raw deflate, gzip, zlib or zip container depending
 * on the edge the request landed on, so the payload is sniffed by its magic bytes first. A body
 * that is none of them is returned unchanged, exactly like the script.
 */
public final class InflateUtil {

    private static final int MAX_OUTPUT = 16 * 1024 * 1024;

    private InflateUtil() {
    }

    /** Returns the decoded bytes, the original bytes when no container matched, or {@code null}. */
    public static byte[] decompress(byte[] data) {
        if (data == null || data.length == 0) return data;
        int b1 = data[0] & 0xff;
        int b2 = data.length > 1 ? data[1] & 0xff : 0;
        if (b1 == 0x50 && b2 == 0x4b) return unzipFirst(data);
        if (b1 == 0x1f && b2 == 0x8b) return gunzip(data);
        if (data.length > 6 && ((b1 << 8) + b2) % 31 == 0) return inflateZlib(data);
        return data;
    }

    private static byte[] gunzip(byte[] data) {
        try (GZIPInputStream input = new GZIPInputStream(new ByteArrayInputStream(data))) {
            return readBounded(input);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * zlib: two header bytes, then deflate, then a four byte checksum. A complete stream is tried
     * first (Inflater understands the wrapper), then the trimmed deflate window the script uses, so
     * both well formed and header/trailer-trimmed mirrors decode.
     */
    private static byte[] inflateZlib(byte[] data) {
        byte[] full = inflateBytes(false, data, 0, data.length);
        if (full != null) return full;
        if (data.length > 6) return inflateBytes(false, data, 2, data.length - 6);
        return null;
    }

    private static byte[] inflateBytes(boolean raw, byte[] data, int offset, int length) {
        Inflater inflater = new Inflater(raw);
        try {
            inflater.setInput(data, offset, Math.max(0, length));
            return inflate(inflater);
        } catch (Exception e) {
            return null;
        } finally {
            inflater.end();
        }
    }

    private static byte[] unzipFirst(byte[] data) {
        try (ZipInputStream input = new ZipInputStream(new ByteArrayInputStream(data))) {
            ZipEntry entry = input.getNextEntry();
            if (entry == null) return null;
            return readBounded(input);
        } catch (Exception e) {
            return null;
        }
    }

    private static byte[] inflate(Inflater inflater) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream(Math.max(64, inflater.getRemaining()));
        byte[] buffer = new byte[16384];
        while (!inflater.finished()) {
            int read = inflater.inflate(buffer);
            if (read == 0) {
                if (inflater.needsInput() || inflater.needsDictionary()) break;
                continue;
            }
            if (output.size() + read > MAX_OUTPUT) return null;
            output.write(buffer, 0, read);
        }
        return output.toByteArray();
    }

    private static byte[] readBounded(java.io.InputStream input) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[16384];
        int read;
        while ((read = input.read(buffer)) != -1) {
            if (output.size() + read > MAX_OUTPUT) return null;
            output.write(buffer, 0, read);
        }
        return output.toByteArray();
    }
}
