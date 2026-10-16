package com.revolkov.vault.service;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Recuperação pela frase: se a senha mestre nova não puder ser gravada, a
 * falha é avisada (IOException) e o cofre em disco fica exatamente como
 * estava — a frase continua abrindo, e dá para tentar de novo.
 */
class RecoveryFinishFailureTest extends VaultTestSupport {

    @Test
    void falhaAoGravarASenhaNovaNaoMudaNadaEPermiteTentarDeNovo() throws Exception {
        PasswordStorage storage = PasswordStorage.createNew("Senha-Antiga-Esquecida-1".toCharArray());
        storage.saveAll(someEntries(3));
        List<String> phrase = storage.generateRecoveryPhrase();
        byte[] before = Files.readAllBytes(vaultFile());

        PasswordStorage.RecoveredVault recovered = PasswordStorage.unlockWithRecoveryPhrase(phrase);
        // Uma PASTA no lugar do arquivo temporário: a gravação falha logo no começo.
        Path tmp = vaultDir.resolve("vault.dat.tmp");
        Files.createDirectory(tmp);
        assertThrows(IOException.class,
                () -> recovered.finishWithNewMasterPassword("Senha-Nova-Escolhida-2".toCharArray()));

        assertArrayEquals(before, Files.readAllBytes(vaultFile()));
        assertThrows(VaultCrypto.WrongPasswordException.class,
                () -> PasswordStorage.unlock("Senha-Nova-Escolhida-2".toCharArray()));
        assertSameEntries(someEntries(3), PasswordStorage.unlockWithRecoveryPhrase(phrase).peekEntries());

        // Liberada a gravação, a MESMA recuperação termina normalmente.
        Files.deleteIfExists(tmp); // (a limpeza da gravação que falhou pode já ter tirado)
        PasswordStorage done = recovered.finishWithNewMasterPassword("Senha-Nova-Escolhida-2".toCharArray());
        assertSameEntries(someEntries(3), done.loadAll());
        assertSameEntries(someEntries(3), PasswordStorage.unlock("Senha-Nova-Escolhida-2".toCharArray()).loadAll());
    }
}
