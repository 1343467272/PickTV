package com.github.tvbox.osc.migration;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;

import java.io.IOException;
import java.nio.charset.Charset;
import java.security.GeneralSecurityException;
import java.util.Arrays;

public final class MigrationFile {

    private static final Charset UTF_8 = Charset.forName("UTF-8");
    private static final Gson GSON = new Gson();

    private MigrationFile() {
    }

    public static byte[] encode(JsonObject archive, char[] password) throws IOException, GeneralSecurityException {
        validate(archive);
        return MigrationCipher.encrypt(GSON.toJson(archive).getBytes(UTF_8), password);
    }

    public static JsonObject decode(byte[] bytes, char[] password) throws IOException, GeneralSecurityException {
        byte[] json = MigrationCipher.decrypt(bytes, password);
        try {
            JsonObject archive = GSON.fromJson(new String(json, UTF_8), JsonObject.class);
            validate(archive);
            return archive;
        } catch (JsonParseException e) {
            throw new IOException("Migration archive is invalid", e);
        } finally {
            Arrays.fill(json, (byte) 0);
        }
    }

    static void validate(JsonObject archive) throws IOException {
        if (archive == null || integer(archive, "formatVersion", -1) != 2) throw new IOException("Unsupported migration archive");
        String[] arrays = {"configs", "sites", "lives", "favorites", "history", "tracks", "devices"};
        for (String name : arrays) {
            if (archive.has(name) && (!archive.get(name).isJsonArray() || archive.getAsJsonArray(name).size() > 20000)) {
                throw new IOException("Invalid " + name + " entries");
            }
        }
    }

    static int integer(JsonObject object, String key, int fallback) {
        try {
            return object.has(key) ? object.get(key).getAsInt() : fallback;
        } catch (RuntimeException e) {
            return fallback;
        }
    }
}
