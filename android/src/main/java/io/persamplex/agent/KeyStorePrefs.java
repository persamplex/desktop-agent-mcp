package io.persamplex.agent;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

final class KeyStorePrefs {
    static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("agent", Context.MODE_PRIVATE);
    }
    private static SecretKey secret(boolean create) throws Exception {
        KeyStore keys = KeyStore.getInstance("AndroidKeyStore");
        keys.load(null);
        String alias = "hub-credential";
        SecretKey key = (SecretKey) keys.getKey(alias, null);
        if (key != null || !create) return key;
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return generator.generateKey();
    }
    static void save(Context context, String input) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, secret(true));
        prefs(context).edit().putString("key", Wire.encode(cipher.getIV()) + "." + Wire.encode(cipher.doFinal(Wire.bytes(input)))).apply();
    }
    static String load(Context context) {
        try {
            String[] parts = prefs(context).getString("key", "").split("\\.");
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, secret(false), new GCMParameterSpec(128, Wire.decode(parts[0])));
            return new String(cipher.doFinal(Wire.decode(parts[1])), StandardCharsets.UTF_8);
        } catch (Exception error) { return ""; }
    }
}
