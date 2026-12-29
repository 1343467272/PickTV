package com.fongmi.android.tv.migration;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.bean.Backup;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.zip.GZIPInputStream;

public final class MigrationFile {

    private MigrationFile() {
    }

    public static byte[] encode(MigrationArchiveV2 archive, char[] password) throws IOException, GeneralSecurityException {
        MigrationStore.validate(archive);
        return MigrationCipher.encrypt(App.gson().toJson(archive).getBytes(StandardCharsets.UTF_8), password);
    }

    public static Decoded decode(byte[] bytes, char[] password) throws IOException, GeneralSecurityException {
        if (isLegacy(bytes)) return new Decoded(fromLegacy(bytes), true);
        byte[] json = MigrationCipher.decrypt(bytes, password);
        try {
            MigrationArchiveV2 archive = App.gson().fromJson(new String(json, StandardCharsets.UTF_8), MigrationArchiveV2.class);
            MigrationStore.validate(archive);
            return new Decoded(archive, false);
        } catch (RuntimeException e) {
            throw new IOException("Migration archive is invalid", e);
        } finally {
            Arrays.fill(json, (byte) 0);
        }
    }

    public static boolean isLegacy(byte[] bytes) {
        return bytes != null && bytes.length > 2 && (bytes[0] & 0xff) == 0x1f && (bytes[1] & 0xff) == 0x8b;
    }

    private static MigrationArchiveV2 fromLegacy(byte[] bytes) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(bytes))) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = gzip.read(buffer)) != -1) {
                if (output.size() + count > MigrationCipher.MAX_ARCHIVE_BYTES) throw new IOException("Legacy backup is too large");
                output.write(buffer, 0, count);
            }
        }
        Backup backup = Backup.objectFrom(new String(output.toByteArray(), StandardCharsets.UTF_8));
        if (backup.getConfig().isEmpty()) throw new IOException("Legacy backup is invalid");
        MigrationArchiveV2 archive = new MigrationArchiveV2();
        archive.appVersion = "legacy";
        archive.exportedAt = 0;
        archive.configs = backup.getConfig();
        archive.sites = backup.getSite();
        archive.lives = backup.getLive();
        archive.favorites = backup.getKeep();
        archive.history = backup.getHistory();
        archive.preferences = new LinkedHashMap<>(backup.getPrefers());
        archive.selection.sources = true;
        archive.selection.favorites = !archive.favorites.isEmpty();
        archive.selection.history = !archive.history.isEmpty();
        archive.selection.preferences = !archive.preferences.isEmpty();
        return archive;
    }

    public record Decoded(MigrationArchiveV2 archive, boolean legacy) {
    }
}
