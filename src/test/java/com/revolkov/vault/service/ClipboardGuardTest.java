package com.revolkov.vault.service;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Limpar a área de transferência (no prazo, ao bloquear, ao sair) só quando o
 * conteúdo ainda é a senha que o app copiou; o prazo vem de Configurações.
 */
class ClipboardGuardTest extends VaultTestSupport {

    @Test
    void limpaSoSeAindaForASenhaCopiada() {
        ClipboardGuard guard = new ClipboardGuard();
        guard.remember("S3nh@-copiada");
        assertTrue(guard.shouldClear("S3nh@-copiada"));
        assertFalse(guard.shouldClear("outra coisa que o usuário copiou"));
        assertFalse(guard.shouldClear("S3nh@-copiada "), "comparação exata");
        assertFalse(guard.shouldClear(null), "área de transferência vazia ou sem texto");
    }

    @Test
    void semCopiaDoAppNuncaLimpa() {
        ClipboardGuard guard = new ClipboardGuard();
        assertFalse(guard.isHoldingCopy());
        assertFalse(guard.shouldClear(null));
        assertFalse(guard.shouldClear(""));
        assertFalse(guard.shouldClear("qualquer texto"));
    }

    @Test
    void depoisDeEsquecerNaoLimpaMais() {
        ClipboardGuard guard = new ClipboardGuard();
        guard.remember("a");
        guard.forget();
        assertFalse(guard.isHoldingCopy());
        assertFalse(guard.shouldClear("a"));
    }

    @Test
    void novaCopiaSubstituiAAnterior() {
        ClipboardGuard guard = new ClipboardGuard();
        guard.remember("primeira");
        guard.remember("segunda");
        assertFalse(guard.shouldClear("primeira"));
        assertTrue(guard.shouldClear("segunda"));
    }

    @Test
    void prazoPadraoEhUmMinutoEValoresForaDaListaCaemNoPadrao() throws Exception {
        assertEquals(60, UserPreferences.loadClipboardClearSeconds());
        for (int s : new int[]{30, 60, 120, 300}) {
            UserPreferences.saveClipboardClearSeconds(s);
            assertEquals(s, UserPreferences.loadClipboardClearSeconds());
        }
        UserPreferences.saveClipboardClearSeconds(7);
        assertEquals(60, UserPreferences.loadClipboardClearSeconds());

        Files.writeString(vaultDir.resolve("settings.properties"), "clipboard.clearSeconds=abc\n");
        assertEquals(60, UserPreferences.loadClipboardClearSeconds());
        Files.writeString(vaultDir.resolve("settings.properties"), "clipboard.clearSeconds=45\n");
        assertEquals(60, UserPreferences.loadClipboardClearSeconds());
    }
}
