package com.revolkov.vault.service;

import com.revolkov.vault.model.PasswordEntry;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Backup automático: desligado sem pasta, só cria quando o cofre mudou,
 * mantém as 10 cópias automáticas mais novas e nunca toca em outros arquivos.
 */
class AutoBackupTest extends VaultTestSupport {

    private static final char[] PW = "Teste-Auto-123!".toCharArray();
    private static final long T0 = 1_760_100_000_000L;

    private Path folder() throws IOException {
        return Files.createDirectories(tempDir.resolve("OneDrive-ficticio").resolve("Backups"));
    }

    private static List<String> autos(Path folder) throws IOException {
        try (Stream<Path> s = Files.list(folder)) {
            return s.map(p -> p.getFileName().toString())
                    .filter(n -> AutoBackup.NAME.matcher(n).matches()).sorted().toList();
        }
    }

    @Test
    void semPastaFicaDesligado() throws Exception {
        PasswordStorage storage = PasswordStorage.createNew(PW);
        AutoBackup.Result r = AutoBackup.runIfNeeded(storage, null, T0, false);
        assertEquals(AutoBackup.Outcome.OFF, r.outcome());
        assertNull(r.file());
    }

    @Test
    void criaSoQuandoOCofreMudou() throws Exception {
        PasswordStorage storage = PasswordStorage.createNew(PW);
        storage.saveAll(someEntries(2));
        Path folder = folder();

        AutoBackup.Result first = AutoBackup.runIfNeeded(storage, folder, T0, false);
        assertEquals(AutoBackup.Outcome.CREATED, first.outcome());
        assertEquals(2, PasswordStorage.inspectBackup(first.file(), PW).entryCount());

        assertEquals(AutoBackup.Outcome.UP_TO_DATE, AutoBackup.runIfNeeded(storage, folder, T0 + 1000, false).outcome());
        assertEquals(1, autos(folder).size());

        storage.saveAll(someEntries(3));
        assertEquals(AutoBackup.Outcome.CREATED, AutoBackup.runIfNeeded(storage, folder, T0 + 2000, false).outcome());
        assertEquals(2, autos(folder).size());
    }

    @Test
    void backupManualEmDiaTambemContaComoEmDia() throws Exception {
        PasswordStorage storage = PasswordStorage.createNew(PW);
        storage.saveAll(someEntries(2));
        storage.createBackup(tempDir.resolve("manual.rvkv"), T0);
        assertEquals(AutoBackup.Outcome.UP_TO_DATE, AutoBackup.runIfNeeded(storage, folder(), T0 + 1000, false).outcome());
    }

    @Test
    void forcarCriaMesmoSemAlteracao() throws Exception {
        PasswordStorage storage = PasswordStorage.createNew(PW);
        Path folder = folder();
        AutoBackup.runIfNeeded(storage, folder, T0, false);
        assertEquals(AutoBackup.Outcome.CREATED, AutoBackup.runIfNeeded(storage, folder, T0 + 1000, true).outcome());
        assertEquals(2, autos(folder).size());
    }

    @Test
    void mantemAsDezMaisNovasENaoTocaEmOutrosArquivos() throws Exception {
        PasswordStorage storage = PasswordStorage.createNew(PW);
        Path folder = folder();
        Path manual = folder.resolve("revolkov-vault-2026-10-10.rvkv");
        Path other = folder.resolve("revolkov-auto-anotacoes.txt");
        Files.writeString(manual, "backup manual (fictício)");
        Files.writeString(other, "arquivo qualquer");

        List<String> created = new ArrayList<>();
        for (int i = 0; i < 13; i++) {
            storage.saveAll(someEntries(i + 1)); // cada rodada tem uma alteração
            AutoBackup.Result r = AutoBackup.runIfNeeded(storage, folder, T0 + i * 60_000L, false);
            created.add(r.file().getFileName().toString());
        }

        assertEquals(created.subList(3, 13), autos(folder)); // as 3 mais antigas saíram
        assertTrue(Files.exists(manual));
        assertTrue(Files.exists(other));
        // A mais nova abre com a senha e tem o conteúdo da última rodada.
        assertEquals(13, PasswordStorage.inspectBackup(folder.resolve(created.get(12)), PW).entryCount());
    }

    @Test
    void pastaQueSumiuFalhaComMotivoClaroESemApagarNada() throws Exception {
        PasswordStorage storage = PasswordStorage.createNew(PW);
        storage.saveAll(someEntries(2));
        Path gone = tempDir.resolve("pendrive-removido");

        IOException e = assertThrows(IOException.class, () -> AutoBackup.runIfNeeded(storage, gone, T0, false));
        assertEquals(BackupFailure.Reason.DESTINATION_UNAVAILABLE, BackupFailure.classify(e, gone.resolve("x.rvkv")));
        assertTrue(storage.backupRecord().isEmpty()); // nada foi marcado como feito
    }

    @Test
    void depoisDeTrocarASenhaACopiaNovaAbreComANovaEAAntigaComAAntiga() throws Exception {
        PasswordStorage storage = PasswordStorage.createNew(PW);
        storage.saveAll(someEntries(2));
        Path folder = folder();
        Path before = AutoBackup.runIfNeeded(storage, folder, T0, false).file();

        char[] newPw = "Nova-Senha-Mestre-456!".toCharArray();
        storage.changeMasterPassword(PW, newPw);
        Path after = AutoBackup.runIfNeeded(storage, folder, T0 + 1000, true).file(); // o que o app faz ao trocar

        assertEquals(2, PasswordStorage.inspectBackup(after, newPw).entryCount());
        assertThrows(VaultCrypto.WrongPasswordException.class, () -> PasswordStorage.inspectBackup(after, PW));
        assertEquals(2, PasswordStorage.inspectBackup(before, PW).entryCount()); // a antiga segue com a senha antiga
        assertThrows(VaultCrypto.WrongPasswordException.class, () -> PasswordStorage.inspectBackup(before, newPw));
    }

    @Test
    void conferePastaGravavel() throws Exception {
        AutoBackup.checkWritable(folder()); // não lança
        assertThrows(IOException.class, () -> AutoBackup.checkWritable(tempDir.resolve("nao-existe")));
    }

    @Test
    void nomeDoArquivoSegueOPadrao() {
        assertTrue(AutoBackup.NAME.matcher(AutoBackup.fileName(T0)).matches());
    }

    @Test
    void preferenciaDaPastaEFalha() throws Exception {
        assertNull(UserPreferences.loadAutoBackupDir());
        Path folder = folder();
        UserPreferences.saveAutoBackupDir(folder);
        assertEquals(folder.toAbsolutePath(), UserPreferences.loadAutoBackupDir());
        UserPreferences.saveAutoBackupFailure(T0, "NO_SPACE");
        assertEquals(T0, UserPreferences.loadAutoBackupFailedAt());
        assertEquals("NO_SPACE", UserPreferences.loadAutoBackupFailedReason());
        UserPreferences.saveAutoBackupDir(null); // desligar limpa a falha
        assertNull(UserPreferences.loadAutoBackupDir());
        assertEquals(0, UserPreferences.loadAutoBackupFailedAt());
    }
}
