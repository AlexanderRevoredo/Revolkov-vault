package com.revolkov.vault.service;

import com.revolkov.vault.model.PasswordEntry;

/**
 * Quais alterações no cofre deixam um backup "pendente" para o lembrete dos
 * 30 dias (ver MainApp.checkBackupReminder e
 * UserPreferences.markBackupPendingIfNeeded).
 *
 * Contam: credencial nova, troca da senha de uma credencial existente e
 * importação que adicionou alguma coisa — nos três casos existe uma senha
 * que o último backup não tem. Mudar só o nome, a conta, a URL ou as notas,
 * ou excluir uma credencial, não conta.
 */
public final class BackupPolicy {

    private BackupPolicy() {
    }

    /**
     * @param previous a credencial que estava sendo editada, ou null se é nova
     * @param saved    o que foi gravado
     */
    public static boolean savedCredentialNeedsBackup(PasswordEntry previous, PasswordEntry saved) {
        return previous == null || !previous.getPassword().equals(saved.getPassword());
    }

    public static boolean importNeedsBackup(int addedCount) {
        return addedCount > 0;
    }
}
