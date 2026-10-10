package com.revolkov.vault.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Registro do último backup criado DESTE cofre: quando, com que nome de
 * arquivo, e uma impressão digital (hash) das credenciais naquele momento.
 *
 * Mora DENTRO do conteúdo cifrado, como o resumo da verificação de
 * vazamentos (mesmo prefixo de metadados "\@" — ver LeakCheckSummary):
 *
 *     \@backup|1|<instante em ms>|<nome do arquivo em Base64>|<hash>
 *
 * Por estar no cofre (e não em settings.properties), o registro acompanha o
 * cofre certo: um cofre novo depois de uma redefinição não tem registro; um
 * cofre restaurado traz o registro que ele mesmo tinha quando o backup foi
 * criado — o arquivo de backup é gravado JÁ com o seu próprio registro.
 *
 * O hash é das linhas das credenciais em ordem alfabética (então só reordenar
 * a lista não conta como alteração). Não esconde nada de ninguém: fica no
 * mesmo bloco cifrado das próprias senhas; serve só para responder "mudou
 * alguma coisa desde o backup?" com certeza, incluindo exclusões e edições.
 */
public record BackupRecord(long createdAt, String fileName, String contentHash) {

    static final String LINE_PREFIX = LeakCheckSummary.META_PREFIX + "backup|";
    private static final String VERSION = "1";
    private static final Pattern HASH = Pattern.compile("[0-9a-f]{64}");

    public BackupRecord {
        if (createdAt <= 0 || fileName == null || fileName.isBlank()
                || contentHash == null || !HASH.matcher(contentHash).matches()) {
            throw new IllegalArgumentException("Registro de backup inválido");
        }
    }

    /** Impressão digital das linhas de credenciais (já no formato do cofre). */
    static String hashOf(List<String> entryLines) {
        List<String> sorted = new ArrayList<>(entryLines);
        sorted.sort(null);
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            for (String line : sorted) {
                sha.update(line.getBytes(StandardCharsets.UTF_8));
                sha.update((byte) '\n');
            }
            return HexFormat.of().formatHex(sha.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e); // SHA-256 existe em toda JVM
        }
    }

    String toLine() {
        String name = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(fileName.getBytes(StandardCharsets.UTF_8));
        return LINE_PREFIX + VERSION + "|" + createdAt + "|" + name + "|" + contentHash;
    }

    /** Linha estragada ou de versão futura = vazio, nunca exceção (ver LeakCheckSummary). */
    static Optional<BackupRecord> fromLine(String line) {
        if (line == null || !line.startsWith(LINE_PREFIX)) {
            return Optional.empty();
        }
        String[] parts = line.substring(LINE_PREFIX.length()).split("\\|", -1);
        if (parts.length != 4 || !VERSION.equals(parts[0])) {
            return Optional.empty();
        }
        try {
            String name = new String(Base64.getUrlDecoder().decode(parts[2]), StandardCharsets.UTF_8);
            return Optional.of(new BackupRecord(Long.parseLong(parts[1]), name, parts[3]));
        } catch (IllegalArgumentException e) { // número ou Base64 inválidos
            return Optional.empty();
        }
    }
}
