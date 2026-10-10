package com.revolkov.vault.service;

import com.revolkov.vault.model.PasswordEntry;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Resumo da última verificação de vazamentos COMPLETA (todas as credenciais):
 * quando foi, quantas credenciais foram verificadas, quantas usavam senha
 * vazada e QUAIS eram. Fica guardado DENTRO do conteúdo cifrado do cofre (ver
 * PasswordStorage), não em settings.properties: "quais vazaram" é informação
 * sobre o cofre, e assim data e resultado nunca se descolam.
 *
 * No conteúdo decifrado vira uma linha de metadados:
 *
 *     \@leakcheck|1|<instante em ms>|<verificadas>|<vazadas>|<chave>,<chave>...
 *
 * O "\@" no começo nunca sai de PasswordEntry.toLine() (lá uma barra
 * invertida só aparece como \\, \|, \n ou \r), então a linha não tem como ser
 * confundida com uma credencial.
 *
 * Cada <chave> identifica uma credencial afetada por serviço + conta + senha
 * (ver keyOf). Assim a lista de afetadas sobrevive a fechar o app, e uma
 * credencial cuja senha foi TROCADA depois some da lista sozinha — que é
 * exatamente o que se quer.
 */
public record LeakCheckSummary(long checkedAt, int checked, int pwned, Set<String> affectedKeys) {

    /** Início de toda linha de metadados no conteúdo do cofre. */
    static final String META_PREFIX = "\\@";
    static final String LINE_PREFIX = META_PREFIX + "leakcheck|";
    private static final String VERSION = "1";
    private static final Pattern KEY = Pattern.compile("[0-9a-f]{32}");

    public LeakCheckSummary {
        affectedKeys = Set.copyOf(affectedKeys);
        if (checkedAt <= 0 || checked < 0 || pwned < 0 || pwned > checked
                || affectedKeys.size() > pwned
                || !affectedKeys.stream().allMatch(k -> KEY.matcher(k).matches())) {
            throw new IllegalArgumentException("Resumo de verificação inválido");
        }
    }

    /** Monta o resumo a partir das credenciais verificadas e das que vazaram. */
    public static LeakCheckSummary of(long checkedAt, int checked, List<PasswordEntry> pwnedEntries) {
        return new LeakCheckSummary(checkedAt, checked, pwnedEntries.size(),
                Set.copyOf(pwnedEntries.stream().map(LeakCheckSummary::keyOf).toList()));
    }

    public boolean anyPwned() {
        return pwned > 0;
    }

    /** true = esta credencial (com esta mesma senha) estava entre as vazadas. */
    public boolean affects(PasswordEntry entry) {
        return affectedKeys.contains(keyOf(entry));
    }

    /**
     * SHA-256 de serviço + conta + senha, cortado em 16 bytes. Não precisa
     * esconder nada (mora dentro do conteúdo cifrado, ao lado da própria
     * senha); só precisa ser estável e mudar quando a senha mudar.
     */
    static String keyOf(PasswordEntry entry) {
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            byte[] digest = sha.digest((entry.getService() + "\u0000" + entry.getAccount() + "\u0000"
                    + entry.getPassword()).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(Arrays.copyOf(digest, 16));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e); // SHA-256 existe em toda JVM
        }
    }

    String toLine() {
        return LINE_PREFIX + VERSION + "|" + checkedAt + "|" + checked + "|" + pwned
                + "|" + String.join(",", affectedKeys.stream().sorted().toList());
    }

    /**
     * O caminho inverso de toLine(). Linha estragada ou de uma versão futura
     * do resumo = vazio (o app mostra "nenhuma verificação"), nunca exceção:
     * um resumo ilegível não pode fazer o cofre parecer danificado.
     */
    static Optional<LeakCheckSummary> fromLine(String line) {
        if (line == null || !line.startsWith(LINE_PREFIX)) {
            return Optional.empty();
        }
        String[] parts = line.substring(LINE_PREFIX.length()).split("\\|", -1);
        if (parts.length != 5 || !VERSION.equals(parts[0])) {
            return Optional.empty();
        }
        try {
            Set<String> keys = parts[4].isEmpty() ? Set.of() : Set.of(parts[4].split(","));
            return Optional.of(new LeakCheckSummary(
                    Long.parseLong(parts[1]), Integer.parseInt(parts[2]), Integer.parseInt(parts[3]), keys));
        } catch (IllegalArgumentException e) { // NumberFormatException e chave repetida incluídas
            return Optional.empty();
        }
    }
}
