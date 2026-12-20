package com.revolkov.vault.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;

/** Cofre -> bytes (transferBytes) -> QR -> bytes -> backup que abre do outro lado. */
class TransferBytesTest extends VaultTestSupport {

    @Test
    void transferOpensElsewhereWithTheSamePasswordOnly() throws Exception {
        PasswordStorage storage = PasswordStorage.createNew("Senha-Do-PC-123!".toCharArray());
        storage.saveAll(someEntries(5));
        byte[] vaultBefore = Files.readAllBytes(vaultDir.resolve("vault.dat"));

        byte[] sent = storage.transferBytes();
        QrTransfer.Assembler assembler = new QrTransfer.Assembler();
        for (String frame : QrTransfer.encode(sent, QrTransfer.DEFAULT_CHUNK)) {
            assembler.accept(frame);
        }
        Path received = tempDir.resolve("recebido.rvkv");
        Files.write(received, assembler.result());

        PasswordStorage.BackupCheck check = PasswordStorage.inspectBackup(received, "Senha-Do-PC-123!".toCharArray());
        assertEquals(5, check.entryCount());
        assertSameEntries(storage.loadAll(), check.entries());
        assertThrows(VaultCrypto.WrongPasswordException.class,
                () -> PasswordStorage.inspectBackup(received, "outra".toCharArray()));
        // Não grava nada nem registra backup.
        org.junit.jupiter.api.Assertions.assertArrayEquals(vaultBefore, Files.readAllBytes(vaultDir.resolve("vault.dat")));
    }

    @Test
    void savedKeyOpensLaterTransfersWithoutThePassword() throws Exception {
        PasswordStorage storage = PasswordStorage.createNew("Senha-Do-PC-123!".toCharArray());
        storage.saveAll(someEntries(3));
        Path first = tempDir.resolve("primeiro.rvkv");
        Files.write(first, storage.transferBytes());
        byte[] key = PasswordStorage.contentKeyOf(first, "Senha-Do-PC-123!".toCharArray());

        // Depois de mais uma credencial no PC, a mesma chave abre o envio seguinte.
        storage.saveAll(someEntries(4));
        Path second = tempDir.resolve("segundo.rvkv");
        Files.write(second, storage.transferBytes());
        assertEquals(4, PasswordStorage.inspectBackupWithKey(second, key).entryCount());

        // A chave de outro cofre não abre.
        byte[] wrong = new byte[key.length];
        assertThrows(VaultCrypto.WrongPasswordException.class,
                () -> PasswordStorage.inspectBackupWithKey(second, wrong));
        assertThrows(VaultCrypto.WrongPasswordException.class,
                () -> PasswordStorage.contentKeyOf(first, "outra".toCharArray()));
    }
}
