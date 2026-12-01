package com.buscard.backend.security;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.EnumSet;
import java.util.Set;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * AES-256-GCM sealing of secrets at rest. The master key comes from {@code BUSCARD_MASTER_KEY} (base64, 32 bytes);
 * otherwise it is generated once into an owner-only file.
 */
@Component
public class KeyVault {

    private static final String PREFIX = "gcm1:";
    private static final int KEY_LEN = 32;
    private static final int IV_LEN = 12;
    private static final int TAG_BITS = 128;

    private final String envKey;
    private final Path keyFile;
    private final SecureRandom random = new SecureRandom();
    private SecretKeySpec masterKey;

    public KeyVault(@Value("${BUSCARD_MASTER_KEY:}") String envKey,
                    @Value("${buscard.master-key-file:./data/master.key}") String keyFile) {
        this.envKey = envKey;
        this.keyFile = Path.of(keyFile);
    }

    public static boolean isSealed(String stored) {
        return stored.startsWith(PREFIX);
    }

    /** Encrypts, creating the master key file on first use. {@code name} is bound to the ciphertext. */
    public synchronized String seal(String name, byte[] plain) {
        try {
            byte[] iv = new byte[IV_LEN];
            random.nextBytes(iv);
            byte[] ct = cipher(Cipher.ENCRYPT_MODE, key(true), iv, name).doFinal(plain);
            byte[] out = Arrays.copyOf(iv, IV_LEN + ct.length);
            System.arraycopy(ct, 0, out, IV_LEN, ct.length);
            return PREFIX + Base64.getEncoder().encodeToString(out);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Cannot encrypt " + name, e);
        }
    }

    public synchronized byte[] open(String name, String sealed) {
        try {
            byte[] in = Base64.getDecoder().decode(sealed.substring(PREFIX.length()));
            return cipher(Cipher.DECRYPT_MODE, key(false), Arrays.copyOf(in, IV_LEN), name)
                    .doFinal(in, IV_LEN, in.length - IV_LEN);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Cannot decrypt " + name + ": wrong BUSCARD_MASTER_KEY or master key file", e);
        }
    }

    private static Cipher cipher(int mode, SecretKeySpec key, byte[] iv, String aad) throws GeneralSecurityException {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(mode, key, new GCMParameterSpec(TAG_BITS, iv));
        c.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
        return c;
    }

    private SecretKeySpec key(boolean createIfMissing) {
        if (masterKey == null) {
            masterKey = new SecretKeySpec(loadKey(createIfMissing), "AES");
        }
        return masterKey;
    }

    private byte[] loadKey(boolean createIfMissing) {
        if (!envKey.isBlank()) {
            return decode(envKey, "BUSCARD_MASTER_KEY");
        }
        try {
            if (Files.exists(keyFile)) {
                return decode(Files.readString(keyFile), keyFile.toString());
            }
            if (!createIfMissing) {
                // Generating a new key here could never decrypt the existing data.
                throw new IllegalStateException("Master key not found: set BUSCARD_MASTER_KEY or restore " + keyFile);
            }
            byte[] key = new byte[KEY_LEN];
            random.nextBytes(key);
            writeOwnerOnly(Base64.getEncoder().encode(key));
            return key;
        } catch (IOException e) {
            throw new IllegalStateException("Cannot access master key file " + keyFile, e);
        }
    }

    private void writeOwnerOnly(byte[] content) throws IOException {
        Path parent = keyFile.toAbsolutePath().getParent();
        Files.createDirectories(parent);
        Set<StandardOpenOption> options = EnumSet.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        if (Files.getFileStore(parent).supportsFileAttributeView("posix")) {
            var attrs = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"));
            try (var ch = Files.newByteChannel(keyFile, options, attrs)) {
                ch.write(ByteBuffer.wrap(content));
            }
        } else {
            Files.createFile(keyFile);
            var f = keyFile.toFile();
            f.setReadable(false, false);
            f.setWritable(false, false);
            f.setReadable(true, true);
            f.setWritable(true, true);
            Files.write(keyFile, content);
        }
    }

    private static byte[] decode(String base64, String origin) {
        byte[] key;
        try {
            key = Base64.getDecoder().decode(base64.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException(origin + " is not valid base64");
        }
        if (key.length != KEY_LEN) {
            throw new IllegalStateException(origin + " must be 32 bytes, base64 encoded");
        }
        return key;
    }
}
