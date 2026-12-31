package com.examsystem.common.protection;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;

import static java.nio.charset.StandardCharsets.UTF_8;

/** A random IV for each write. Only the independent phone index supports equality lookups. */
@Component
public final class FieldCipher {
    private static final String PREFIX = "enc:v1:";
    private static final int IV_BYTES = 12;
    private final SecureRandom random = new SecureRandom();
    private final SecretKeySpec encryptionKey;
    private final SecretKeySpec indexKey;

    public FieldCipher(Environment environment, @Value("${EXAM_FIELD_KEY:}") String encoded) {
        String[] profiles = environment.getActiveProfiles();
        boolean development = profiles.length > 0 && Arrays.stream(profiles)
                .allMatch(profile -> profile.equals("local") || profile.equals("test"));
        String sms = environment.getProperty("EXAM_SMS_HMAC_KEY", "").trim();
        String storage = environment.getProperty("EXAM_STORAGE_KEY", "").trim();
        if (sameKey(encoded.trim(), sms) || sameKey(encoded.trim(), storage) || sameKey(storage, sms)) {
            throw new IllegalStateException("Use distinct keys for field encryption, object storage and SMS");
        }
        if (development && encoded.isBlank()) {
            encryptionKey = null;
            indexKey = null;
            return;
        }
        byte[] key = Base64.getDecoder().decode(encoded.trim());
        if (key.length != 32) {
            throw new IllegalStateException("EXAM_FIELD_KEY must contain 32 base64-encoded bytes");
        }
        encryptionKey = new SecretKeySpec(key, "AES");
        // The configured key is random, not a user password. Derive a separate key for the stable index.
        PBEKeySpec indexSpec = new PBEKeySpec(Base64.getEncoder().encodeToString(key).toCharArray(),
                "exam/employee-phone-index/v1".getBytes(UTF_8), 120_000, 256);
        try {
            byte[] index = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(indexSpec).getEncoded();
            indexKey = new SecretKeySpec(index, "HmacSHA256");
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Cannot initialize the phone index", ex);
        } finally {
            indexSpec.clearPassword();
            Arrays.fill(key, (byte) 0);
        }
    }

    private static boolean sameKey(String one, String other) {
        return !one.isEmpty() && !other.isEmpty()
                && java.security.MessageDigest.isEqual(Base64.getDecoder().decode(one), Base64.getDecoder().decode(other));
    }

    boolean enabled() {
        return encryptionKey != null;
    }

    public String phoneIndex(String phone) {
        if (phone == null || !enabled()) return phone;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(indexKey);
            return HexFormat.of().formatHex(mac.doFinal(phone.getBytes(UTF_8)));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Cannot index phone", ex);
        }
    }

    String encrypt(String column, String value) {
        if (value == null || !enabled()) return value;
        try {
            byte[] iv = new byte[IV_BYTES];
            random.nextBytes(iv);
            byte[] ciphertext = cipher(Cipher.ENCRYPT_MODE, column, iv).doFinal(value.getBytes(UTF_8));
            byte[] envelope = ByteBuffer.allocate(IV_BYTES + ciphertext.length).put(iv).put(ciphertext).array();
            return PREFIX + Base64.getEncoder().encodeToString(envelope);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Cannot encrypt " + column, ex);
        }
    }

    String decrypt(String column, String value) {
        if (value == null || !enabled()) return value;
        if (!value.startsWith(PREFIX)) throw new IllegalStateException("Unprotected value in " + column);
        try {
            byte[] envelope = Base64.getDecoder().decode(value.substring(PREFIX.length()));
            if (envelope.length < IV_BYTES + 16) throw new IllegalArgumentException();
            Cipher cipher = cipher(Cipher.DECRYPT_MODE, column, Arrays.copyOf(envelope, IV_BYTES));
            return new String(cipher.doFinal(envelope, IV_BYTES, envelope.length - IV_BYTES), UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException ex) {
            throw new IllegalStateException("Cannot authenticate " + column);
        }
    }

    private Cipher cipher(int mode, String column, byte[] iv) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, encryptionKey, new GCMParameterSpec(128, iv));
        cipher.updateAAD((PREFIX + column).getBytes(UTF_8));
        return cipher;
    }
}
