package com.revolkov.vault.service;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Motivos de falha do backup (BackupFailure) e a leitura, ANTES do
 * desbloqueio, de "este cofre tem frase de recuperação?" usada na tela de reset.
 */
class BackupFailureTest extends VaultTestSupport {

    private Path existingFolderFile() throws IOException {
        Path folder = Files.createDirectories(tempDir.resolve("destino"));
        return folder.resolve("x.rvkv");
    }

    @Test
    void pastaQueSumiuEhDestinoIndisponivel() {
        Path gone = tempDir.resolve("pendrive-removido").resolve("x.rvkv");
        assertEquals(BackupFailure.Reason.DESTINATION_UNAVAILABLE,
                BackupFailure.classify(new FileSystemException(gone.toString(), null, "The device is not ready"), gone));
        assertEquals(BackupFailure.Reason.DESTINATION_UNAVAILABLE,
                BackupFailure.classify(new NoSuchFileException(gone.toString()), gone));
    }

    @Test
    void semPermissao() throws Exception {
        Path f = existingFolderFile();
        assertEquals(BackupFailure.Reason.NO_PERMISSION, BackupFailure.classify(new AccessDeniedException(f.toString()), f));
        assertEquals(BackupFailure.Reason.NO_PERMISSION, BackupFailure.classify(
                new FileSystemException(f.toString(), null,
                        "The process cannot access the file because it is being used by another process"), f));
    }

    @Test
    void discoCheio() throws Exception {
        Path f = existingFolderFile();
        assertEquals(BackupFailure.Reason.NO_SPACE, BackupFailure.classify(
                new FileSystemException(f.toString(), null, "There is not enough space on the disk"), f));
        assertEquals(BackupFailure.Reason.NO_SPACE,
                BackupFailure.classify(new IOException("No space left on device"), f));
    }

    @Test
    void conferenciaQueNaoBateEOutros() throws Exception {
        Path f = existingFolderFile();
        assertEquals(BackupFailure.Reason.VERIFY_FAILED,
                BackupFailure.classify(new PasswordStorage.BackupVerificationException(), f));
        assertEquals(BackupFailure.Reason.OTHER, BackupFailure.classify(new IOException("algo estranho"), f));
    }

    @Test
    void destinoSemPastaPaiNaoEhAceito() throws Exception {
        // createBackup de verdade num pendrive "removido": o motivo sai certo.
        PasswordStorage storage = PasswordStorage.createNew("Teste-Falha-123!".toCharArray());
        Path gone = tempDir.resolve("nao-existe").resolve("x.rvkv");
        IOException e = org.junit.jupiter.api.Assertions.assertThrows(IOException.class,
                () -> storage.createBackup(gone, 1_760_000_000_000L));
        assertEquals(BackupFailure.Reason.DESTINATION_UNAVAILABLE, BackupFailure.classify(e, gone));
    }

    @Test
    void cabecalhoDizSeOCofreTemFraseSemDesbloquear() throws Exception {
        assertFalse(PasswordStorage.vaultFileHasRecoveryPhrase()); // nenhum cofre ainda
        PasswordStorage storage = PasswordStorage.createNew("Teste-Frase-123!".toCharArray());
        assertFalse(PasswordStorage.vaultFileHasRecoveryPhrase());
        storage.generateRecoveryPhrase();
        assertTrue(PasswordStorage.vaultFileHasRecoveryPhrase());
        storage.removeRecoveryPhrase();
        assertFalse(PasswordStorage.vaultFileHasRecoveryPhrase());

        Files.write(vaultFile(), fixture("v2-com-frase.dat"));
        assertTrue(PasswordStorage.vaultFileHasRecoveryPhrase());
        Files.write(vaultFile(), fixture("v1-pbkdf2.dat"));
        assertFalse(PasswordStorage.vaultFileHasRecoveryPhrase()); // v1 nunca tem frase
        Files.write(vaultFile(), new byte[] {'R', 'V'});
        assertFalse(PasswordStorage.vaultFileHasRecoveryPhrase()); // truncado
    }
}
