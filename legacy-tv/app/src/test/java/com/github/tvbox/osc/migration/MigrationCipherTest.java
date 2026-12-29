package com.github.tvbox.osc.migration;

import org.bouncycastle.crypto.generators.SCrypt;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.zip.GZIPInputStream;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.fail;

public class MigrationCipherTest {

    @Test
    public void roundTrip() throws Exception {
        byte[] plain = "PickTV Legacy migration".getBytes(StandardCharsets.UTF_8);
        char[] password = "legacy-password".toCharArray();
        byte[] encrypted = MigrationCipher.encrypt(plain, password);
        assertArrayEquals(plain, MigrationCipher.decrypt(encrypted, password));
    }

    @Test
    public void outputDecryptsWithCurrentJceWireFormat() throws Exception {
        byte[] plain = "wire-compatible".getBytes(StandardCharsets.UTF_8);
        byte[] encrypted = MigrationCipher.encrypt(plain, "compatibility".toCharArray());
        assertArrayEquals(plain, decryptWithJce(encrypted, "compatibility"));
    }

    @Test
    public void wrongPasswordAndCorruptionFailAuthentication() throws Exception {
        byte[] encrypted = MigrationCipher.encrypt("archive".getBytes(StandardCharsets.UTF_8), "correct-password".toCharArray());
        expectSecurityFailure(encrypted, "wrong-password");
        encrypted[encrypted.length - 1] ^= 1;
        expectSecurityFailure(encrypted, "correct-password");
    }

    @Test(expected = IllegalArgumentException.class)
    public void shortPasswordIsRejected() throws Exception {
        MigrationCipher.encrypt(new byte[0], "short".toCharArray());
    }

    private static void expectSecurityFailure(byte[] encrypted, String password) throws Exception {
        try {
            MigrationCipher.decrypt(encrypted, password.toCharArray());
            fail("Expected authentication failure");
        } catch (GeneralSecurityException expected) {
            assertFalse(expected.getMessage().isEmpty());
        }
    }

    private static byte[] decryptWithJce(byte[] file, String password) throws Exception {
        DataInputStream input = new DataInputStream(new ByteArrayInputStream(file));
        byte[] magic = new byte[8];
        input.readFully(magic);
        assertArrayEquals(new byte[]{'P', 'T', 'V', 'B', 'K', 'P', '2', 0}, magic);
        assertEquals(2, input.readUnsignedByte());
        assertEquals(32768, input.readInt());
        assertEquals(8, input.readInt());
        assertEquals(1, input.readInt());
        int saltLength = input.readUnsignedByte();
        int nonceLength = input.readUnsignedByte();
        byte[] salt = new byte[saltLength];
        byte[] nonce = new byte[nonceLength];
        input.readFully(salt);
        input.readFully(nonce);
        int headerLength = file.length - input.available();
        byte[] encrypted = new byte[input.available()];
        input.readFully(encrypted);
        byte[] source = password.getBytes(StandardCharsets.UTF_8);
        byte[] key = SCrypt.generate(source, salt, 32768, 8, 1, 32);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
        cipher.updateAAD(Arrays.copyOf(file, headerLength));
        byte[] compressed = cipher.doFinal(encrypted);
        Arrays.fill(key, (byte) 0);
        return gunzip(compressed);
    }

    private static byte[] gunzip(byte[] compressed) throws Exception {
        GZIPInputStream input = new GZIPInputStream(new ByteArrayInputStream(compressed));
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[256];
        int count;
        while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
        return output.toByteArray();
    }
}
