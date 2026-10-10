package com.revolkov.vault.service;

import com.revolkov.vault.model.PasswordEntry;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Lembrete de backup: qualquer alteração de conteúdo marca pendência
 * (nova, qualquer campo editado, exclusão, importação); salvar sem mudar, não.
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
    void editarQualquerCampoMarcaPendencia() {
        PasswordEntry before = entry("Netflix", "ana", "mesma", "");
        assertTrue(BackupPolicy.savedCredentialNeedsBackup(before, entry("Netflix (família)", "ana", "mesma", "")));
        assertTrue(BackupPolicy.savedCredentialNeedsBackup(before, entry("Netflix", "ana@example.com", "mesma", "")));
        assertTrue(BackupPolicy.savedCredentialNeedsBackup(before, entry("Netflix", "ana", "mesma", "nota nova")));
    }

    @Test
    void salvarSemMudarNadaNaoMarca() {
        PasswordEntry before = entry("Netflix", "ana", "mesma", "nota");
        assertFalse(BackupPolicy.savedCredentialNeedsBackup(before, entry("Netflix", "ana", "mesma", "nota")));
    }

    @Test
    void exclusaoMarcaPendencia() {
        assertTrue(BackupPolicy.deletionNeedsBackup());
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
