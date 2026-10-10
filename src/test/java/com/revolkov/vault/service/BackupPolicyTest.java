package com.revolkov.vault.service;

import com.revolkov.vault.model.PasswordEntry;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Lembrete de backup: credencial nova, senha trocada e importação marcam
 * pendência; mudanças que não envolvem senha, não.
 */
class BackupPolicyTest extends VaultTestSupport {

    private static PasswordEntry entry(String service, String account, String password, String notes) {
        return new PasswordEntry(service, account, password, "", notes, true, true, true, true, 16);
    }

    @Test
    void credencialNovaMarcaPendencia() {
        assertTrue(BackupPolicy.savedCredentialNeedsBackup(null, entry("Netflix", "ana", "x", "")));
    }

    @Test
    void trocarASenhaMarcaPendencia() {
        PasswordEntry before = entry("Netflix", "ana", "senha-antiga", "");
        PasswordEntry after = entry("Netflix", "ana", "senha-nova", "");
        assertTrue(BackupPolicy.savedCredentialNeedsBackup(before, after));
    }

    @Test
    void editarSemTrocarASenhaNaoMarca() {
        PasswordEntry before = entry("Netflix", "ana", "mesma", "");
        PasswordEntry after = entry("Netflix (família)", "ana@example.com", "mesma", "nota nova");
        assertFalse(BackupPolicy.savedCredentialNeedsBackup(before, after));
    }

    @Test
    void importacaoMarcaSoSeAdicionouAlgo() {
        assertFalse(BackupPolicy.importNeedsBackup(0));
        assertTrue(BackupPolicy.importNeedsBackup(1));
        assertTrue(BackupPolicy.importNeedsBackup(250));
    }

    @Test
    void pendenciaGuardaADataMaisAntigaEZeraNoBackup() throws Exception {
        assertEquals(0, UserPreferences.loadBackupPendingSince());

        UserPreferences.markBackupPendingIfNeeded();
        long first = UserPreferences.loadBackupPendingSince();
        assertTrue(first > 0);

        Thread.sleep(5);
        UserPreferences.markBackupPendingIfNeeded(); // segunda alteração: não adia o lembrete
        assertEquals(first, UserPreferences.loadBackupPendingSince());

        UserPreferences.saveLastBackupAt(System.currentTimeMillis());
        assertEquals(0, UserPreferences.loadBackupPendingSince());
    }
}
