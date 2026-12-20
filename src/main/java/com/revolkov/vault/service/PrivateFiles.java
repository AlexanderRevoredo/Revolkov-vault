package com.revolkov.vault.service;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Set;

/**
 * Arquivos que só o dono pode ler. No Windows a pasta do usuário já é
 * fechada para os outros; no Linux, um arquivo novo costuma nascer legível
 * por todos (umask), então a permissão precisa ser pedida.
 */
public final class PrivateFiles {

    private static final boolean POSIX = FileSystems.getDefault().supportedFileAttributeViews().contains("posix");
    private static final Set<PosixFilePermission> DIR = PosixFilePermissions.fromString("rwx------");
    private static final Set<PosixFilePermission> FILE = PosixFilePermissions.fromString("rw-------");

    private PrivateFiles() {
    }

    /**
     * Cria a pasta do cofre (se preciso) e tira o acesso de grupo e outros,
     * também numa pasta que já existia (copiada do Windows, por exemplo). Com
     * a pasta fechada, ninguém alcança os arquivos de dentro.
     */
    public static void createDirectory(Path dir) throws IOException {
        Files.createDirectories(dir);
        if (!POSIX) {
            return;
        }
        try {
            Set<PosixFilePermission> current = Files.getPosixFilePermissions(dir);
            // Só TIRA permissões: uma pasta que o dono deixou somente leitura continua assim.
            if (current.retainAll(DIR)) {
                Files.setPosixFilePermissions(dir, current);
            }
        } catch (IOException | UnsupportedOperationException e) {
            // Disco sem permissões do Unix (pendrive FAT/exFAT): o app ainda funciona.
            AppLog.plain("não foi possível restringir a pasta do cofre ao dono", e);
        }
    }

    /** Grava (substituindo) um arquivo que já nasce só com permissão do dono. */
    public static void write(Path file, byte[] bytes) throws IOException {
        if (!POSIX) {
            Files.write(file, bytes);
            return;
        }
        try (SeekableByteChannel ch = Files.newByteChannel(file,
                Set.of(StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING),
                PosixFilePermissions.asFileAttribute(FILE))) {
            try {
                Files.setPosixFilePermissions(file, FILE); // arquivo que já existia: antes de escrever
            } catch (IOException | UnsupportedOperationException e) {
                AppLog.plain("não foi possível restringir o arquivo ao dono", e);
            }
            ByteBuffer buf = ByteBuffer.wrap(bytes);
            while (buf.hasRemaining()) {
                ch.write(buf);
            }
        }
    }
}
