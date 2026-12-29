package com.github.tvbox.osc.migration;

import org.bouncycastle.crypto.InvalidCipherTextException;
import org.bouncycastle.crypto.engines.AESEngine;
import org.bouncycastle.crypto.generators.SCrypt;
import org.bouncycastle.crypto.modes.GCMBlockCipher;
import org.bouncycastle.crypto.params.AEADParameters;
import org.bouncycastle.crypto.params.KeyParameter;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.Charset;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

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
    private static final Charset UTF_8 = Charset.forName("UTF-8");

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
            byte[] encrypted;
            try {
                encrypted = crypt(true, compressed, key, nonce, header);
            } catch (InvalidCipherTextException e) {
                throw new GeneralSecurityException("Unable to encrypt migration archive", e);
            }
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
        byte[] magic = readExactly(input, MAGIC.length);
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
        byte[] salt = readExactly(input, saltLength);
        byte[] nonce = readExactly(input, nonceLength);
        int headerLength = file.length - input.available();
        byte[] encrypted = readExactly(input, input.available());
        if (encrypted.length < 16) throw new IOException("Migration file is truncated");
        byte[] key = derive(password, salt);
        byte[] compressed = null;
        try {
            compressed = crypt(false, encrypted, key, nonce, Arrays.copyOf(file, headerLength));
            return gunzip(compressed);
        } catch (InvalidCipherTextException e) {
            throw new GeneralSecurityException("Password is incorrect or the file was modified", e);
        } finally {
            Arrays.fill(key, (byte) 0);
            if (compressed != null) Arrays.fill(compressed, (byte) 0);
        }
    }

    private static byte[] crypt(boolean encrypt, byte[] input, byte[] key, byte[] nonce, byte[] aad) throws InvalidCipherTextException {
        GCMBlockCipher cipher = new GCMBlockCipher(new AESEngine());
        cipher.init(encrypt, new AEADParameters(new KeyParameter(key), 128, nonce, aad));
        byte[] output = new byte[cipher.getOutputSize(input.length)];
        int length = cipher.processBytes(input, 0, input.length, output, 0);
        length += cipher.doFinal(output, length);
        return length == output.length ? output : Arrays.copyOf(output, length);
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
        byte[] source = new String(password).getBytes(UTF_8);
        try {
            return SCrypt.generate(source, salt, SCRYPT_N, SCRYPT_R, SCRYPT_P, 32);
        } finally {
            Arrays.fill(source, (byte) 0);
        }
    }

    private static void validatePassword(char[] password) {
        if (password == null || password.length < 8) throw new IllegalArgumentException("Migration password must contain at least 8 characters");
    }

    private static byte[] readExactly(DataInputStream input, int size) throws IOException {
        byte[] value = new byte[size];
        try {
            input.readFully(value);
        } catch (EOFException e) {
            throw new IOException("Migration file is truncated", e);
        }
        return value;
    }

    private static byte[] gzip(byte[] input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        GZIPOutputStream gzip = new GZIPOutputStream(output);
        gzip.write(input);
        gzip.close();
        return output.toByteArray();
    }

    private static byte[] gunzip(byte[] input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(input));
        byte[] buffer = new byte[8192];
        int count;
        while ((count = gzip.read(buffer)) != -1) {
            if (output.size() + count > MAX_ARCHIVE_BYTES) throw new IOException("Migration archive is too large");
            output.write(buffer, 0, count);
        }
        gzip.close();
        return output.toByteArray();
    }

    private static byte[] random(int size) {
        byte[] value = new byte[size];
        new SecureRandom().nextBytes(value);
        return value;
    }
}
