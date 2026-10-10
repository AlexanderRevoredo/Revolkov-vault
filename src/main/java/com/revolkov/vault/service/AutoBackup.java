package com.revolkov.vault.service;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Backup automático: ao bloquear ou fechar o app, se o cofre mudou desde o
 * último backup (registrado no próprio cofre — ver BackupRecord), cria uma
 * cópia na pasta escolhida pela pessoa e mantém só as {@value #KEEP} mais
 * recentes.
 *
 * Regras de segurança:
 *   - desligado até a pessoa escolher uma pasta (nada é gravado sozinho num
 *     lugar que ela não escolheu);
 *   - a cópia é feita por PasswordStorage.createBackup (criptografada,
 *     conferida byte a byte depois de gravar);
 *   - a limpeza só apaga arquivos com o nome EXATO dos automáticos
 *     ({@link #NAME}) — um backup manual ou qualquer outro arquivo na mesma
 *     pasta nunca é tocado;
 *   - a limpeza roda só depois de uma cópia nova ter dado certo: uma falha
 *     nunca diminui o número de cópias boas que já existiam.
 */
public final class AutoBackup {

    /** Quantas cópias automáticas manter na pasta. */
    public static final int KEEP = 10;

    /** revolkov-auto-2026-10-10_141530-123.rvkv — ordem alfabética = ordem de data. */
    static final Pattern NAME = Pattern.compile("revolkov-auto-\\d{4}-\\d{2}-\\d{2}_\\d{6}-\\d{3}\\.rvkv");
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd_HHmmss-SSS");

    public enum Outcome {
        /** Nenhuma pasta escolhida: recurso desligado. */
        OFF,
        /** Cofre igual ao último backup registrado: nada a fazer. */
        UP_TO_DATE,
        /** Cópia nova criada (e as antigas além de KEEP apagadas). */
        CREATED
    }

    /** Resultado de uma rodada: o que aconteceu e, se criou, o arquivo. */
    public record Result(Outcome outcome, Path file, int pruned) {
    }

    private AutoBackup() {
    }

    /**
     * Faz o backup automático se estiver ligado e se houver alteração.
     *
     * @param folder pasta escolhida, ou null se desligado
     * @param force  true = cria mesmo sem alteração (ex.: logo ao ligar o recurso)
     * @throws IOException pasta indisponível, sem espaço, falha na conferência
     *                     — o motivo é explicado por BackupFailure.classify
     */
    public static Result runIfNeeded(PasswordStorage storage, Path folder, long now, boolean force) throws IOException {
        if (folder == null) {
            return new Result(Outcome.OFF, null, 0);
        }
        Optional<BackupRecord> last = storage.backupRecord();
        if (!force && last.isPresent() && !storage.changedSince(last.get())) {
            return new Result(Outcome.UP_TO_DATE, null, 0);
        }
        if (!Files.isDirectory(folder)) {
            throw new java.nio.file.NoSuchFileException(folder.toString(), null, "pasta do backup automático indisponível");
        }
        Path file = folder.resolve(fileName(now));
        storage.createBackup(file, now);
        return new Result(Outcome.CREATED, file, prune(folder));
    }

    static String fileName(long now) {
        return "revolkov-auto-" + STAMP.format(Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault())) + ".rvkv";
    }

    /** Apaga as cópias automáticas mais antigas além das KEEP mais novas; devolve quantas apagou. */
    static int prune(Path folder) throws IOException {
        List<Path> autos = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(folder)) {
            for (Path p : ds) {
                if (Files.isRegularFile(p) && NAME.matcher(p.getFileName().toString()).matches()) {
                    autos.add(p);
                }
            }
        }
        autos.sort(Comparator.comparing((Path p) -> p.getFileName().toString()).reversed());
        int deleted = 0;
        for (Path old : autos.subList(Math.min(KEEP, autos.size()), autos.size())) {
            try {
                Files.deleteIfExists(old);
                deleted++;
            } catch (IOException e) {
                // Uma cópia antiga que não deu para apagar (aberta em outro
                // programa, por ex.) não é motivo para falhar o backup novo.
            }
        }
        return deleted;
    }

    /** Confere que dá para gravar na pasta (cria e apaga um arquivo de teste). */
    public static void checkWritable(Path folder) throws IOException {
        Path probe = Files.createTempFile(folder, "revolkov-teste-", ".tmp");
        Files.deleteIfExists(probe);
    }
}
