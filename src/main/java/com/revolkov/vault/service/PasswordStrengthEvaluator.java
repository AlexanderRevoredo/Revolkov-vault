package com.revolkov.vault.service;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Estima quão difícil uma senha é de adivinhar, em BITS de entropia — sem
 * rede, sem nada além da própria senha e de uma lista pequena embutida de
 * senhas comuns (/wordlists/common-passwords.txt).
 *
 * A conta parte do clássico "tamanho do conjunto de caracteres × comprimento"
 * (cada caractere vale log2(conjunto) bits), mas trechos previsíveis valem
 * quase nada:
 *  - palavra da lista de comuns (mesmo com maiúsculas ou trocas 0→o, @→a…):
 *    o trecho inteiro vale só "qual palavra da lista" + 1 bit por variação;
 *  - repetição de algo que já apareceu ("Senha123!Senha123!", "aaaa");
 *  - sequências ("abc", "123", "987") e vizinhos de teclado ("qwer", "asdf").
 *
 * Continua sendo heurística — mas não chama mais "Password1!" de forte.
 * Devolve um NÍVEL; o texto mostrado é traduzido por quem chama.
 */
public class PasswordStrengthEvaluator {

    public enum Level { NONE, VERY_WEAK, WEAK, FAIR, STRONG, VERY_STRONG }

    /**
     * level:    a nota (NONE = campo vazio)
     * bits:     entropia estimada
     * common:   a senha inteira é (uma variação trivial de) uma senha comum
     * color:    cor (hexadecimal) da barra e do rótulo
     * fraction: de 0.0 a 1.0, o quanto a barra deve preencher
     */
    public record Result(Level level, double bits, boolean common, String color, double fraction) {
    }

    // Faixas em bits. Referência: 40 bits caem em horas num ataque offline
    // a um hash rápido; 80+ ficam fora de alcance prático.
    private static final double WEAK_FROM = 28;
    private static final double FAIR_FROM = 40;
    private static final double STRONG_FROM = 60;
    private static final double VERY_STRONG_FROM = 80;

    private static final String[] KEYBOARD_ROWS = {
            "1234567890", "qwertyuiop", "asdfghjkl", "zxcvbnm"};

    private static final Set<String> COMMON = loadCommon();
    /** Só palavras com 4+ letras são procuradas DENTRO da senha (as curtas dariam falso positivo). */
    private static final List<String> COMMON_SUBSTRINGS = COMMON.stream()
            .filter(w -> w.length() >= 4)
            .sorted(Comparator.comparingInt(String::length).reversed())
            .toList();
    private static final double COMMON_BITS = log2(COMMON.size());

    public Result evaluate(String password) {
        if (password == null || password.isEmpty()) {
            return new Result(Level.NONE, 0, false, "#24304a", 0);
        }
        double bits = estimateBits(password);
        boolean common = isCommon(password);

        Level level;
        if (common || bits < WEAK_FROM) level = Level.VERY_WEAK;
        else if (bits < FAIR_FROM) level = Level.WEAK;
        else if (bits < STRONG_FROM) level = Level.FAIR;
        else if (bits < VERY_STRONG_FROM) level = Level.STRONG;
        else level = Level.VERY_STRONG;
        // Curta demais não passa de "fraca", não importa a variedade.
        if (password.codePointCount(0, password.length()) < 8 && level.compareTo(Level.WEAK) > 0) {
            level = Level.WEAK;
        }

        return switch (level) {
            case VERY_WEAK -> new Result(level, bits, common, "#ff4d4f", 0.2);
            case WEAK -> new Result(level, bits, common, "#ff8c42", 0.4);
            case FAIR -> new Result(level, bits, common, "#ffd93d", 0.6);
            case STRONG -> new Result(level, bits, common, "#4ade80", 0.8);
            default -> new Result(level, bits, common, "#22c55e", 1.0);
        };
    }

    /** A senha inteira (sem números/símbolos nas pontas, desfazendo leet) está na lista de comuns. */
    public boolean isCommon(String password) {
        String lower = password.toLowerCase(Locale.ROOT);
        if (COMMON.contains(lower)) {
            return true;
        }
        String core = lower.replaceAll("^[^\\p{L}]+|[^\\p{L}]+$", "");
        boolean coreCounts = !core.isEmpty() && !hasManyExtras(lower, core);
        for (char one : new char[]{'i', 'l'}) {
            if (COMMON.contains(unleet(lower, one)) || (coreCounts && COMMON.contains(unleet(core, one)))) {
                return true;
            }
        }
        return false;
    }

    /** "Password1!" ainda é "password"; "password-k7#Qz9" já não é só isso. */
    private static boolean hasManyExtras(String lower, String core) {
        return lower.length() - core.length() > 4;
    }

