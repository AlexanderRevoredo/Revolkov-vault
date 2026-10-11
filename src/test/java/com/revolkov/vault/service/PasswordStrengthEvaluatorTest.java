package com.revolkov.vault.service;

import com.revolkov.vault.service.PasswordStrengthEvaluator.Level;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PasswordStrengthEvaluatorTest {

    private final PasswordStrengthEvaluator evaluator = new PasswordStrengthEvaluator();

    /** Os três exemplos da revisão: antes davam "Muito forte", "Muito forte" e "Forte". */
    @ParameterizedTest
    @ValueSource(strings = {"Password1!", "Senha123!Senha123!", "Aa1!aa"})
    void exemplosDaRevisaoTemNotaBaixa(String password) {
        Level level = evaluator.evaluate(password).level();
        assertTrue(level.compareTo(Level.WEAK) <= 0, password + " -> " + level);
    }

    @ParameterizedTest
    @ValueSource(strings = {"123456", "qwerty", "password", "P@ssw0rd", "senha123", "Contraseña1", "iloveyou!", "Flamengo2024"})
    void senhasComunsSaoMuitoFracas(String password) {
        assertEquals(Level.VERY_WEAK, evaluator.evaluate(password).level(), password);
    }

    @ParameterizedTest
    @ValueSource(strings = {"aaaaaaaaaaaaaaaa", "abcdefghijklmnop", "1234567890123456", "qwertyuiopasdfgh", "abcabcabcabcabc"})
    void repeticoesSequenciasETecladoNaoContam(String password) {
        Level level = evaluator.evaluate(password).level();
        assertTrue(level.compareTo(Level.WEAK) <= 0, password + " -> " + level);
    }

    @ParameterizedTest
    @ValueSource(strings = {"k7#Qz9$wLp2!vR4m", "Tq8!fZ2@xW6#nB4%", "gW4$kP9!zR2&mQ7#hV5"})
    void aleatoriasLongasSaoMuitoFortes(String password) {
        assertEquals(Level.VERY_STRONG, evaluator.evaluate(password).level(), password);
    }

    @Test
    void geradasPeloAppComOPadraoSaoFortes() {
        PasswordGenerator generator = new PasswordGenerator();
        for (int i = 0; i < 5000; i++) {
            String p = generator.generate(14, true, true, true, true);
            Level level = evaluator.evaluate(p).level();
            assertTrue(level.compareTo(Level.STRONG) >= 0, p + " -> " + level);
        }
    }

    @Test
    void fraseSenhaGeradaEhForte() {
        PasswordGenerator generator = new PasswordGenerator();
        for (int i = 0; i < 200; i++) {
            String p = generator.generatePassphrase(6, false, false);
            Level level = evaluator.evaluate(p).level();
            assertTrue(level.compareTo(Level.STRONG) >= 0, p + " -> " + level);
        }
    }

    @Test
    void curtaNuncaPassaDeFraca() {
        assertTrue(evaluator.evaluate("k7#Qz9$").level().compareTo(Level.WEAK) <= 0);
    }

    @Test
    void vazioNaoTemNota() {
        assertEquals(Level.NONE, evaluator.evaluate("").level());
        assertEquals(Level.NONE, evaluator.evaluate(null).level());
    }
}
