package com.revolkov.vault.service;

/**
 * Esconde parte de um e-mail para exibição: "alexander@gmail.com" vira
 * "al***@gmail.com". Serve para listas e telas onde a conta aparece sem a
 * pessoa ter pedido (alguém olhando a tela, captura, compartilhamento).
 *
 * Sempre "***", qualquer que seja o tamanho: o tamanho do nome não vaza.
 * O domínio fica visível para dar para distinguir as contas. O que não é
 * e-mail volta igual. Só para EXIBIR: copiar e preencher usam o valor real.
 */
public final class AccountMask {

    private static final String HIDDEN = "***";

    private AccountMask() {
    }

    public static boolean isEmail(String account) {
        if (account == null) {
            return false;
        }
        String s = account.strip();
        int at = s.lastIndexOf('@');
        return at > 0 && at < s.length() - 1 && s.indexOf(' ') < 0;
    }

    public static String mask(String account) {
        if (!isEmail(account)) {
            return account == null ? "" : account;
        }
        String s = account.strip();
        int at = s.lastIndexOf('@');
        String local = s.substring(0, at);
        int keep = local.codePointCount(0, local.length()) <= 3 ? 1 : 2;
        int end = local.offsetByCodePoints(0, keep);
        return local.substring(0, end) + HIDDEN + s.substring(at);
    }
}
