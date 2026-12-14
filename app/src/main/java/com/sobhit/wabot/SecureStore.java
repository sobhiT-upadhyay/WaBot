package com.sobhit.wabot;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import android.util.Log;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Encrypts secrets (API keys) with an AES-GCM key held in Android Keystore.
 * Separates Keystore read errors (WABOT_KEYSTORE_READ_FAILED) from empty keys without
 * destroying ciphertext, and verifies read-back after explicit user saves (WABOT_KEYSTORE_WRITE_FAILED).
 */
final class SecureStore {
    private SecureStore() { }
    private static final String ALIAS = "wabot_secret_key";

    private static SecretKey key(boolean recreateIfMissing) throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (!ks.containsAlias(ALIAS)) {
            if (!recreateIfMissing) throw new IOException("WABOT_KEYSTORE_READ_FAILED: key alias missing");
            return generateNewKey();
        }
        try {
            SecretKey k = (SecretKey) ks.getKey(ALIAS, null);
            if (k == null) throw new IOException("WABOT_KEYSTORE_READ_FAILED: null keystore entry");
            return k;
        } catch (Exception e) {
            if (!recreateIfMissing) throw new IOException("WABOT_KEYSTORE_READ_FAILED: " + e.getMessage(), e);
            try { ks.deleteEntry(ALIAS); } catch (Exception ignored) { }
            return generateNewKey();
        }
    }

    private static SecretKey generateNewKey() throws Exception {
        KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        g.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build());
        return g.generateKey();
    }

    /** Strips CR/LF header-injection chars and validates explicit key saves with read-back. */
    static void put(Context c, String name, String value) throws IOException {
        if (value == null || value.trim().isEmpty()) {
            boolean ok = Prefs.sp(c).edit().remove("sec_" + name).commit();
            if (!ok) throw new IOException("WABOT_KEYSTORE_WRITE_FAILED: could not clear key");
            return;
        }
        String clean = value.replaceAll("[\\r\\n]", "").trim();
        if (clean.isEmpty()) throw new IOException("WABOT_KEYSTORE_WRITE_FAILED: empty API key");
        try {
            Cipher ci = Cipher.getInstance("AES/GCM/NoPadding");
            SecretKey sk;
            try {
                sk = key(true);
                ci.init(Cipher.ENCRYPT_MODE, sk);
            } catch (Exception first) {
                try {
                    KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
                    ks.load(null);
                    ks.deleteEntry(ALIAS);
                } catch (Exception ignored) { }
                sk = generateNewKey();
                ci = Cipher.getInstance("AES/GCM/NoPadding");
                ci.init(Cipher.ENCRYPT_MODE, sk);
            }
            byte[] iv = ci.getIV();
            byte[] ct = ci.doFinal(clean.getBytes(StandardCharsets.UTF_8));
            byte[] all = new byte[iv.length + ct.length];
            System.arraycopy(iv, 0, all, 0, iv.length);
            System.arraycopy(ct, 0, all, iv.length, ct.length);
            String enc = Base64.encodeToString(all, Base64.NO_WRAP);
            if (!Prefs.sp(c).edit().putString("sec_" + name, enc).commit()) {
                throw new IOException("WABOT_KEYSTORE_WRITE_FAILED: SharedPreferences commit failed");
            }
            String verify = getOrThrow(c, name);
            if (!clean.equals(verify)) {
                throw new IOException("WABOT_KEYSTORE_WRITE_FAILED: verification mismatch");
            }
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            Log.e("WaBot", "secure put failed", e);
            throw new IOException("WABOT_KEYSTORE_WRITE_FAILED: " + e.getMessage(), e);
        }
    }

    static boolean hasCiphertext(Context c, String name) {
        return !Prefs.sp(c).getString("sec_" + name, "").isEmpty();
    }

    static String getOrThrow(Context c, String name) throws IOException {
        String s = Prefs.sp(c).getString("sec_" + name, "");
        if (s.isEmpty()) return "";
        try {
            byte[] all = Base64.decode(s, Base64.NO_WRAP);
            if (all.length <= 12) throw new IOException("WABOT_KEYSTORE_READ_FAILED: corrupt secret blob");
            Cipher ci = Cipher.getInstance("AES/GCM/NoPadding");
            ci.init(Cipher.DECRYPT_MODE, key(false), new GCMParameterSpec(128, all, 0, 12));
            return new String(ci.doFinal(all, 12, all.length - 12), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            Log.e("WaBot", "secure get failed", e);
            throw new IOException("WABOT_KEYSTORE_READ_FAILED: " + e.getMessage(), e);
        }
    }

    static String get(Context c, String name) {
        try {
            return getOrThrow(c, name);
        } catch (Exception e) {
            return "";
        }
    }
}
