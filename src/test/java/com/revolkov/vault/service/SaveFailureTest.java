package com.revolkov.vault.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.DosFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Falha de gravação (B1): saveAll() que não consegue gravar não pode mudar
 * NADA — nem o arquivo, nem o estado em memória do PasswordStorage.
 */
class SaveFailureTest extends VaultTestSupport {

    private static final char[] PASSWORD = "senha-de-teste".toCharArray();

    private PasswordStorage vaultWithTwoEntries() throws Exception {
        PasswordStorage storage = PasswordStorage.createNew(PASSWORD);
        storage.saveAll(someEntries(2));
        return storage;
    }

    @Test
    void falhaAoEscreverOTemporarioNaoAlteraNada() throws Exception {
        PasswordStorage storage = vaultWithTwoEntries();
        byte[] before = Files.readAllBytes(vaultFile());

        // vault.dat.tmp ocupado por uma PASTA: Files.write nele falha.
        Files.createDirectory(vaultDir.resolve("vault.dat.tmp"));

        assertThrows(IOException.class, () -> storage.saveAll(someEntries(5)));

        assertSameEntries(someEntries(2), storage.loadAll());          // memória intacta
        assertArrayEquals(before, Files.readAllBytes(vaultFile()));    // arquivo intacto
        assertSameEntries(someEntries(2), PasswordStorage.unlock(PASSWORD).loadAll());
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void cofreSomenteLeituraNoWindowsNaoAlteraNada() throws Exception {
        PasswordStorage storage = vaultWithTwoEntries();
        byte[] before = Files.readAllBytes(vaultFile());
        DosFileAttributeView dos = Files.getFileAttributeView(vaultFile(), DosFileAttributeView.class);
        dos.setReadOnly(true);
        try {
            assertThrows(IOException.class, () -> storage.saveAll(someEntries(5)));
            assertSameEntries(someEntries(2), storage.loadAll());
            assertArrayEquals(before, Files.readAllBytes(vaultFile()));
        } finally {
            dos.setReadOnly(false);
        }
        // Depois de liberar, um save normal volta a funcionar com a lista que a tela ainda tem.
        storage.saveAll(someEntries(3));
        assertSameEntries(someEntries(3), PasswordStorage.unlock(PASSWORD).loadAll());
    }

    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    void pastaSomenteLeituraNoUnixNaoAlteraNada() throws Exception {
        PasswordStorage storage = vaultWithTwoEntries();
        byte[] before = Files.readAllBytes(vaultFile());
        Files.setPosixFilePermissions(vaultDir, PosixFilePermissions.fromString("r-xr-xr-x"));
        try {
            assertThrows(IOException.class, () -> storage.saveAll(someEntries(5)));
            assertSameEntries(someEntries(2), storage.loadAll());
            assertArrayEquals(before, Files.readAllBytes(vaultFile()));
        } finally {
            Files.setPosixFilePermissions(vaultDir, PosixFilePermissions.fromString("rwxr-xr-x"));
        }
    }

    @Test
    void falhaAoGravarFraseDeRecuperacaoNaoAtivaAFrase() throws Exception {
        PasswordStorage storage = vaultWithTwoEntries();
        byte[] before = Files.readAllBytes(vaultFile());
        Files.createDirectory(vaultDir.resolve("vault.dat.tmp"));

        assertThrows(UncheckedIOException.class, storage::generateRecoveryPhrase);

        assertFalse(storage.hasRecoveryPhrase());
        assertArrayEquals(before, Files.readAllBytes(vaultFile()));
    }

    @Test
    void nenhumArquivoTemporarioFicaParaTras() throws Exception {
        vaultWithTwoEntries();
        try (var files = Files.list(vaultDir)) {
            assertFalse(files.map(Path::getFileName).map(Path::toString).anyMatch(n -> n.endsWith(".tmp")));
        }
    }
}
