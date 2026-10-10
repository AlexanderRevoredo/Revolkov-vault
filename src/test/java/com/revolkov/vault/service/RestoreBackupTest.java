package com.revolkov.vault.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.DosFileAttributeView;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Restauração de backup (B2): o backup é conferido INTEIRO antes de qualquer
 * gravação; senha errada ou backup danificado nunca substituem o cofre atual.
 */
class RestoreBackupTest extends VaultTestSupport {

    private static final char[] CURRENT_PASSWORD = "cofre-atual".toCharArray();
    private byte[] currentVaultBytes;
    private Path backup;

    @BeforeEach
    void createCurrentVaultAndBackup() throws Exception {
        PasswordStorage.createNew(CURRENT_PASSWORD).saveAll(someEntries(4));
        currentVaultBytes = Files.readAllBytes(vaultFile());
        backup = tempDir.resolve("backup.rvkv");
        Files.write(backup, fixture("backup.rvkv"));
    }

    private void assertCurrentVaultUntouched() throws Exception {
        assertArrayEquals(currentVaultBytes, Files.readAllBytes(vaultFile()));
        assertSameEntries(someEntries(4), PasswordStorage.unlock(CURRENT_PASSWORD).loadAll());
    }

    @Test
    void senhaErradaNaoSubstituiOCofre() throws Exception {
        assertThrows(VaultCrypto.WrongPasswordException.class,
                () -> PasswordStorage.restoreFromBackup(backup, "errada".toCharArray()));
        assertCurrentVaultUntouched();
        assertFalse(Files.exists(vaultDir.resolve("vault.pre-restore.bak")));
    }

    @Test
    void backupTruncadoNaoSubstituiOCofre() throws Exception {
        byte[] full = fixture("backup.rvkv");
        for (int length : new int[]{0, 5, 6, 60, 95, 120, full.length - 1}) {
            Files.write(backup, Arrays.copyOf(full, length));
            Exception e = assertThrows(Exception.class,
                    () -> PasswordStorage.restoreFromBackup(backup, FIXTURE_PASSWORD_3.toCharArray()));
            assertTrue(e instanceof PasswordStorage.VaultFileException || e instanceof VaultCrypto.WrongPasswordException,
                    "tamanho " + length + ": exceção não tratada " + e);
            assertCurrentVaultUntouched();
        }
    }

    @Test
    void backupComConteudoCorrompidoNaoSubstituiOCofre() throws Exception {
        byte[] damaged = fixture("backup.rvkv");
        damaged[damaged.length - 20] ^= 0x55; // dentro do conteúdo cifrado: o slot abre, o conteúdo não
        Files.write(backup, damaged);

        PasswordStorage.VaultFileException e = assertThrows(PasswordStorage.VaultFileException.class,
                () -> PasswordStorage.restoreFromBackup(backup, FIXTURE_PASSWORD_3.toCharArray()));
        assertEquals(PasswordStorage.VaultFileException.Reason.CORRUPT, e.reason());
        assertCurrentVaultUntouched();
    }

    @Test
    void arquivoQueNaoEhCofreNaoSubstituiOCofre() throws Exception {
        Files.writeString(backup, "isto não é um backup, é um texto qualquer com tamanho suficiente.");
        assertThrows(Exception.class,
                () -> PasswordStorage.restoreFromBackup(backup, FIXTURE_PASSWORD_3.toCharArray()));
        assertCurrentVaultUntouched();
    }

    @Test
    void restauracaoBemSucedidaGuardaOEstadoAnterior() throws Exception {
        PasswordStorage.BackupCheck check = PasswordStorage.inspectBackup(backup, FIXTURE_PASSWORD_3.toCharArray());
        assertEquals(3, check.entryCount());
        // Conferir não grava nada.
        assertArrayEquals(currentVaultBytes, Files.readAllBytes(vaultFile()));

        PasswordStorage restored = PasswordStorage.restoreFromBackup(check, FIXTURE_PASSWORD_3.toCharArray());
        assertSameEntries(fixtureEntries("C"), restored.loadAll());
        assertArrayEquals(currentVaultBytes, Files.readAllBytes(vaultDir.resolve("vault.pre-restore.bak")));
        assertSameEntries(fixtureEntries("C"), PasswordStorage.unlock(FIXTURE_PASSWORD_3.toCharArray()).loadAll());
        assertFalse(Files.exists(vaultDir.resolve("vault.dat.tmp")));
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void falhaAoGravarARestauracaoMantemOCofreAtual() throws Exception {
        PasswordStorage.BackupCheck check = PasswordStorage.inspectBackup(backup, FIXTURE_PASSWORD_3.toCharArray());
        DosFileAttributeView dos = Files.getFileAttributeView(vaultFile(), DosFileAttributeView.class);
        dos.setReadOnly(true); // o move por cima do vault.dat falha
        try {
            assertThrows(IOException.class,
                    () -> PasswordStorage.restoreFromBackup(check, FIXTURE_PASSWORD_3.toCharArray()));
        } finally {
            dos.setReadOnly(false);
        }
        assertCurrentVaultUntouched();
    }
}
