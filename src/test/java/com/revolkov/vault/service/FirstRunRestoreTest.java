package com.revolkov.vault.service;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * "Restaurar de um backup" na primeira execução (MainApp.restoreOnFirstRun):
 * a pasta do cofre está vazia e o backup vira o cofre desta máquina.
 */
class FirstRunRestoreTest extends VaultTestSupport {

    private Path copyBackup() throws Exception {
        Path backup = tempDir.resolve("de-outro-computador.rvkv");
        Files.write(backup, fixture("backup.rvkv"));
        return backup;
    }

    @Test
    void restauraNumaPastaVazia() throws Exception {
        assertFalse(PasswordStorage.vaultExists(), "pré-condição: primeira execução");
        Path backup = copyBackup();

        PasswordStorage.BackupCheck check = PasswordStorage.inspectBackup(backup, FIXTURE_PASSWORD_3.toCharArray());
        assertEquals(3, check.entryCount());
        PasswordStorage restored = PasswordStorage.restoreFromBackup(check, FIXTURE_PASSWORD_3.toCharArray());

        assertSameEntries(fixtureEntries("C"), restored.loadAll());
        assertTrue(PasswordStorage.vaultExists(), "a próxima abertura vai pelo caminho normal (desbloquear)");
        assertFalse(Files.exists(vaultDir.resolve("vault.pre-restore.bak")), "não havia cofre para preservar");
        assertFalse(Files.exists(vaultDir.resolve("vault.dat.tmp")));
        assertSameEntries(fixtureEntries("C"), PasswordStorage.unlock(FIXTURE_PASSWORD_3.toCharArray()).loadAll());
        // O backup em si não é tocado.
        assertTrue(java.util.Arrays.equals(fixture("backup.rvkv"), Files.readAllBytes(backup)));
    }

    @Test
    void senhaErradaDeixaAPastaComoEstava() throws Exception {
        Path backup = copyBackup();
        assertThrows(VaultCrypto.WrongPasswordException.class,
                () -> PasswordStorage.restoreFromBackup(backup, "errada".toCharArray()));
        assertFalse(PasswordStorage.vaultExists(), "volta para a tela de primeira execução");
        try (var files = Files.list(vaultDir)) {
            assertEquals(0, files.filter(f -> f.getFileName().toString().startsWith("vault")).count());
        }
    }

    @Test
    void backupDanificadoNaoDeixaCofreParaTras() throws Exception {
        byte[] damaged = fixture("backup.rvkv");
        damaged[damaged.length - 20] ^= 0x55;
        Path backup = tempDir.resolve("danificado.rvkv");
        Files.write(backup, damaged);
        assertThrows(PasswordStorage.VaultFileException.class,
                () -> PasswordStorage.restoreFromBackup(backup, FIXTURE_PASSWORD_3.toCharArray()));
        assertFalse(PasswordStorage.vaultExists());
    }
}
