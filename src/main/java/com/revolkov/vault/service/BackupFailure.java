package com.revolkov.vault.service;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.util.Locale;

/**
 * Transforma a exceção de uma gravação de backup que falhou num MOTIVO que a
 * tela consegue explicar em linguagem simples — em vez de mostrar o texto
 * técnico do Java (às vezes em inglês, ex.: "There is not enough space on
 * the disk"). Lógica pura, sem tela, para poder ser testada.
 */
public final class BackupFailure {

    public enum Reason {
        /** Pasta/unidade não existe mais (pendrive removido, rede caiu). */
        DESTINATION_UNAVAILABLE,
        /** Sem permissão para gravar ali (pasta protegida, arquivo somente leitura). */
        NO_PERMISSION,
        /** Disco cheio. */
        NO_SPACE,
        /** Gravou, mas a leitura de volta não conferiu com o que foi gerado. */
        VERIFY_FAILED,
        /** Qualquer outra coisa — a tela mostra o detalhe técnico junto. */
        OTHER
    }

    /** Folga mínima: abaixo disso, consideramos o disco cheio. */
    static final long MIN_FREE_BYTES = 64 * 1024;

    private BackupFailure() {
    }

    public static Reason classify(IOException e, Path destination) {
        if (e instanceof PasswordStorage.BackupVerificationException) {
            return Reason.VERIFY_FAILED;
        }
        if (e instanceof AccessDeniedException) {
            return Reason.NO_PERMISSION;
        }
        Path folder = destination == null ? null : destination.toAbsolutePath().getParent();
        if (e instanceof NoSuchFileException || e instanceof NotDirectoryException
                || (folder != null && !Files.isDirectory(folder))) {
            return Reason.DESTINATION_UNAVAILABLE;
        }
        String text = messageChain(e);
        if (text.contains("not enough space") || text.contains("no space left") || text.contains("disk full")
                || text.contains("espaço insuficiente") || text.contains("espacio suficiente")
                || (folder != null && lowSpace(folder))) {
            return Reason.NO_SPACE;
        }
        if (text.contains("access is denied") || text.contains("acesso negado") || text.contains("being used by another process")
                || (e instanceof FileSystemException fse && fse.getReason() != null
                        && fse.getReason().toLowerCase(Locale.ROOT).contains("denied"))) {
            return Reason.NO_PERMISSION;
        }
        return Reason.OTHER;
    }

    private static boolean lowSpace(Path folder) {
        try {
            return Files.getFileStore(folder).getUsableSpace() < MIN_FREE_BYTES;
        } catch (IOException | RuntimeException ignored) {
            return false;
        }
    }

    private static String messageChain(Throwable t) {
        StringBuilder sb = new StringBuilder();
        for (Throwable c = t; c != null && sb.length() < 2000; c = c.getCause()) {
            if (c.getMessage() != null) {
                sb.append(c.getMessage()).append(' ');
            }
        }
        return sb.toString().toLowerCase(Locale.ROOT);
    }
}
