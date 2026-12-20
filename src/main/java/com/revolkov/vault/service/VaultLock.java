package com.revolkov.vault.service;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * Garante que só UMA instância do app usa a pasta do cofre por vez.
 *
 * Duas janelas abertas ao mesmo tempo gravariam o cofre inteiro cada uma com
 * a sua própria lista em memória — a última a salvar apagaria em silêncio o
 * que a outra acabou de gravar. Por isso o app pega um FileLock do sistema
 * operacional num arquivo "vault.lock" logo ao abrir, e a segunda instância,
 * sem conseguir a trava, avisa e encerra.
 *
 * O lock é do sistema operacional: se o processo morrer (fechado à força,
 * queda de energia), ele some junto — nunca fica uma trava "presa". O
 * arquivo vault.lock em si pode ficar na pasta; ele não guarda nada.
 */
public final class VaultLock implements AutoCloseable {

    public static final String FILE_NAME = "vault.lock";

    private final FileChannel channel;
    private final FileLock lock;

    private VaultLock(FileChannel channel, FileLock lock) {
        this.channel = channel;
        this.lock = lock;
    }

    /**
     * Tenta pegar a trava da pasta. Devolve null se outra instância já a
     * tem. IOException = não deu nem para criar o arquivo de trava (pasta
     * sem permissão, por exemplo) — o app então NÃO abre (ver
     * MainApp.acquireInstanceLock): sem trava não há proteção.
     */
    public static VaultLock tryAcquire(Path vaultDir) throws IOException {
        PrivateFiles.createDirectory(vaultDir);
        FileChannel channel = FileChannel.open(vaultDir.resolve(FILE_NAME),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        try {
            FileLock lock = channel.tryLock();
            if (lock == null) {
                channel.close();
                return null;
            }
            return new VaultLock(channel, lock);
        } catch (OverlappingFileLockException e) {
            // A trava já é DESTE processo (outro VaultLock aberto aqui mesmo).
            channel.close();
            return null;
        } catch (IOException | RuntimeException e) {
            channel.close();
            throw e;
        }
    }

    /** Solta a trava. No app ela é mantida até o processo terminar. */
    @Override
    public void close() throws IOException {
        try {
            lock.release();
        } finally {
            channel.close();
        }
    }
}
