package com.examsystem.common.storage;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.CipherOutputStream;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.Optional;

@Component
@Primary
public class EncryptedFileStore implements FileStore {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int NONCE_SIZE = 12;
    private final FileStore objects;
    private final SecretKeySpec key;

    public EncryptedFileStore(@Qualifier("objectStore") FileStore objects, Environment environment,
                              @Value("${EXAM_STORAGE_KEY:}") String encodedKey) {
        this.objects = objects;
        byte[] data = Base64.getDecoder().decode(encodedKey.trim());
        String[] profiles = environment.getActiveProfiles();
        boolean development = profiles.length > 0 && Arrays.stream(profiles)
                .allMatch(p -> "test".equals(p) || "local".equals(p));
        if (data.length != 32 && !(data.length == 0 && development)) {
            throw new IllegalStateException("EXAM_STORAGE_KEY must contain 32 base64-encoded bytes");
        }
        key = data.length == 0 ? null : new SecretKeySpec(data, "AES");
    }

    @Override
    public void write(String fileKey, ContentWriter writer) {
        if (key == null) {
            objects.write(fileKey, writer);
            return;
        }
        objects.write(fileKey, out -> {
            byte[] nonce = new byte[NONCE_SIZE];
            RANDOM.nextBytes(nonce);
            out.write(nonce);
            try (var encrypted = new CipherOutputStream(out, cipher(Cipher.ENCRYPT_MODE, nonce, fileKey))) {
                writer.writeTo(encrypted);
            }
        });
    }

    @Override
    public Optional<Resource> read(String fileKey) {
        var resource = objects.read(fileKey);
        if (key == null) return resource;
        return resource.map(source -> {
            // Verify the tag before handing any part of the file to a download response.
            try (var in = source.getInputStream()) {
                byte[] nonce = in.readNBytes(NONCE_SIZE);
                if (nonce.length != NONCE_SIZE) throw new IOException("Truncated object");
                return new ByteArrayResource(cipher(Cipher.DECRYPT_MODE, nonce, fileKey).doFinal(in.readAllBytes()));
            } catch (GeneralSecurityException | IOException e) {
                throw new IllegalStateException("Failed to authenticate stored file", e);
            }
        });
    }

    @Override
    public void delete(String fileKey) {
        objects.delete(fileKey);
    }

    private Cipher cipher(int mode, byte[] nonce, String fileKey) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, key, new GCMParameterSpec(128, nonce));
            cipher.updateAAD(fileKey.getBytes(StandardCharsets.UTF_8));
            return cipher;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Cannot initialize object encryption", e);
        }
    }
}
