package com.buscard.backend.security;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Base64;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class KeyVaultTest {

    private static final byte[] SECRET = "private key bytes".getBytes();

    @TempDir
    Path dir;

    private String file() {
        return dir.resolve("data/master.key").toString();
    }

    @Test
    void generatedKeyFileIsOwnerOnlyAndReusable() throws Exception {
        String sealed = new KeyVault("", file()).seal("K", SECRET);
        assertFalse(sealed.contains(Base64.getEncoder().encodeToString(SECRET)));
        assertArrayEquals(SECRET, new KeyVault("", file()).open("K", sealed));
        assertNotEquals(sealed, new KeyVault("", file()).seal("K", SECRET), "IV must be fresh");
        Assumptions.assumeTrue(Files.getFileStore(dir).supportsFileAttributeView("posix"));
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(Path.of(file()))));
    }

    @Test
    void environmentKeyTakesPrecedenceAndCreatesNoFile() {
        String key = Base64.getEncoder().encodeToString(new byte[32]);
        String sealed = new KeyVault(key, file()).seal("K", SECRET);
        assertFalse(Files.exists(Path.of(file())));
        assertArrayEquals(SECRET, new KeyVault(key, file()).open("K", sealed));
    }

    @Test
    void wrongKeyTamperingOrSwappedNameIsRejected() {
        String sealed = new KeyVault("", file()).seal("K", SECRET);
        byte[] other = new byte[32];
        other[0] = 1;
        KeyVault wrong = new KeyVault(Base64.getEncoder().encodeToString(other), file());
        assertThrows(IllegalStateException.class, () -> wrong.open("K", sealed));
        KeyVault right = new KeyVault("", file());
        assertThrows(IllegalStateException.class, () -> right.open("OTHER", sealed));
        byte[] bytes = Base64.getDecoder().decode(sealed.substring(5));
        bytes[bytes.length - 1] ^= 1;
        assertThrows(IllegalStateException.class,
                () -> right.open("K", "gcm1:" + Base64.getEncoder().encodeToString(bytes)));
    }

    @Test
    void missingMasterKeyIsNeverSilentlyReplaced() throws Exception {
        String sealed = new KeyVault("", file()).seal("K", SECRET);
        Files.delete(Path.of(file()));
        assertThrows(IllegalStateException.class, () -> new KeyVault("", file()).open("K", sealed));
        assertFalse(Files.exists(Path.of(file())));
    }

    @Test
    void malformedEnvironmentKeyIsRejected() {
        assertThrows(IllegalStateException.class, () -> new KeyVault("c2hvcnQ=", file()).seal("K", SECRET));
        assertThrows(IllegalStateException.class, () -> new KeyVault("!!!", file()).seal("K", SECRET));
    }
}
