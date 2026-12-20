package com.revolkov.vault.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** No Linux/Mac, o cofre e a exportação CSV não podem ser lidos por outros usuários. */
@EnabledOnOs({OS.LINUX, OS.MAC})
class PrivateFilesTest {

    @TempDir
    Path tempDir;

    private static String mode(Path p) throws Exception {
        return PosixFilePermissions.toString(Files.getPosixFilePermissions(p));
    }

    @Test
    void aTravaFechaAPastaDoCofreQueJaExistiaAberta() throws Exception {
        Path dir = Files.createDirectory(tempDir.resolve("cofre"));
        Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("rwxrwxr-x"));
        try (VaultLock lock = VaultLock.tryAcquire(dir)) {
            assertEquals("rwx------", mode(dir));
        }
    }

    @Test
    void naoDevolvePermissaoQueODonoTirou() throws Exception {
        Path dir = Files.createDirectory(tempDir.resolve("somente-leitura"));
        Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("r-xr-xr-x"));
        PrivateFiles.createDirectory(dir);
        assertEquals("r-x------", mode(dir));
    }

    @Test
    void arquivoNovoOuSubstituidoFicaSoDoDono() throws Exception {
        Path file = tempDir.resolve("export.csv");
        PrivateFiles.write(file, new byte[]{1, 2, 3});
        assertEquals("rw-------", mode(file));

        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-rw-r--"));
        PrivateFiles.write(file, new byte[]{9});
        assertEquals("rw-------", mode(file));
        assertArrayEquals(new byte[]{9}, Files.readAllBytes(file));
    }
}