    double estimateBits(String password) {
        String lower = password.toLowerCase(Locale.ROOT);
        int n = password.length();
        double perChar = log2(poolSize(password));
        Double[] spanBits = new Double[n]; // bits atribuídos a um trecho inteiro, no índice inicial
        boolean[] covered = new boolean[n];

        // 1) Repetições de um trecho (3+) que já apareceu antes, sem diferenciar maiúsculas.
        for (int i = 1; i < n; i++) {
            if (covered[i]) continue;
            int best = 0;
            for (int j = 0; j < i; j++) {
                int len = 0;
                while (i + len < n && lower.charAt(j + len) == lower.charAt(i + len)) len++;
                best = Math.max(best, len);
            }
            if (best >= 3) {
                mark(covered, spanBits, i, best, 1 + log2(best));
                i += best - 1;
            }
        }

        // 2) Palavras comuns (também com 0→o, 3→e, @→a, 1→i/l…).
        for (String variant : List.of(unleet(lower, 'i'), unleet(lower, 'l'))) {
            for (String word : COMMON_SUBSTRINGS) {
                int from = 0;
                int at;
                while ((at = variant.indexOf(word, from)) >= 0) {
                    from = at + 1;
                    if (anyCovered(covered, at, word.length())) continue;
                    String original = password.substring(at, at + word.length());
                    double variation = 0;
                    if (!original.equals(original.toLowerCase(Locale.ROOT))) variation += 1;
                    if (!lower.substring(at, at + word.length()).equals(word)) variation += 1;
                    mark(covered, spanBits, at, word.length(), COMMON_BITS + variation);
                }
            }
        }

        // 3) O resto, caractere a caractere.
        double total = 0;
        for (int i = 0; i < n; i++) {
            if (spanBits[i] != null) total += spanBits[i];
            if (covered[i]) continue;
            char c = lower.charAt(i);
            if (i > 0 && !covered[i - 1]) {
                char prev = lower.charAt(i - 1);
                if (c == prev) {
                    total += password.charAt(i) == password.charAt(i - 1) ? 1 : 2;
                    continue;
                }
                if (Math.abs(c - prev) == 1 && sameClass(c, prev)) {
                    total += 1;
                    continue;
                }
                if (keyboardNeighbors(prev, c)) {
                    total += 1.5;
                    continue;
                }
            }
            total += perChar;
        }
        return total;
    }

    /** O máximo que esta senha valeria sem nenhum padrão: tamanho × log2(conjunto). */
    double maxBits(String password) {
        return password.length() * log2(poolSize(password));
    }

    private static void mark(boolean[] covered, Double[] spanBits, int start, int len, double bits) {
        for (int k = start; k < start + len; k++) covered[k] = true;
        spanBits[start] = bits;
    }

    private static boolean anyCovered(boolean[] covered, int start, int len) {
        for (int k = start; k < start + len; k++) {
            if (covered[k]) return true;
        }
        return false;
    }

    private static int poolSize(String password) {
        boolean lower = false, upper = false, digit = false, symbol = false, other = false;
        for (int i = 0; i < password.length(); i++) {
            char c = password.charAt(i);
            if (c >= 'a' && c <= 'z') lower = true;
            else if (c >= 'A' && c <= 'Z') upper = true;
            else if (c >= '0' && c <= '9') digit = true;
            else if (c < 128) symbol = true;
            else other = true;
        }
        int pool = (lower ? 26 : 0) + (upper ? 26 : 0) + (digit ? 10 : 0) + (symbol ? 33 : 0) + (other ? 64 : 0);
        return Math.max(pool, 2);
    }

    private static boolean sameClass(char a, char b) {
        return (Character.isLetter(a) && Character.isLetter(b)) || (Character.isDigit(a) && Character.isDigit(b));
    }

    private static boolean keyboardNeighbors(char a, char b) {
        for (String row : KEYBOARD_ROWS) {
            int ia = row.indexOf(a);
            int ib = row.indexOf(b);
            if (ia >= 0 && ib >= 0 && Math.abs(ia - ib) == 1) return true;
        }
        return false;
    }

    /** Desfaz as trocas "leet" mais comuns; o '1' vira {@code one} ('i' ou 'l'). Mesmo tamanho da entrada. */
    private static String unleet(String lower, char one) {
        StringBuilder sb = new StringBuilder(lower.length());
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            sb.append(switch (c) {
                case '0' -> 'o';
                case '1', '!' -> one;
                case '3' -> 'e';
                case '4', '@' -> 'a';
                case '5', '$' -> 's';
                case '7' -> 't';
                default -> c;
            });
        }
        return sb.toString();
    }

    private static double log2(double x) {
        return Math.log(x) / Math.log(2);
    }

    private static Set<String> loadCommon() {
        try (InputStream in = PasswordStrengthEvaluator.class.getResourceAsStream("/wordlists/common-passwords.txt")) {
            if (in == null) {
                throw new IllegalStateException("Lista de senhas comuns não encontrada no app.");
            }
            List<String> words = new ArrayList<>();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    String w = line.strip();
                    if (!w.isEmpty() && !w.startsWith("#")) {
                        words.add(w.toLowerCase(Locale.ROOT));
                    }
                }
            }
            return Set.copyOf(new HashSet<>(words));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
