package com.voicelink.poc;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Stores only role-specific credentials; never stores consent or audio. */
final class DeviceCredentials {
    private final SharedPreferences prefs;
    private static final String STORE = "AndroidKeyStore";
    private static final String PREFIX = "VoiceLink.v2.";

    DeviceCredentials(Context context) {
        prefs = context.getApplicationContext().getSharedPreferences("device_setup", Context.MODE_PRIVATE);
    }

    String lastRole() {
        return SessionConfig.RX.equals(prefs.getString("role", "")) ? SessionConfig.RX : SessionConfig.TX;
    }

    void setLastRole(String role) {
        validate(role);
        prefs.edit().putString("role", role).apply();
    }

    boolean hasSaved(String role) {
        validate(role);
        return prefs.contains(PREFIX + role);
    }

    synchronized String load(String role) throws GeneralSecurityException {
        validate(role);
        String data = prefs.getString(PREFIX + role, null);
        if (data == null) return null;
        try {
            byte[] packed = Base64.decode(data, Base64.NO_WRAP);
            if (packed.length < 12 + 16) throw new GeneralSecurityException("Invalid stored credential");
            SecretKey key = getKey(role, false);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, packed, 0, 12));
            cipher.updateAAD(aad(role));
            String token = new String(cipher.doFinal(packed, 12, packed.length - 12), StandardCharsets.UTF_8);
            if (!SessionConfig.validToken(token)) throw new GeneralSecurityException("Invalid stored credential");
            return token;
        } catch (Exception e) {
            throw new GeneralSecurityException("Saved credential unavailable", e);
        }
    }

    /** Call only after the relay has accepted the supplied credential. */
    synchronized boolean save(String role, String token) {
        validate(role);
        if (!SessionConfig.validToken(token)) return false;
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, getKey(role, true));
            cipher.updateAAD(aad(role));
            byte[] iv = cipher.getIV();
            if (iv.length != 12) return false;
            byte[] encrypted = cipher.doFinal(token.getBytes(StandardCharsets.UTF_8));
            byte[] packed = new byte[iv.length + encrypted.length];
            System.arraycopy(iv, 0, packed, 0, iv.length);
            System.arraycopy(encrypted, 0, packed, iv.length, encrypted.length);
            return prefs.edit().putString(PREFIX + role, Base64.encodeToString(packed, Base64.NO_WRAP)).commit();
        } catch (Exception e) {
            return false;
        }
    }

    synchronized boolean forget(String role) {
        validate(role);
        boolean removed = prefs.edit().remove(PREFIX + role).commit();
        try {
            KeyStore store = KeyStore.getInstance(STORE);
            store.load(null);
            store.deleteEntry(PREFIX + role);
        } catch (Exception ignored) {
            // Removing ciphertext is sufficient to make the credential unavailable to the app.
        }
        return removed;
    }

    private static SecretKey getKey(String role, boolean create) throws Exception {
        KeyStore store = KeyStore.getInstance(STORE);
        store.load(null);
        String alias = PREFIX + role;
        java.security.Key existing = store.getKey(alias, null);
        if (existing instanceof SecretKey) return (SecretKey) existing;
        if (!create) throw new GeneralSecurityException("Missing credential key");
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE);
        generator.init(new KeyGenParameterSpec.Builder(alias,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build());
        return generator.generateKey();
    }

    private static byte[] aad(String role) {
        return (SessionConfig.DEFAULT_RELAY + "|" + role).getBytes(StandardCharsets.UTF_8);
    }

    private static void validate(String role) {
        if (!SessionConfig.TX.equals(role) && !SessionConfig.RX.equals(role))
            throw new IllegalArgumentException("Invalid device role");
    }
}
