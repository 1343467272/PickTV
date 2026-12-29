package com.fongmi.android.tv.migration;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import com.github.catvod.utils.Prefers;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

final class MigrationSecretStore {
    private static final String ALIAS = "picktv_migration_secrets";
    private MigrationSecretStore() {}
    static void put(Context c, String key, String value) {
        try { Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE, getKey());
            Prefers.put(key, "enc:" + Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP) + ":" + Base64.encodeToString(cipher.doFinal(value.getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP));
        } catch (Exception e) { Prefers.remove(key); }
    }
    static String get(Context c, String key) {
        String v = Prefers.getString(key); if (!v.startsWith("enc:")) return "";
        try { String[] p = v.substring(4).split(":", 2); Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.DECRYPT_MODE, getKey(), new GCMParameterSpec(128, Base64.decode(p[0], Base64.NO_WRAP))); return new String(cipher.doFinal(Base64.decode(p[1], Base64.NO_WRAP)), StandardCharsets.UTF_8); } catch (Exception e) { return ""; }
    }
    private static SecretKey getKey() throws Exception { KeyStore s = KeyStore.getInstance("AndroidKeyStore"); s.load(null); KeyStore.Entry e = s.getEntry(ALIAS, null); if (e instanceof KeyStore.SecretKeyEntry sk) return sk.getSecretKey(); KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore"); g.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build()); return g.generateKey(); }
}
