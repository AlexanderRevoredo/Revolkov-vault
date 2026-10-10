package com.revolkov.vault.service;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Os cofres em src/test/resources/fixtures foram gerados com o código ANTERIOR
 * a estas correções. Eles precisam continuar abrindo, com as mesmas
 * credenciais, pela senha e pela frase — e o arquivo não pode mudar de formato.
 */
class FixtureCompatibilityTest extends VaultTestSupport {

    @Test
    void v2SemFraseAbrePelaSenha() throws Exception {
        byte[] original = fixture("v2-sem-frase.dat");
        Files.write(vaultFile(), original);

        PasswordStorage storage = PasswordStorage.unlock(FIXTURE_PASSWORD_1.toCharArray());

        assertSameEntries(fixtureEntries("A"), storage.loadAll());
        assertFalse(storage.hasRecoveryPhrase());
        assertFalse(storage.wasOpenedFromBackup());
        // Abrir não regrava nada (KDF já é o atual): o arquivo fica byte a byte igual.
        assertArrayEquals(original, Files.readAllBytes(vaultFile()));
    }

    @Test
    void v2ComFraseAbrePelaSenhaEPelaFrase() throws Exception {
        Files.write(vaultFile(), fixture("v2-com-frase.dat"));

        PasswordStorage storage = PasswordStorage.unlock(FIXTURE_PASSWORD_2.toCharArray());
        assertSameEntries(fixtureEntries("B"), storage.loadAll());
        assertTrue(storage.hasRecoveryPhrase());

        PasswordStorage.RecoveredVault recovered = PasswordStorage.unlockWithRecoveryPhrase(fixturePhrase());
        assertSameEntries(fixtureEntries("B"), recovered.peekEntries());
    }

    @Test
    void senhaErradaNaoAbreOsExemplos() throws Exception {
        Files.write(vaultFile(), fixture("v2-com-frase.dat"));
        assertThrows(VaultCrypto.WrongPasswordException.class,
                () -> PasswordStorage.unlock("errada".toCharArray()));
        assertThrows(VaultCrypto.WrongPasswordException.class,
                () -> PasswordStorage.unlockWithRecoveryPhrase(
                        Arrays.asList("abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon".split(" "))));
    }

    @Test
    void backupRvkvRestauraComAsMesmasCredenciais() throws Exception {
        Path backup = tempDir.resolve("backup.rvkv");
        Files.write(backup, fixture("backup.rvkv"));

        PasswordStorage.BackupCheck check = PasswordStorage.inspectBackup(backup, FIXTURE_PASSWORD_3.toCharArray());
        assertEquals(3, check.entryCount());

        PasswordStorage restored = PasswordStorage.restoreFromBackup(check, FIXTURE_PASSWORD_3.toCharArray());
        assertSameEntries(fixtureEntries("C"), restored.loadAll());

        PasswordStorage reopened = PasswordStorage.unlock(FIXTURE_PASSWORD_3.toCharArray());
        assertSameEntries(fixtureEntries("C"), reopened.loadAll());
    }

    @Test
    void gravarDeNovoMantemOFormatoV2EAsLinhas() throws Exception {
        Files.write(vaultFile(), fixture("v2-com-frase.dat"));
        PasswordStorage storage = PasswordStorage.unlock(FIXTURE_PASSWORD_2.toCharArray());
        storage.saveAll(storage.loadAll());

        byte[] rewritten = Files.readAllBytes(vaultFile());
        assertArrayEquals(new byte[]{'R', 'V', 'K', 'V', 2, 1}, Arrays.copyOf(rewritten, 6));
        // Mesmos slots (senha e frase), byte a byte: só o CONTEÚDO cifrado
        // muda — ele passou para o formato interno v3 (JSON por linha), que é
        // maior que as linhas antigas, por isso o tamanho não é comparado.
        int header = 6 + 2 * 89;
        assertArrayEquals(Arrays.copyOf(fixture("v2-com-frase.dat"), header), Arrays.copyOf(rewritten, header));

        assertSameEntries(fixtureEntries("B"), PasswordStorage.unlock(FIXTURE_PASSWORD_2.toCharArray()).loadAll());
        assertSameEntries(fixtureEntries("B"), PasswordStorage.unlockWithRecoveryPhrase(fixturePhrase()).peekEntries());
    }
}
