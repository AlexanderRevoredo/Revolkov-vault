package com.revolkov.vault.service;

import com.revolkov.vault.model.PasswordEntry;

/**
 * Quais alterações no cofre deixam um backup "pendente" para o lembrete dos
 * 30 dias (ver MainApp.checkBackupReminder e
 * UserPreferences.markBackupPendingIfNeeded).
 *
 * Contam TODAS as alterações de conteúdo: credencial nova, qualquer campo
 * editado (senha, nome, conta, site, notas, opções, favorita, etiquetas, campos personalizados, 2FA), exclusão e importação
 * que adicionou algo. Restaurar um backup antigo depois de uma exclusão
 * traria de volta o que foi apagado; editar uma nota e perder o backup
 * perderia a nota. Salvar sem mudar nada não conta.
 *
 * (A página Backups não depende disto: ela compara o conteúdo atual com o
 * do último backup — ver BackupRecord.)
 */
public final class BackupPolicy {

    private BackupPolicy() {
    }

    /**
     * @param previous a credencial que estava sendo editada, ou null se é nova
     * @param saved    o que foi gravado
     */
    public static boolean savedCredentialNeedsBackup(PasswordEntry previous, PasswordEntry saved) {
        return previous == null || !previous.toLine().equals(saved.toLine())
                || previous.isFavorite() != saved.isFavorite() || !previous.getTags().equals(saved.getTags())
                || !previous.getFields().equals(saved.getFields())
                || !previous.getTotp().equals(saved.getTotp())
                || !previous.getType().equals(saved.getType());
    }

    /** Excluir sempre conta: o último backup ainda tem a credencial apagada. */
    public static boolean deletionNeedsBackup() {
        return true;
    }

    public static boolean importNeedsBackup(int addedCount) {
        return addedCount > 0;
    }
}