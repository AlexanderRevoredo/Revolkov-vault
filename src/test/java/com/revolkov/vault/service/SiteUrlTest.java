package com.revolkov.vault.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SiteUrlTest {

    @Test
    void aceitaHttpEHttpsESemEsquemaViraHttps() {
        assertEquals("https://netflix.com", SiteUrl.browsable("netflix.com").orElseThrow().toString());
        assertEquals("https://www.gov.br/x?y=1", SiteUrl.browsable(" https://www.gov.br/x?y=1 ").orElseThrow().toString());
        assertEquals("http://intranet.local:8080/a", SiteUrl.browsable("http://intranet.local:8080/a").orElseThrow().toString());
        assertEquals("https://site.com.br:8443", SiteUrl.browsable("site.com.br:8443").orElseThrow().toString());
        assertTrue(SiteUrl.browsable("http://localhost:3000").isPresent());
    }

    @Test
    void recusaOQueNaoEhSite() {
        for (String bad : new String[] {null, "", "   ", "javascript:alert(1)", "file:///C:/Windows",
                "ftp://exemplo.com", "mailto:a@b.com", "não é um site", "localhostx", "http://", "data:text/html,oi"}) {
            assertTrue(SiteUrl.browsable(bad).isEmpty(), "deveria recusar: " + bad);
        }
    }
}
