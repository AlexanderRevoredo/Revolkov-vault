package com.revolkov.vault.service;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Conferência de palavras sorteadas depois da tela da frase de recuperação. */
class RecoveryPhraseQuizTest {

    private static final List<String> PHRASE = List.of(
            "abacate", "bigode", "caneca", "dado", "escada", "farol", "girafa", "harpa", "iglu", "janela");

    @Test
    void sorteiaPosicoesDistintasOrdenadasEDentroDaFrase() {
        Random random = new Random(42);
        Set<Integer> seen = new HashSet<>();
        for (int round = 0; round < 500; round++) {
            List<Integer> p = RecoveryPhraseQuiz.pickPositions(PHRASE.size(), RecoveryPhraseQuiz.QUESTIONS, random);
            assertEquals(RecoveryPhraseQuiz.QUESTIONS, p.size());
            assertEquals(p.size(), new HashSet<>(p).size(), "sem repetir posição");
            for (int i = 0; i < p.size(); i++) {
                assertTrue(p.get(i) >= 0 && p.get(i) < PHRASE.size());
                if (i > 0) {
                    assertTrue(p.get(i - 1) < p.get(i), "em ordem crescente");
                }
            }
            seen.addAll(p);
        }
        assertEquals(PHRASE.size(), seen.size(), "todas as posições podem ser sorteadas");
    }

    @Test
    void naoAceitaPedirMaisPalavrasDoQueAFraseTem() {
        assertThrows(IllegalArgumentException.class,
                () -> RecoveryPhraseQuiz.pickPositions(2, 3, new Random(1)));
    }

    @Test
    void aceitaAsPalavrasCertasIgnorandoEspacosEMaiusculas() {
        List<Integer> positions = List.of(1, 6, 8);
        assertTrue(RecoveryPhraseQuiz.check(PHRASE, positions, List.of("bigode", "girafa", "iglu")));
        assertTrue(RecoveryPhraseQuiz.check(PHRASE, positions, List.of("  Bigode", "GIRAFA ", "Iglu")));
    }

    @Test
    void recusaPalavraErradaForaDeOrdemOuFaltando() {
        List<Integer> positions = List.of(1, 6, 8);
        assertFalse(RecoveryPhraseQuiz.check(PHRASE, positions, List.of("bigode", "girafa", "janela")));
        assertFalse(RecoveryPhraseQuiz.check(PHRASE, positions, List.of("girafa", "bigode", "iglu")));
        assertFalse(RecoveryPhraseQuiz.check(PHRASE, positions, List.of("bigode", "girafa")));
        assertFalse(RecoveryPhraseQuiz.check(PHRASE, positions, List.of("bigode", "girafa", "")));
        assertFalse(RecoveryPhraseQuiz.check(PHRASE, positions, null));
    }

    @Test
    void funcionaComAFraseDoCofreDeExemplo() throws Exception {
        List<String> real = VaultTestSupport.fixturePhrase();
        List<Integer> positions = RecoveryPhraseQuiz.pickPositions(real.size(), RecoveryPhraseQuiz.QUESTIONS, new Random(7));
        List<String> answers = positions.stream().map(real::get).toList();
        assertTrue(RecoveryPhraseQuiz.check(real, positions, answers));
    }
}
