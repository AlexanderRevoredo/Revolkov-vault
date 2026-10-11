package com.revolkov.vault.service;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;

/**
 * Responsável só por UMA coisa: gerar senhas aleatórias.
 * Não sabe nada sobre a interface gráfica nem sobre onde a senha vai ser
 * salva — só recebe as regras (tamanho, quais tipos de caractere) e devolve
 * uma senha pronta. Isso facilita testar e reaproveitar essa lógica.
 */
public class PasswordGenerator {

    // "Pools" (conjuntos) de caracteres possíveis para cada categoria.
    private static final String UPPER = "ABCDEFGHIJKLMNOPQRSTUVWXYZ";
    private static final String LOWER = "abcdefghijklmnopqrstuvwxyz";
    private static final String NUMBERS = "0123456789";
    private static final String SYMBOLS = "!@#$%^&*()-_=+[]{}";

    /** Fáceis de confundir ao ler ou digitar: 0/O, 1/l/I. */
    public static final String AMBIGUOUS = "0O1lI";

    public static final int MIN_WORDS = 4;
    public static final int MAX_WORDS = 10;

    // SecureRandom (em vez do Random comum) gera números aleatórios mais
    // difíceis de prever — importante quando o resultado é usado como senha.
    private final SecureRandom random = new SecureRandom();

    public String generate(int length, boolean useUpper, boolean useLower, boolean useNumbers, boolean useSymbols) {
        return generate(length, useUpper, useLower, useNumbers, useSymbols, false);
    }

    /**
     * Gera uma senha com o tamanho pedido, com AO MENOS um caractere de cada
     * grupo marcado (depois embaralhada, para esses não ficarem sempre no
     * começo). Lança IllegalArgumentException se nenhum grupo foi
     * selecionado ou se o tamanho não comporta um de cada grupo.
     */
    public String generate(int length, boolean useUpper, boolean useLower, boolean useNumbers, boolean useSymbols,
                           boolean excludeAmbiguous) {
        List<String> groups = new ArrayList<>(4);
        if (useUpper) groups.add(strip(UPPER, excludeAmbiguous));
        if (useLower) groups.add(strip(LOWER, excludeAmbiguous));
        if (useNumbers) groups.add(strip(NUMBERS, excludeAmbiguous));
        if (useSymbols) groups.add(strip(SYMBOLS, excludeAmbiguous));

        if (groups.isEmpty()) {
            throw new IllegalArgumentException("Selecione ao menos um tipo de caractere.");
        }
        if (length < groups.size()) {
            throw new IllegalArgumentException("O tamanho da senha não comporta um caractere de cada tipo.");
        }
        String pool = String.join("", groups);

        // Sorteio puro às vezes cai em trechos que o medidor de força conta
        // como padrão ("111", "hg", "VW"): 14 caracteres com azar saíam
        // "Razoável" logo depois de o app gerar. Sorteia de novo (até 20
        // vezes) enquanto os padrões custarem mais de 15% do máximo — o que
        // tira só uma fração mínima das senhas possíveis.
        String candidate = draw(groups, pool, length);
        // Só com letras no conjunto: num PIN (só dígitos) "repetidos/vizinhos"
        // são comuns demais e descartá-los encolheria as combinações possíveis.
        for (int attempt = 1; attempt < 20 && pool.length() >= 26
                && STRENGTH.estimateBits(candidate) < 0.85 * STRENGTH.maxBits(candidate); attempt++) {
            candidate = draw(groups, pool, length);
        }
        return candidate;
    }

    private static final PasswordStrengthEvaluator STRENGTH = new PasswordStrengthEvaluator();

    private String draw(List<String> groups, String pool, int length) {
        char[] password = new char[length];
        // Um de cada grupo marcado...
        for (int i = 0; i < groups.size(); i++) {
            String group = groups.get(i);
            password[i] = group.charAt(random.nextInt(group.length()));
        }
        // ...o resto sorteado do conjunto todo...
        for (int i = groups.size(); i < length; i++) {
            password[i] = pool.charAt(random.nextInt(pool.length()));
        }
        // ...e embaralha (Fisher-Yates), para as posições não serem previsíveis.
        for (int i = length - 1; i > 0; i--) {
            int j = random.nextInt(i + 1);
            char tmp = password[i];
            password[i] = password[j];
            password[j] = tmp;
        }
        return new String(password);
    }

    /**
     * Frase-senha: {@code words} palavras sorteadas da lista BIP-39 (2048
     * palavras, 11 bits cada), separadas por "-". Com {@code capitalize}, cada
     * palavra começa com maiúscula; com {@code addNumber}, um algarismo vai no
     * fim — para sites que exigem esses tipos.
     */
    public String generatePassphrase(int words, boolean capitalize, boolean addNumber) {
        if (words < MIN_WORDS || words > MAX_WORDS) {
            throw new IllegalArgumentException("Número de palavras fora do intervalo.");
        }
        List<String> wordlist = RecoveryPhrase.wordlist();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < words; i++) {
            if (i > 0) sb.append('-');
            String word = wordlist.get(random.nextInt(wordlist.size()));
            sb.append(capitalize ? Character.toUpperCase(word.charAt(0)) + word.substring(1) : word);
        }
        if (addNumber) {
            sb.append(NUMBERS.charAt(random.nextInt(NUMBERS.length())));
        }
        return sb.toString();
    }

    private static String strip(String group, boolean excludeAmbiguous) {
        if (!excludeAmbiguous) {
            return group;
        }
        StringBuilder sb = new StringBuilder(group.length());
        for (char c : group.toCharArray()) {
            if (AMBIGUOUS.indexOf(c) < 0) sb.append(c);
        }
        return sb.toString();
    }
}
