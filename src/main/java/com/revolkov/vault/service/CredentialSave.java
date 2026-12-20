package com.revolkov.vault.service;

import com.revolkov.vault.model.PasswordEntry;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * A regra de "Salvar no REVOLKOV VAULT?" do preenchimento automático, a
 * mesma no celular (serviço de preenchimento do Android) e no computador
 * (extensão do navegador). Arquivo idêntico nos dois projetos.
 *
 * Só mexe em credenciais do MESMO site (mesma regra estrita de SiteMatcher)
 * ou do mesmo app (nome igual) e da mesma conta: um e-mail repetido em
 * vários sites nunca leva a senha de um para o outro. Nunca apaga nada: uma
 * senha trocada vai para o histórico (editedFrom).
 */
public final class CredentialSave {

    private CredentialSave() {
    }

    /**
     * De quem é o formulário: um site (webDomain, só quando o endereço é
     * confiável: veio do navegador, não da página) ou um app (pelo nome).
     */
    public record Target(String name, String webDomain) {

        /** O site de uma página ("https://www.github.com/login" → github.com); vazio se não é http/https. */
        public static Optional<Target> forPage(String pageUrl) {
            return SiteMatcher.pageHost(pageUrl).map(CredentialSave::bareHost).map(h -> new Target(h, h));
        }

        public String url() {
            return webDomain == null ? "" : "https://" + webDomain;
        }
    }

    public enum Kind { NOTHING, ADD, UPDATE }

    /** O que fazer. Em UPDATE, grave {@code entry} no lugar de {@code previous}. */
    public record Action(Kind kind, PasswordEntry previous, PasswordEntry entry) {
        static final Action NOTHING = new Action(Kind.NOTHING, null, null);

        @Override
        public String toString() {
            return "Action[" + kind + "]"; // sem senhas
        }
    }

    static String bareHost(String host) {
        String h = host.toLowerCase(Locale.ROOT);
        return h.startsWith("www.") ? h.substring(4) : h;
    }

    public static List<PasswordEntry> candidates(Target target, List<PasswordEntry> entries) {
        String domain = target.webDomain();
        if (domain != null) {
            String page = "https://" + domain + "/";
            return entries.stream()
                    .filter(e -> !e.isNote() && !e.getUrl().isBlank() && SiteMatcher.matches(e.getUrl(), page))
                    .toList();
        }
        String name = target.name().strip();
        return entries.stream()
                .filter(e -> !e.isNote() && e.getService().strip().equalsIgnoreCase(name))
                .toList();
    }

    public static Action decide(Target target, List<PasswordEntry> entries, String account, String password) {
        if (password == null || password.isEmpty()) {
            return Action.NOTHING;
        }
        String acc = account == null ? "" : account.strip();
        List<PasswordEntry> mine = candidates(target, entries);
        List<PasswordEntry> sameAccount = mine.stream()
                .filter(e -> e.getAccount().strip().equalsIgnoreCase(acc))
                .toList();
        if (sameAccount.stream().anyMatch(e -> e.getPassword().equals(password))) {
            return Action.NOTHING;
        }
        if (!acc.isEmpty()) {
            // Senha gerada antes de a conta ser digitada: completa a conta.
            Optional<PasswordEntry> noAccount = mine.stream()
                    .filter(e -> e.getAccount().isBlank() && e.getPassword().equals(password))
                    .findFirst();
            if (noAccount.isPresent()) {
                return new Action(Kind.UPDATE, noAccount.get(), noAccount.get().withAccount(acc));
            }
        }
        if (!sameAccount.isEmpty()) {
            PasswordEntry old = sameAccount.get(0);
            return new Action(Kind.UPDATE, old, old.withPassword(password));
        }
        return new Action(Kind.ADD, null, newEntry(target, acc, password));
    }

    public static PasswordEntry newEntry(Target target, String account, String password) {
        return new PasswordEntry(target.name(), account, password, target.url(), "", true, true, true, true,
                password.length());
    }
}
