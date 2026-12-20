package com.revolkov.vault.service;

import com.revolkov.vault.model.PasswordEntry;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

/** A regra de "Salvar no REVOLKOV VAULT?" (celular e extensão): nunca mexe em credencial de outro site. */
class CredentialSaveTest {

    private static PasswordEntry login(String service, String account, String password, String url) {
        return new PasswordEntry(service, account, password, url, "", true, true, true, true, 16);
    }

    private final CredentialSave.Target github = CredentialSave.Target.forPage("https://www.github.com/login").orElseThrow();
    private final PasswordEntry gh = login("GitHub", "ana@exemplo.com", "antiga", "https://github.com").asNew(1);
    private final PasswordEntry bank = login("Banco", "ana@exemplo.com", "banco-123", "https://banco.com.br");

    @Test
    void siteDaPaginaSemWww() {
        assertEquals("github.com", github.name());
        assertEquals("https://github.com", github.url());
        assertEquals(java.util.Optional.empty(), CredentialSave.Target.forPage("file:///etc/passwd"));
    }

    @Test
    void mesmaContaMesmaSenhaNaoFazNada() {
        assertEquals(CredentialSave.Kind.NOTHING, CredentialSave.decide(github, List.of(gh), "ANA@exemplo.com ", "antiga").kind());
    }

    @Test
    void senhaTrocadaAtualizaAMesmaCredencialEAAntigaVaiProHistorico() {
        CredentialSave.Action a = CredentialSave.decide(github, List.of(gh, bank), "ana@exemplo.com", "nova");
        assertEquals(CredentialSave.Kind.UPDATE, a.kind());
        assertSame(gh, a.previous());
        PasswordEntry saved = a.entry().editedFrom(a.previous(), 1000);
        assertEquals("nova", saved.getPassword());
        assertEquals(gh.getId(), saved.getId());
        assertEquals("antiga", saved.getHistory().get(0).password());
    }

    @Test
    void outraContaNoMesmoSiteViraCredencialNova() {
        CredentialSave.Action a = CredentialSave.decide(github, List.of(gh), "trabalho@empresa.com", "x1");
        assertEquals(CredentialSave.Kind.ADD, a.kind());
        assertEquals("github.com", a.entry().getService());
        assertEquals("trabalho@empresa.com", a.entry().getAccount());
    }

    @Test
    void mesmoEmailEmSiteParecidoNuncaEAtualizado() {
        CredentialSave.Target fake = CredentialSave.Target.forPage("https://banco.com.br.golpe.com/").orElseThrow();
        assertEquals(CredentialSave.Kind.ADD, CredentialSave.decide(fake, List.of(bank), "ana@exemplo.com", "x").kind());
    }

    @Test
    void senhaGeradaSemContaGanhaAContaDepois() {
        PasswordEntry generated = login("github.com", "", "Gerada-9x!", "https://github.com");
        CredentialSave.Action a = CredentialSave.decide(github, List.of(generated), "ana@exemplo.com", "Gerada-9x!");
        assertEquals(CredentialSave.Kind.UPDATE, a.kind());
        assertEquals("ana@exemplo.com", a.entry().getAccount());
    }

    @Test
    void appsSoCombinamPeloNomeExato() {
        PasswordEntry netflix = login("Netflix", "ana@exemplo.com", "a", "netflix.com");
        assertEquals(CredentialSave.Kind.UPDATE,
                CredentialSave.decide(new CredentialSave.Target("Netflix", null), List.of(netflix), "ana@exemplo.com", "b").kind());
        assertEquals(CredentialSave.Kind.ADD,
                CredentialSave.decide(new CredentialSave.Target("Netflix Kids", null), List.of(netflix), "ana@exemplo.com", "b").kind());
    }

    @Test
    void senhaVaziaENotasNaoContam() {
        assertEquals(CredentialSave.Kind.NOTHING, CredentialSave.decide(github, List.of(), "a", "").kind());
        PasswordEntry note = PasswordEntry.note("github.com", "x");
        assertEquals(CredentialSave.Kind.ADD, CredentialSave.decide(new CredentialSave.Target("github.com", null), List.of(note), "", "x").kind());
    }
}
