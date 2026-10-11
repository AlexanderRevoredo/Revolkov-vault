package com.revolkov.vault.model;

/**
 * Um campo personalizado de uma credencial (PIN, número do cliente, pergunta
 * de segurança...). {@code hidden}: o valor é tratado como a senha —
 * mascarado, e mostrar/copiar pedem a senha mestre.
 *
 * Campos são de UMA linha: quebras de linha no valor viram espaço (ver
 * PasswordEntry.normalizeFields) — é o que permite exportá-los no formato
 * "nome: valor" por linha do CSV do Bitwarden.
 */
public record CustomField(String name, String value, boolean hidden) {

    public CustomField {
        name = name == null ? "" : name;
        value = value == null ? "" : value;
    }
}
