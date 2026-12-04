package io.persamplex.agent;

import java.util.Base64;
import org.json.JSONObject;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

final class Wire {
    static final byte[] INFO = bytes("desktop-hub-v1");
    static byte[] bytes(String s) { return s.getBytes(StandardCharsets.UTF_8); }
    static String encode(byte[] b) { return Base64.getUrlEncoder().encodeToString(b); }
    static byte[] decode(String s) { return Base64.getUrlDecoder().decode(s); }
    static byte[] hmac(byte[] key, byte[]... data) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        for (byte[] part : data) mac.update(part);
        return mac.doFinal();
    }
    static byte[] proof(byte[] key, String side, byte[] transcript) throws Exception {
        return hmac(key, bytes(side), new byte[1], transcript);
    }
    final byte[] tx, rx;
    long sent, received;
    Wire(byte[] key, byte[] transcript) throws Exception {
        byte[] prk = hmac(MessageDigest.getInstance("SHA-256").digest(transcript), key);
        tx = hmac(prk, INFO, new byte[]{1});
        rx = hmac(prk, tx, INFO, new byte[]{2});
    }
    byte[] crypt(int mode, byte[] key, long count, byte[] data) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, new SecretKeySpec(key, "AES"),
            new GCMParameterSpec(128, ByteBuffer.allocate(12).putInt(0).putLong(count).array()));
        cipher.updateAAD(INFO);
        return cipher.doFinal(data);
    }
    String seal(JSONObject data) throws Exception {
        return encode(crypt(Cipher.ENCRYPT_MODE, tx, sent++, bytes(data.toString())));
    }
    JSONObject open(String data) throws Exception {
        return new JSONObject(new String(crypt(Cipher.DECRYPT_MODE, rx, received++, decode(data)), StandardCharsets.UTF_8));
    }
}
