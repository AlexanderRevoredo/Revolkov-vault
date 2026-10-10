package com.revolkov.vault.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PasswordGeneratorTest {

    private static final int SAMPLES = 5000;
    private final PasswordGenerator generator = new PasswordGenerator();

    @ParameterizedTest
    @CsvSource({
            "4,  true,  true,  true,  true,  false",
            "4,  true,  true,  true,  true,  true",
            "5,  true,  false, true,  false, true",
            "14, true,  true,  true,  true,  false",
            "14, false, false, true,  true,  true",
            "64, true,  true,  true,  true,  true",
            "2,  false, true,  false, true,  false",
            "8,  false, false, true,  false, true"})
    void cumpreAsOpcoesEmMilharesDeAmostras(int length, boolean upper, boolean lower, boolean numbers,
                                             boolean symbols, boolean noAmbiguous) {
        for (int i = 0; i < SAMPLES; i++) {
            String p = generator.generate(length, upper, lower, numbers, symbols, noAmbiguous);
            assertEquals(length, p.length(), p);
            assertEquals(upper, p.chars().anyMatch(c -> c >= 'A' && c <= 'Z'), p);
            assertEquals(lower, p.chars().anyMatch(c -> c >= 'a' && c <= 'z'), p);
            assertEquals(numbers, p.chars().anyMatch(c -> c >= '0' && c <= '9'), p);
            assertEquals(symbols, p.chars().anyMatch(c -> !Character.isLetterOrDigit(c)), p);
            if (noAmbiguous) {
                assertTrue(p.chars().noneMatch(c -> PasswordGenerator.AMBIGUOUS.indexOf(c) >= 0), p);
            }
        }
    }

    @Test
    void semExcluirAmbiguosElesAparecem() {
        Set<Character> seen = new HashSet<>();
        for (int i = 0; i < SAMPLES; i++) {
            for (char c : generator.generate(20, true, true, true, false).toCharArray()) {
                seen.add(c);
            }
        }
        for (char c : PasswordGenerator.AMBIGUOUS.toCharArray()) {
            assertTrue(seen.contains(c), "nunca saiu: " + c);
        }
    }

    @Test
    void obrigatoriosNaoFicamSempreNoComeco() {
        // Sem embaralhar, a 1ª posição seria sempre maiúscula (o obrigatório
        // do primeiro grupo). Embaralhada, sai de qualquer tipo.
        Set<Integer> firstCharTypes = new HashSet<>();
        for (int i = 0; i < 2000; i++) {
            char c = generator.generate(12, true, true, true, true).charAt(0);
            firstCharTypes.add(Character.isUpperCase(c) ? 0 : Character.isLowerCase(c) ? 1 : Character.isDigit(c) ? 2 : 3);
        }
        assertEquals(4, firstCharTypes.size());
    }

    @Test
    void opcoesInvalidasSaoRecusadas() {
        assertThrows(IllegalArgumentException.class, () -> generator.generate(10, false, false, false, false));
        assertThrows(IllegalArgumentException.class, () -> generator.generate(3, true, true, true, true));
        assertThrows(IllegalArgumentException.class, () -> generator.generate(0, true, false, false, false));
    }

    @Test
    void fraseSenhaUsaAListaBip39() {
        List<String> wordlist = RecoveryPhrase.wordlist();
        for (int words = PasswordGenerator.MIN_WORDS; words <= PasswordGenerator.MAX_WORDS; words++) {
            for (int i = 0; i < 300; i++) {
                String p = generator.generatePassphrase(words, false, false);
                String[] parts = p.split("-");
                assertEquals(words, parts.length, p);
                for (String part : parts) {
                    assertTrue(wordlist.contains(part), part);
                }
            }
        }
    }

    @Test
    void fraseSenhaComMaiusculaENumero() {
        for (int i = 0; i < SAMPLES; i++) {
            String p = generator.generatePassphrase(5, true, true);
            assertTrue(Character.isDigit(p.charAt(p.length() - 1)), p);
            String[] parts = p.substring(0, p.length() - 1).split("-");
            assertEquals(5, parts.length, p);
            for (String part : parts) {
                assertTrue(Character.isUpperCase(part.charAt(0)), p);
            }
        }
        assertFalse(generator.generatePassphrase(5, false, false).chars().anyMatch(Character::isUpperCase));
        assertThrows(IllegalArgumentException.class, () -> generator.generatePassphrase(3, false, false));
        assertThrows(IllegalArgumentException.class, () -> generator.generatePassphrase(11, false, false));
    }
}
