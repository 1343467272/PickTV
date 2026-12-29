package com.fongmi.android.tv.migration;

import org.bouncycastle.crypto.generators.SCrypt;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

public final class MigrationCipher {

    public static final int MAX_FILE_BYTES = 32 * 1024 * 1024;
    public static final int MAX_ARCHIVE_BYTES = 64 * 1024 * 1024;
    static final int SCRYPT_N = 32768;
    static final int SCRYPT_R = 8;
    static final int SCRYPT_P = 1;
    private static final byte[] MAGIC = {'P', 'T', 'V', 'B', 'K', 'P', '2', 0};
    private static final int VERSION = 2;
    private static final int SALT_BYTES = 16;
    private static final int NONCE_BYTES = 12;

    private MigrationCipher() {
    }

    public static byte[] encrypt(byte[] plain, char[] password) throws IOException, GeneralSecurityException {
        validatePassword(password);
        if (plain == null || plain.length > MAX_ARCHIVE_BYTES) throw new IOException("Migration archive is too large");
        byte[] compressed = gzip(plain);
        byte[] salt = random(SALT_BYTES);
        byte[] nonce = random(NONCE_BYTES);
        byte[] header = header(salt, nonce);
        byte[] key = derive(password, salt);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
            cipher.updateAAD(header);
            byte[] encrypted = cipher.doFinal(compressed);
            if (header.length + encrypted.length > MAX_FILE_BYTES) throw new IOException("Migration file is too large");
            ByteArrayOutputStream output = new ByteArrayOutputStream(header.length + encrypted.length);
            output.write(header);
            output.write(encrypted);
            return output.toByteArray();
        } finally {
            Arrays.fill(key, (byte) 0);
            Arrays.fill(compressed, (byte) 0);
        }
    }

    public static byte[] decrypt(byte[] file, char[] password) throws IOException, GeneralSecurityException {
        validatePassword(password);
        if (file == null || file.length > MAX_FILE_BYTES) throw new IOException("Migration file is too large");
        DataInputStream input = new DataInputStream(new ByteArrayInputStream(file));
        byte[] magic = input.readNBytes(MAGIC.length);
        if (!Arrays.equals(MAGIC, magic)) throw new IOException("Not a PickTV migration file");
        int version = input.readUnsignedByte();
        int n = input.readInt();
        int r = input.readInt();
        int p = input.readInt();
        int saltLength = input.readUnsignedByte();
        int nonceLength = input.readUnsignedByte();
        if (version != VERSION || n != SCRYPT_N || r != SCRYPT_R || p != SCRYPT_P || saltLength != SALT_BYTES || nonceLength != NONCE_BYTES) {
            throw new IOException("Unsupported migration format");
        }
        byte[] salt = input.readNBytes(saltLength);
        byte[] nonce = input.readNBytes(nonceLength);
        int headerLength = file.length - input.available();
        byte[] encrypted = input.readAllBytes();
        if (encrypted.length < 16) throw new IOException("Migration file is truncated");
        byte[] key = derive(password, salt);
        byte[] compressed = null;
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
            cipher.updateAAD(Arrays.copyOf(file, headerLength));
            compressed = cipher.doFinal(encrypted);
            return gunzip(compressed);
        } catch (AEADBadTagException e) {
            throw new GeneralSecurityException("Password is incorrect or the file was modified", e);
        } finally {
            Arrays.fill(key, (byte) 0);
            if (compressed != null) Arrays.fill(compressed, (byte) 0);
        }
    }

    private static byte[] header(byte[] salt, byte[] nonce) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream output = new DataOutputStream(bytes);
        output.write(MAGIC);
        output.writeByte(VERSION);
        output.writeInt(SCRYPT_N);
        output.writeInt(SCRYPT_R);
        output.writeInt(SCRYPT_P);
        output.writeByte(salt.length);
        output.writeByte(nonce.length);
        output.write(salt);
        output.write(nonce);
        output.flush();
        return bytes.toByteArray();
    }

    private static byte[] derive(char[] password, byte[] salt) {
        byte[] source = new String(password).getBytes(StandardCharsets.UTF_8);
        try {
            return SCrypt.generate(source, salt, SCRYPT_N, SCRYPT_R, SCRYPT_P, 32);
        } finally {
            Arrays.fill(source, (byte) 0);
        }
    }

    private static void validatePassword(char[] password) {
        if (password == null || password.length < 8) throw new IllegalArgumentException("Migration password must contain at least 8 characters");
    }

    private static byte[] gzip(byte[] input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(output)) {
            gzip.write(input);
        }
        return output.toByteArray();
    }

    private static byte[] gunzip(byte[] input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(input))) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = gzip.read(buffer)) != -1) {
                if (output.size() + count > MAX_ARCHIVE_BYTES) throw new IOException("Migration archive is too large");
                output.write(buffer, 0, count);
            }
        }
        return output.toByteArray();
    }

    private static byte[] random(int size) {
        byte[] value = new byte[size];
        new SecureRandom().nextBytes(value);
        return value;
    }
}
