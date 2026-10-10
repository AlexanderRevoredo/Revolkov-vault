package com.revolkov.vault.service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.random.RandomGenerator;

/**
 * Conferência depois da tela da frase de recuperação: a pessoa digita
 * algumas palavras sorteadas (ex.: a 2ª, a 7ª e a 9ª). Marcar "guardei" é
 * fácil sem ter guardado; acertar palavras de posições sorteadas, não.
 */
public final class RecoveryPhraseQuiz {

    /** Quantas palavras são pedidas. */
    public static final int QUESTIONS = 3;

    private RecoveryPhraseQuiz() {
    }

    /** Sorteia {@code howMany} posições distintas (base 0), em ordem crescente. */
    public static List<Integer> pickPositions(int wordCount, int howMany, RandomGenerator random) {
        if (howMany < 0 || howMany > wordCount) {
            throw new IllegalArgumentException("howMany fora de 0.." + wordCount);
        }
        List<Integer> all = new ArrayList<>(wordCount);
        for (int i = 0; i < wordCount; i++) {
            all.add(i);
        }
        // Fisher–Yates parcial com o gerador recebido (SecureRandom na tela).
        for (int i = 0; i < howMany; i++) {
            int j = i + random.nextInt(wordCount - i);
            Collections.swap(all, i, j);
        }
        List<Integer> picked = new ArrayList<>(all.subList(0, howMany));
        Collections.sort(picked);
        return List.copyOf(picked);
    }

    /**
     * true se cada palavra digitada bate com a da posição pedida. Ignora
     * espaços nas pontas e maiúsculas/minúsculas — a mesma normalização da
     * recuperação em si (ver RecoveryPhrase.normalize).
     */
    public static boolean check(List<String> phrase, List<Integer> positions, List<String> typed) {
        if (typed == null || typed.size() != positions.size()) {
            return false;
        }
        for (int i = 0; i < positions.size(); i++) {
            String expected = phrase.get(positions.get(i)).strip().toLowerCase(Locale.ROOT);
            String got = typed.get(i) == null ? "" : typed.get(i).strip().toLowerCase(Locale.ROOT);
            if (!expected.equals(got)) {
                return false;
            }
        }
        return true;
    }
}
