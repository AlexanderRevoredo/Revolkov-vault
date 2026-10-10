package com.revolkov.vault.service;

import com.revolkov.vault.model.PasswordEntry;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Lista "Precisam de atenção": reutilizadas agrupadas pela mesma senha, e fracas. */
class SecurityReportTest {

    private static PasswordEntry e(String service, String account, String password) {
        return new PasswordEntry(service, account, password, true, true, true, true, 16);
    }

    private static final PasswordEntry A = e("Netflix", "ana", "Repetida-Forte-Mas-Igual-2026!");
    private static final PasswordEntry B = e("Banco", "ana", "Repetida-Forte-Mas-Igual-2026!");
    private static final PasswordEntry C = e("Steam", "ana", "Repetida-Forte-Mas-Igual-2026!");
    private static final PasswordEntry D = e("GitHub", "dev", "123456");
    private static final PasswordEntry E = e("Gmail", "ana", "123456");
    private static final PasswordEntry F = e("Única", "x", "Tz8!qW3@nB6#kP-Lm3$Vb7");
    private static final PasswordEntry G = e("Sem senha", "x", "");

    @Test
    void agrupaPelaMesmaSenhaMaioresPrimeiroEmOrdemAlfabetica() {
        List<List<PasswordEntry>> groups = SecurityReport.reused(List.of(A, B, C, D, E, F, G));
        assertEquals(2, groups.size());
        assertEquals(List.of(B, A, C), groups.get(0)); // 3 credenciais, Banco < Netflix < Steam
        assertEquals(List.of(D, E), groups.get(1));
    }

    @Test
    void senhaVaziaEUnicaNaoSaoReutilizadas() {
        assertTrue(SecurityReport.reused(List.of(F, G, e("Outra sem senha", "y", ""))).isEmpty());
    }

    @Test
    void fracasIncluemComunsEVazias() {
        List<PasswordEntry> weak = SecurityReport.weak(List.of(A, D, E, F, G), new PasswordStrengthEvaluator());
        assertEquals(List.of(D, E, G), weak); // GitHub, Gmail, Sem senha (ordem alfabética)
    }
}
