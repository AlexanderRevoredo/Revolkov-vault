package com.revolkov.vault.service;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Frase de recuperação: {@value #WORD_COUNT} palavras sorteadas da lista
 * BIP-39 (o mesmo padrão de carteiras cripto), usada como uma SEGUNDA forma
 * de destravar o cofre, além da senha mestre — ver PasswordStorage, que
 * guarda um "slot" de recuperação embrulhando a mesma chave de conteúdo com
 * esta frase, do mesmo jeito que o slot da senha mestre embrulha com a senha.
 *
 * A lista de 2048 palavras é o texto padrão do BIP-39 (repositório
 * bitcoin/bips no GitHub, domínio público — um padrão técnico, não uma
 * marca), embutida em /wordlists/bip39-english.txt. Nenhuma chamada de
 * rede: mesmo princípio de sempre.
 */
public final class RecoveryPhrase {

    /** 10 palavras de uma lista de 2048 = 110 bits de entropia — bem mais forte que uma senha mestre típica. */
    public static final int WORD_COUNT = 10;

    private static final List<String> WORDS = loadWordlist();
    private static final SecureRandom RANDOM = new SecureRandom();

    private RecoveryPhrase() {
        // classe utilitária: só métodos estáticos
    }

    /** Sorteia uma frase nova de {@value #WORD_COUNT} palavras, sem repetição. */
    public static List<String> generate() {
        List<String> pool = new ArrayList<>(WORDS);
        List<String> chosen = new ArrayList<>(WORD_COUNT);
        for (int i = 0; i < WORD_COUNT; i++) {
            int index = RANDOM.nextInt(pool.size());
            chosen.add(pool.remove(index));
        }
        return chosen;
    }

    /**
     * Forma canônica da frase para derivar a chave: minúsculas, uma palavra
     * por espaço, sem espaços nas pontas. Sem essa normalização, capitalização
     * ou espaço a mais na hora de digitar de volta a frase (meses depois, sob
     * estresse de ter esquecido a senha) impediria o cofre de abrir à toa.
     *
     * Devolve char[] (não String) para permitir apagar da memória depois do
     * uso — mesmo motivo do char[] da senha mestre em VaultCrypto.deriveKey.
     */
    public static char[] normalize(List<String> words) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < words.size(); i++) {
            if (i > 0) {
                sb.append(' ');
            }
            sb.append(words.get(i).strip().toLowerCase(Locale.ROOT));
        }
        char[] result = new char[sb.length()];
        sb.getChars(0, sb.length(), result, 0);
        return result;
    }

    /**
     * Separa o texto digitado pelo usuário (palavras separadas por espaço,
     * vírgula ou quebra de linha — qualquer coisa que a pessoa tenha colado)
     * numa lista de palavras, já em minúsculas.
     */
    public static List<String> parse(String typed) {
        if (typed == null || typed.isBlank()) {
            return List.of();
        }
        List<String> words = new ArrayList<>();
        for (String token : typed.trim().split("[\\s,]+")) {
            if (!token.isBlank()) {
                words.add(token.strip().toLowerCase(Locale.ROOT));
            }
        }
        return words;
    }

    /** A lista BIP-39 inteira (2048 palavras, imutável) — reaproveitada pelo gerador de frase-senha. */
    static List<String> wordlist() {
        return WORDS;
    }

    private static List<String> loadWordlist() {
        try (InputStream in = RecoveryPhrase.class.getResourceAsStream("/wordlists/bip39-english.txt")) {
            if (in == null) {
                throw new IllegalStateException("Lista de palavras de recuperação não encontrada no app.");
            }
            List<String> words = new ArrayList<>(2048);
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (!line.isBlank()) {
                        words.add(line.strip());
                    }
                }
            }
            return List.copyOf(words);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
