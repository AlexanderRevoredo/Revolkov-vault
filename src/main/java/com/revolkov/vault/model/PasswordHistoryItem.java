package com.revolkov.vault.model;

/**
 * Uma senha ANTERIOR de uma credencial: o valor e quando ela foi substituída
 * (ms). Fica cifrada dentro do cofre, como a senha atual — ver
 * PasswordEntry.editedFrom e o campo "history" do formato v3.
 */
public record PasswordHistoryItem(String password, long replacedAt) {

    public PasswordHistoryItem {
        if (password == null) {
            throw new IllegalArgumentException("senha do histórico ausente");
        }
    }
}
