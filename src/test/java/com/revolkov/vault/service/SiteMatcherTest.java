package com.revolkov.vault.service;

import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Quando uma credencial aparece (e quando NÃO aparece) para a página do navegador. */
class SiteMatcherTest {

    @Test
    void mesmoHostVale() {
        assertTrue(SiteMatcher.matches("https://github.com", "https://github.com/login"));
        assertTrue(SiteMatcher.matches("github.com", "https://github.com/login?x=1#y")); // sem esquema = https
        assertTrue(SiteMatcher.matches("https://GitHub.com/", "https://github.com."));    // caixa e ponto final
    }

    @Test
    void subdominioDoHostSalvoVale() {
        assertTrue(SiteMatcher.matches("google.com", "https://accounts.google.com/signin"));
        assertTrue(SiteMatcher.matches("https://banco.com.br", "https://internet.banco.com.br"));
        assertTrue(SiteMatcher.matches("ana.github.io", "https://x.ana.github.io"));
    }

    @Test
    void oContrarioNuncaVale() {
        assertFalse(SiteMatcher.matches("accounts.google.com", "https://google.com"));
        assertFalse(SiteMatcher.matches("accounts.google.com", "https://mail.google.com"));
    }

    @Test
    void sufixoPublicoNaoLiberaOsVizinhos() {
        // Salvo como "github.io" (sufixo público): vale só para github.io mesmo.
        assertTrue(SiteMatcher.matches("github.io", "https://github.io"));
        assertFalse(SiteMatcher.matches("github.io", "https://atacante.github.io"));
        assertFalse(SiteMatcher.matches("com.br", "https://qualquer.com.br"));
        assertFalse(SiteMatcher.matches("blogspot.com", "https://golpe.blogspot.com"));
        assertTrue(SiteMatcher.isPublicSuffix("co.uk"));
        assertFalse(SiteMatcher.isPublicSuffix("bbc.co.uk"));
    }

    @Test
    void parecidoNaoVale() {
        assertFalse(SiteMatcher.matches("github.com", "https://github.com.evil.io"));
        assertFalse(SiteMatcher.matches("github.com", "https://evilgithub.com"));
        assertFalse(SiteMatcher.matches("paypal.com", "https://xn--pypal-4ve.com")); // "pаypal" com a cirílico
        assertFalse(SiteMatcher.matches("github.com", "https://github.com@evil.io/"));
    }

    @Test
    void semHttpsSoComCredencialHttpEIdentica() {
        assertFalse(SiteMatcher.matches("https://site.com", "http://site.com"));
        assertTrue(SiteMatcher.matches("http://site.com", "http://site.com/login"));
        assertFalse(SiteMatcher.matches("http://site.com", "http://www.site.com"));
        assertTrue(SiteMatcher.matches("http://site.com", "https://site.com")); // página mais segura: ok
    }

    @Test
    void portaTemQueBater() {
        assertTrue(SiteMatcher.matches("https://nas.local.lan:8443", "https://nas.local.lan:8443/ui"));
        assertFalse(SiteMatcher.matches("https://site.com", "https://site.com:8443"));
        assertFalse(SiteMatcher.matches("https://site.com:8443", "https://site.com"));
        assertTrue(SiteMatcher.matches("https://site.com:443", "https://site.com")); // porta padrão explícita
    }

    @Test
    void ipELocalhostSoIdenticos() {
        assertTrue(SiteMatcher.matches("https://192.168.0.1", "https://192.168.0.1/admin"));
        assertFalse(SiteMatcher.matches("https://192.168.0.1", "https://192.168.0.10"));
        assertTrue(SiteMatcher.matches("http://localhost:8080", "http://localhost:8080/"));
        assertFalse(SiteMatcher.matches("localhost", "https://evil.localhost"));
    }

    @Test
    void semSiteOuPaginaEstranhaNuncaVale() {
        assertFalse(SiteMatcher.matches("", "https://github.com"));
        assertFalse(SiteMatcher.matches(null, "https://github.com"));
        assertFalse(SiteMatcher.matches("github.com", "file:///C:/x.html"));
        assertFalse(SiteMatcher.matches("github.com", "javascript:alert(1)"));
        assertFalse(SiteMatcher.matches("github.com", "about:blank"));
        assertFalse(SiteMatcher.matches("github.com", "chrome-extension://abc/popup.html"));
        assertFalse(SiteMatcher.matches("github.com", null));
        assertFalse(SiteMatcher.matches("github.com", "https://" + "a".repeat(5000) + ".com"));
    }

    @Test
    void dominioComAcentoComparaNaFormaAscii() {
        String ascii = java.net.IDN.toASCII("açaí.com.br");
        assertTrue(ascii.startsWith("xn--"));
        assertTrue(SiteMatcher.matches("https://açaí.com.br", "https://" + ascii + "/"));
        assertTrue(SiteMatcher.matches("açaí.com.br", "https://login." + ascii));
        assertEquals(Optional.of(ascii), SiteMatcher.pageHost("https://açaí.com.br/x"));
    }
}
