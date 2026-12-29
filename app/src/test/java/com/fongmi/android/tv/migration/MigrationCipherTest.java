package com.fongmi.android.tv.migration;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

import com.google.gson.Gson;
import com.google.gson.annotations.SerializedName;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class MigrationCipherTest {

    @Test
    public void encryptedArchiveRoundTripsWithoutPlaintext() throws Exception {
        byte[] plain = "sensitive-cookie-and-token".getBytes(StandardCharsets.UTF_8);
        char[] password = "correct horse battery".toCharArray();

        byte[] encrypted = MigrationCipher.encrypt(plain, password);

        assertFalse(new String(encrypted, StandardCharsets.ISO_8859_1).contains("sensitive-cookie-and-token"));
        assertArrayEquals(plain, MigrationCipher.decrypt(encrypted, password));
    }

    @Test
    public void wrongPasswordDoesNotReturnData() throws Exception {
        byte[] encrypted = MigrationCipher.encrypt("archive".getBytes(StandardCharsets.UTF_8), "password-one".toCharArray());
        try {
            MigrationCipher.decrypt(encrypted, "password-two".toCharArray());
            fail("Expected authentication failure");
        } catch (GeneralSecurityException expected) {
            // Authentication failure is the expected result.
        }
    }

    @Test
    public void tamperedCiphertextDoesNotReturnData() throws Exception {
        char[] password = "password-one".toCharArray();
        byte[] encrypted = MigrationCipher.encrypt("archive".getBytes(StandardCharsets.UTF_8), password);
        encrypted[encrypted.length - 1] ^= 1;
        try {
            MigrationCipher.decrypt(encrypted, password);
            fail("Expected authentication failure");
        } catch (GeneralSecurityException expected) {
            // Authentication failure is the expected result.
        }
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsShortPassword() throws Exception {
        MigrationCipher.encrypt(new byte[0], "short".toCharArray());
    }

    @Test
    public void everyMigrationDtoFieldHasStableSerializedName() {
        Class<?>[] types = {
                MigrationArchiveV2.class,
                MigrationArchiveV2.WatchPartySecrets.class,
                MigrationSelection.class,
        };
        for (Class<?> type : types) {
            for (Field field : type.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) || field.isSynthetic()) continue;
                SerializedName annotation = field.getAnnotation(SerializedName.class);
                assertNotNull(type.getSimpleName() + "." + field.getName(), annotation);
                assertEquals(field.getName(), annotation.value());
            }
        }
    }

    @Test
    public void watchPartyMigrationOmitsRemovedP2PSettings() {
        MigrationArchiveV2.WatchPartySecrets secrets = new MigrationArchiveV2.WatchPartySecrets();
        secrets.server = "https://party.example.com";
        secrets.nickname = "Tester";
        secrets.createKey = "create-secret";

        String json = new Gson().toJson(secrets);

        assertFalse(json.contains("coordinator"));
        assertFalse(json.contains("coordinatorCreateKey"));
    }

    @Test
    public void legacyWatchPartyMigrationIgnoresRemovedP2PSettings() {
        String json = "{\"server\":\"https://party.example.com\",\"nickname\":\"Tester\","
                + "\"createKey\":\"create-secret\",\"coordinator\":\"https://old.example.com\","
                + "\"coordinatorCreateKey\":\"old-secret\"}";

        MigrationArchiveV2.WatchPartySecrets secrets = new Gson().fromJson(json, MigrationArchiveV2.WatchPartySecrets.class);

        assertEquals("https://party.example.com", secrets.server);
        assertEquals("Tester", secrets.nickname);
        assertEquals("create-secret", secrets.createKey);
        assertTrue(secrets.chatPopups);
    }
}
