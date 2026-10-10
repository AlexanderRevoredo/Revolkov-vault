package com.revolkov.vault.service;

import com.revolkov.vault.model.PasswordEntry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Cofres nos formatos ANTIGOS do arquivo criptografado — gerados por um
 * programa à parte que não usa o código do app (ver
 * fixtures/GenLegacy.java.txt e fixtures/README.md):
 *
 *   - pre-cabecalho-pbkdf2.dat: [salt][IV][dados], PBKDF2 65536, linhas de 8 campos;
 *   - v1-pbkdf2.dat: cabeçalho RVKV v1 + PBKDF2, linhas de 8 campos;
 *   - v1-argon2id.dat: cabeçalho RVKV v1 + Argon2id com parâmetros DIFERENTES
 *     dos atuais (m=16 MiB, t=2), linhas de 10 campos (url/notas, campos vazios).
 *
 * Todos precisam abrir com a senha certa, migrar para o v2 sem perder nada,
 * e continuar funcionando depois (reabrir, frase de recuperação, salvar).
 */
class LegacyFormatMigrationTest extends VaultTestSupport {

    static final String PW_PRE = "Fixture-Legado-0!";
    static final String PW_V1_PBKDF2 = "Fixture-Legado-1!";
    static final String PW_V1_ARGON = "Fixture-Legado-2!";

    /** O que está nas linhas de 8 campos (formato antigo, sem url/notas). */
    static List<PasswordEntry> entries8() {
        return List.of(
                new PasswordEntry("Netflix", "ana@example.com", "S3nh@|com\\barra", true, true, true, true, 16),
                new PasswordEntry("Banco Ç", "joão.silva", "pässwörd-ção\nlinha2", true, false, true, false, 12),
                new PasswordEntry("Conta sem login", "", "só-senha ñandú 🔐", false, true, false, false, 20));
    }

    /** O que está nas linhas de 10 campos (com url/notas e campos vazios). */
    static List<PasswordEntry> entries10() {
        return List.of(
                new PasswordEntry("GitHub", "dev", "x|y\\z", "github.com", "nota\r\ncom CRLF e ação",
                        false, true, false, true, 20),
                new PasswordEntry("Vazio", "conta", "", "", "", true, true, true, true, 14),
                new PasswordEntry("Steam", "jogador_teste", "Tz8!qW3@nB6#", "https://store.example.net",
                        "linha 1\nlinha 2 | pipe", true, true, true, true, 12));
    }

    private static List<PasswordEntry> expected(String file) {
        return file.equals("v1-argon2id.dat") ? entries10() : entries8();
    }

    private byte[] install(String file) throws Exception {
        byte[] original = fixture(file);
        Files.write(vaultFile(), original);
        return original;
    }

    private static boolean isV2(byte[] b) {
        return b.length > 5 && b[0] == 'R' && b[1] == 'V' && b[2] == 'K' && b[3] == 'V' && b[4] == 2;
    }

    @ParameterizedTest
    @CsvSource({
            "pre-cabecalho-pbkdf2.dat, Fixture-Legado-0!",
            "v1-pbkdf2.dat,            Fixture-Legado-1!",
            "v1-argon2id.dat,          Fixture-Legado-2!"})
    void abreMigraParaV2SemPerderNada(String file, String password) throws Exception {
        byte[] original = install(file);
        assertFalse(isV2(original), "o exemplo deveria ser de formato antigo");

        PasswordStorage storage = PasswordStorage.unlock(password.toCharArray());

        assertSameEntries(expected(file), storage.loadAll());
        byte[] migrated = Files.readAllBytes(vaultFile());
        assertTrue(isV2(migrated), "depois de abrir, o arquivo deveria estar em v2");
        // A versão anterior fica em vault.bak, intacta, para o caso de algo dar errado.
        assertArrayEquals(original, Files.readAllBytes(vaultDir.resolve("vault.bak")));
        // E o v2 novo reabre com a mesma senha e as mesmas credenciais.
        assertSameEntries(expected(file), PasswordStorage.unlock(password.toCharArray()).loadAll());
        assertTrue(storage.matchesPassword(password.toCharArray()));
    }

    @ParameterizedTest
    @CsvSource({"pre-cabecalho-pbkdf2.dat", "v1-pbkdf2.dat", "v1-argon2id.dat"})
    void senhaErradaNaoAbreENaoMexeNoArquivo(String file) throws Exception {
        byte[] original = install(file);

        assertThrows(VaultCrypto.WrongPasswordException.class,
                () -> PasswordStorage.unlock("senha-errada".toCharArray()));

        assertArrayEquals(original, Files.readAllBytes(vaultFile()));
        assertFalse(Files.exists(vaultDir.resolve("vault.bak")));
    }

    @Test
    void depoisDeMigrarAceitaFraseDeRecuperacaoESalvar() throws Exception {
        install("pre-cabecalho-pbkdf2.dat");
        PasswordStorage storage = PasswordStorage.unlock(PW_PRE.toCharArray());

        List<String> phrase = storage.generateRecoveryPhrase();
        PasswordStorage recovered = PasswordStorage.unlockWithRecoveryPhrase(phrase)
                .finishWithNewMasterPassword("Nova-Senha-Mestre-123!".toCharArray());
        assertSameEntries(entries8(), recovered.loadAll());

        // Salvar regrava as linhas antigas (8 campos) no formato atual (10).
        recovered.saveAll(recovered.loadAll());
        PasswordStorage reopened = PasswordStorage.unlock("Nova-Senha-Mestre-123!".toCharArray());
        assertSameEntries(entries8(), reopened.loadAll());
        assertEquals("", reopened.loadAll().get(0).getUrl());
        assertEquals("", reopened.loadAll().get(0).getNotes());
    }

    @Test
    void argon2idComParametrosAntigosPassaAUsarOsAtuais() throws Exception {
        install("v1-argon2id.dat");
        PasswordStorage storage = PasswordStorage.unlock(PW_V1_ARGON.toCharArray());

        assertEquals(VaultCrypto.KdfParams.current().describe(), storage.kdfDescription());
    }

    @Test
    void backupEmFormatoAntigoPodeSerRestaurado() throws Exception {
        PasswordStorage current = PasswordStorage.createNew("Cofre-Atual-123!".toCharArray());
        current.saveAll(someEntries(2));
        Path backup = tempDir.resolve("antigo.rvkv");
        Files.write(backup, fixture("v1-pbkdf2.dat"));

        PasswordStorage restored = PasswordStorage.restoreFromBackup(backup, PW_V1_PBKDF2.toCharArray());

        assertSameEntries(entries8(), restored.loadAll());
        assertTrue(isV2(Files.readAllBytes(vaultFile())));
        // O arquivo de backup escolhido não é alterado.
        assertArrayEquals(fixture("v1-pbkdf2.dat"), Files.readAllBytes(backup));
    }
}
