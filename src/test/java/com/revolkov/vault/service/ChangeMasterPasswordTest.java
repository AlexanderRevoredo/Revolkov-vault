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
 * Trocar a senha mestre reembrulha a MESMA dek: as credenciais e a frase de
 * recuperação continuam; a senha antiga deixa de abrir vault.dat e vault.bak;
 * backups .rvkv exportados ANTES continuam abrindo com a senha antiga (é o
 * que a tela avisa).
 */
class ChangeMasterPasswordTest extends VaultTestSupport {

    private static final String NEW_PASSWORD = "nova-Senha-Mestre-42";

    @Test
    void trocaPreservaTudoEASenhaAntigaParaDeAbrir() throws Exception {
        Files.write(vaultFile(), fixture("v2-com-frase.dat"));
        PasswordStorage storage = PasswordStorage.unlock(FIXTURE_PASSWORD_2.toCharArray());

        // Backup externo feito ANTES da troca.
        Path externalBackup = tempDir.resolve("antes-da-troca.rvkv");
        storage.exportEncryptedCopy(externalBackup);

        storage.changeMasterPassword(FIXTURE_PASSWORD_2.toCharArray(), NEW_PASSWORD.toCharArray());

        // Em memória: a nova confere, a antiga não; as credenciais são as mesmas.
        assertTrue(storage.matchesPassword(NEW_PASSWORD.toCharArray()));
        assertFalse(storage.matchesPassword(FIXTURE_PASSWORD_2.toCharArray()));
        assertSameEntries(fixtureEntries("B"), storage.loadAll());
        assertTrue(storage.hasRecoveryPhrase());

        // A nova abre o cofre, com todas as credenciais.
        assertSameEntries(fixtureEntries("B"), PasswordStorage.unlock(NEW_PASSWORD.toCharArray()).loadAll());

        // A antiga não abre nem o vault.dat nem o vault.bak (unlock tenta os dois).
        assertThrows(VaultCrypto.WrongPasswordException.class,
                () -> PasswordStorage.unlock(FIXTURE_PASSWORD_2.toCharArray()));
        assertOldPasswordDoesNotOpen(vaultDir.resolve("vault.bak"));
        assertOldPasswordDoesNotOpen(vaultFile());

        // A frase de recuperação continua abrindo.
        PasswordStorage.RecoveredVault recovered = PasswordStorage.unlockWithRecoveryPhrase(fixturePhrase());
        assertSameEntries(fixtureEntries("B"), recovered.peekEntries());

        // O backup externo feito antes continua abrindo com a senha ANTIGA, e não com a nova.
        PasswordStorage.BackupCheck check = PasswordStorage.inspectBackup(externalBackup, FIXTURE_PASSWORD_2.toCharArray());
        assertEquals(3, check.entryCount());
        assertThrows(VaultCrypto.WrongPasswordException.class,
                () -> PasswordStorage.inspectBackup(externalBackup, NEW_PASSWORD.toCharArray()));
    }

    @Test
    void formatoDoArquivoNaoMuda() throws Exception {
        byte[] original = fixture("v2-com-frase.dat");
        Files.write(vaultFile(), original);
        PasswordStorage storage = PasswordStorage.unlock(FIXTURE_PASSWORD_2.toCharArray());
        storage.changeMasterPassword(FIXTURE_PASSWORD_2.toCharArray(), NEW_PASSWORD.toCharArray());

        byte[] rewritten = Files.readAllBytes(vaultFile());
        assertArrayEquals(new byte[]{'R', 'V', 'K', 'V', 2, 1}, Arrays.copyOf(rewritten, 6));
        assertEquals(original.length, rewritten.length);
    }

    @Test
    void senhaAtualErradaNaoMudaNada() throws Exception {
        byte[] original = fixture("v2-sem-frase.dat");
        Files.write(vaultFile(), original);
        PasswordStorage storage = PasswordStorage.unlock(FIXTURE_PASSWORD_1.toCharArray());

        assertThrows(VaultCrypto.WrongPasswordException.class,
                () -> storage.changeMasterPassword("errada".toCharArray(), NEW_PASSWORD.toCharArray()));

        assertArrayEquals(original, Files.readAllBytes(vaultFile()));
        assertTrue(storage.matchesPassword(FIXTURE_PASSWORD_1.toCharArray()));
        assertSameEntries(fixtureEntries("A"), PasswordStorage.unlock(FIXTURE_PASSWORD_1.toCharArray()).loadAll());
    }

    @Test
    void cofreSemFraseTambemTroca() throws Exception {
        Files.write(vaultFile(), fixture("v2-sem-frase.dat"));
        PasswordStorage storage = PasswordStorage.unlock(FIXTURE_PASSWORD_1.toCharArray());
        storage.changeMasterPassword(FIXTURE_PASSWORD_1.toCharArray(), NEW_PASSWORD.toCharArray());

        assertFalse(storage.hasRecoveryPhrase());
        assertSameEntries(fixtureEntries("A"), PasswordStorage.unlock(NEW_PASSWORD.toCharArray()).loadAll());
        assertThrows(VaultCrypto.WrongPasswordException.class,
                () -> PasswordStorage.unlock(FIXTURE_PASSWORD_1.toCharArray()));
        assertOldPasswordDoesNotOpen(vaultDir.resolve("vault.bak"));
    }

    @Test
    void salvarDepoisDaTrocaContinuaComASenhaNova() throws Exception {
        Files.write(vaultFile(), fixture("v2-com-frase.dat"));
        PasswordStorage storage = PasswordStorage.unlock(FIXTURE_PASSWORD_2.toCharArray());
        storage.changeMasterPassword(FIXTURE_PASSWORD_2.toCharArray(), NEW_PASSWORD.toCharArray());
        storage.saveAll(someEntries(4));

        assertSameEntries(someEntries(4), PasswordStorage.unlock(NEW_PASSWORD.toCharArray()).loadAll());
        assertOldPasswordDoesNotOpen(vaultDir.resolve("vault.bak"));
        assertSameEntries(someEntries(4), PasswordStorage.unlockWithRecoveryPhrase(fixturePhrase()).peekEntries());
    }

    /** Abre o arquivo sozinho, numa pasta à parte, para provar que a senha antiga não serve para ELE. */
    private void assertOldPasswordDoesNotOpen(Path file) throws Exception {
        assertTrue(Files.exists(file), file + " deveria existir");
        Path isolated = tempDir.resolve("isolado-" + file.getFileName());
        Files.createDirectories(isolated);
        Files.copy(file, isolated.resolve("vault.dat"));
        String previous = System.getProperty("vault.dir");
        System.setProperty("vault.dir", isolated.toString());
        try {
            assertThrows(VaultCrypto.WrongPasswordException.class,
                    () -> PasswordStorage.unlock(FIXTURE_PASSWORD_1.toCharArray()));
            assertThrows(VaultCrypto.WrongPasswordException.class,
                    () -> PasswordStorage.unlock(FIXTURE_PASSWORD_2.toCharArray()));
            assertFalse(PasswordStorage.unlock(NEW_PASSWORD.toCharArray()).loadAll().isEmpty());
        } finally {
            System.setProperty("vault.dir", previous);
        }
    }
}
