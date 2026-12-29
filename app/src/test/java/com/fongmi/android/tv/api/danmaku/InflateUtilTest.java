package com.fongmi.android.tv.api.danmaku;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public class InflateUtilTest {

    private static final String PAYLOAD = "<bulletInfo><content>hi</content></bulletInfo>";

    @Test
    public void passesPlainBodiesThrough() {
        byte[] raw = PAYLOAD.getBytes(StandardCharsets.UTF_8);
        assertEquals(PAYLOAD, new String(InflateUtil.decompress(raw), StandardCharsets.UTF_8));
    }

    @Test
    public void decodesGzip() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(out)) {
            gzip.write(PAYLOAD.getBytes(StandardCharsets.UTF_8));
        }
        assertEquals(PAYLOAD, new String(InflateUtil.decompress(out.toByteArray()), StandardCharsets.UTF_8));
    }

    @Test
    public void decodesZlib() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (DeflaterOutputStream deflater = new DeflaterOutputStream(out, new Deflater())) {
            deflater.write(PAYLOAD.getBytes(StandardCharsets.UTF_8));
        }
        assertEquals(PAYLOAD, new String(InflateUtil.decompress(out.toByteArray()), StandardCharsets.UTF_8));
    }

    @Test
    public void decodesTheFirstZipEntry() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("bullet.xml"));
            zip.write(PAYLOAD.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        assertEquals(PAYLOAD, new String(InflateUtil.decompress(out.toByteArray()), StandardCharsets.UTF_8));
    }

    @Test
    public void truncationDegradesToNullInsteadOfThrowing() {
        byte[] truncated = new byte[]{(byte) 0x1f, (byte) 0x8b, 8, 0, 0, 0, 0, 0, 0, 3};
        assertNull(InflateUtil.decompress(truncated));
        assertTrue(InflateUtil.decompress(new byte[0]).length == 0);
        assertNull(InflateUtil.decompress(null));
    }
}
