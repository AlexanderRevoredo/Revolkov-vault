package com.revolkov.vault.service;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.SecureRandom;
import java.util.UUID;

/**
 * "Apagar com segurança" um arquivo que o app acabou de criar (a exportação
 * CSV sem criptografia): sobrescreve o conteúdo com bytes aleatórios, força a
 * gravação no disco, troca o nome por um aleatório e só então apaga.
 *
 * Limite honesto (dito também na tela): em SSD, pendrive, pasta sincronizada
 * com a nuvem ou com histórico de versões, o sistema pode guardar cópias
 * antigas em outro lugar — a sobrescrita não alcança essas cópias. Mesmo
 * assim é bem melhor do que só mandar para a Lixeira do Windows.
 */
public final class SecureDelete {

    private SecureDelete() {
    }

    public static void overwriteAndDelete(Path file) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("não é um arquivo comum: " + file.getFileName());
        }
        SecureRandom random = new SecureRandom();
        long size = Files.size(file);
        try (FileChannel ch = FileChannel.open(file, StandardOpenOption.WRITE)) {
            byte[] chunk = new byte[64 * 1024];
            long written = 0;
            while (written < size) {
                random.nextBytes(chunk);
                int n = (int) Math.min(chunk.length, size - written);
                ByteBuffer buf = ByteBuffer.wrap(chunk, 0, n);
                while (buf.hasRemaining()) {
                    written += ch.write(buf, written);
                }
            }
            ch.force(true);
        }
        Path renamed = file.resolveSibling(UUID.randomUUID().toString().replace("-", "") + ".tmp");
        Files.move(file, renamed);
        Files.delete(renamed);
    }
}
