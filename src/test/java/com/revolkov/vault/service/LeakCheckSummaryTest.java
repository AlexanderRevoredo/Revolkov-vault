package com.revolkov.vault.service;

import com.revolkov.vault.model.PasswordEntry;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Resumo da última verificação de vazamentos, guardado DENTRO do conteúdo
 * cifrado do cofre: grava, sobrevive a reabrir e a salvar credenciais, e
 * cofres antigos (sem resumo) continuam abrindo iguais.
 */
class LeakCheckSummaryTest extends VaultTestSupport {

    private static final String P = LeakCheckSummary.LINE_PREFIX;
    private static final char[] PW = "Teste-Resumo-123!".toCharArray();
    private static final LeakCheckSummary SUMMARY = LeakCheckSummary.of(1_760_000_000_000L, 3, someEntries(3).subList(1, 2));

    @Test
    void cofreNovoNaoTemResumo() throws Exception {
        PasswordStorage storage = PasswordStorage.createNew(PW);
        assertEquals(Optional.empty(), storage.leakCheckSummary());
    }

    @Test
    void gravaEReabreComOResumo() throws Exception {
        PasswordStorage storage = PasswordStorage.createNew(PW);
        storage.saveAll(someEntries(3));
        storage.saveLeakCheckSummary(SUMMARY);

        PasswordStorage reopened = PasswordStorage.unlock(PW);
        assertEquals(Optional.of(SUMMARY), reopened.leakCheckSummary());
        assertSameEntries(someEntries(3), reopened.loadAll()); // a linha de resumo não vira credencial
    }

    @Test
    void salvarCredenciaisMantemOResumo() throws Exception {
        PasswordStorage storage = PasswordStorage.createNew(PW);
        storage.saveLeakCheckSummary(SUMMARY);
        storage.saveAll(someEntries(5));

        PasswordStorage reopened = PasswordStorage.unlock(PW);
        assertEquals(Optional.of(SUMMARY), reopened.leakCheckSummary());
        assertSameEntries(someEntries(5), reopened.loadAll());
    }

    @Test
    void novoResumoSubstituiOAnterior() throws Exception {
        PasswordStorage storage = PasswordStorage.createNew(PW);
        storage.saveAll(someEntries(2));
        storage.saveLeakCheckSummary(SUMMARY);
        LeakCheckSummary newer = LeakCheckSummary.of(SUMMARY.checkedAt() + 1000, 2, List.of());
        storage.saveLeakCheckSummary(newer);

        PasswordStorage reopened = PasswordStorage.unlock(PW);
        assertEquals(Optional.of(newer), reopened.leakCheckSummary());
        assertSameEntries(someEntries(2), reopened.loadAll());
    }

    @Test
    void credencialComNomeParecidoComMetadadoContinuaSendoCredencial() throws Exception {
        PasswordStorage storage = PasswordStorage.createNew(PW);
        List<PasswordEntry> tricky = List.of(new PasswordEntry(
                "\\@leakcheck|1|5|1|0", "conta", "senha", true, true, true, true, 12));
        storage.saveAll(tricky);

        PasswordStorage reopened = PasswordStorage.unlock(PW);
        assertSameEntries(tricky, reopened.loadAll());
        assertEquals(Optional.empty(), reopened.leakCheckSummary());
    }

    @Test
    void fixturesAntigasAbremSemResumoEAceitamUm() throws Exception {
        Files.write(vaultFile(), fixture("v2-com-frase.dat"));
        PasswordStorage storage = PasswordStorage.unlock(FIXTURE_PASSWORD_2.toCharArray());
        assertEquals(Optional.empty(), storage.leakCheckSummary());

        storage.saveLeakCheckSummary(SUMMARY);

        PasswordStorage reopened = PasswordStorage.unlock(FIXTURE_PASSWORD_2.toCharArray());
        assertSameEntries(fixtureEntries("B"), reopened.loadAll());
        assertEquals(Optional.of(SUMMARY), reopened.leakCheckSummary());
        assertTrue(reopened.hasRecoveryPhrase());
        // A frase continua abrindo, e a recuperação também ignora a linha de resumo.
        assertSameEntries(fixtureEntries("B"), PasswordStorage.unlockWithRecoveryPhrase(fixturePhrase()).peekEntries());
    }

    @Test
    void outrasFixturesNaoTemResumo() throws Exception {
        Files.write(vaultFile(), fixture("v2-sem-frase.dat"));
        assertEquals(Optional.empty(), PasswordStorage.unlock(FIXTURE_PASSWORD_1.toCharArray()).leakCheckSummary());

        Path backup = tempDir.resolve("backup.rvkv");
        Files.write(backup, fixture("backup.rvkv"));
        PasswordStorage restored = PasswordStorage.restoreFromBackup(
                PasswordStorage.inspectBackup(backup, FIXTURE_PASSWORD_3.toCharArray()), FIXTURE_PASSWORD_3.toCharArray());
        assertEquals(Optional.empty(), restored.leakCheckSummary());
    }

    @Test
    void backupLevaOResumoENaoContaComoCredencial() throws Exception {
        PasswordStorage storage = PasswordStorage.createNew(PW);
        storage.saveAll(someEntries(4));
        storage.saveLeakCheckSummary(SUMMARY);
        Path backup = tempDir.resolve("copia.rvkv");
        storage.exportEncryptedCopy(backup);

        PasswordStorage.BackupCheck check = PasswordStorage.inspectBackup(backup, PW);
        assertEquals(4, check.entryCount());
        PasswordStorage restored = PasswordStorage.restoreFromBackup(check, PW);
        assertEquals(Optional.of(SUMMARY), restored.leakCheckSummary());
    }

    @Test
    void trocarSenhaMestreMantemOResumo() throws Exception {
        PasswordStorage storage = PasswordStorage.createNew(PW);
        storage.saveAll(someEntries(2));
        storage.saveLeakCheckSummary(SUMMARY);
        char[] newPw = "Outra-Senha-456!".toCharArray();
        storage.changeMasterPassword(PW, newPw);

        assertEquals(Optional.of(SUMMARY), PasswordStorage.unlock(newPw).leakCheckSummary());
    }

    @Test
    void listaDeAfetadasSobreviveAReabrirESaiQuandoASenhaMuda() throws Exception {
        List<PasswordEntry> entries = someEntries(3);
        PasswordStorage storage = PasswordStorage.createNew(PW);
        storage.saveAll(entries);
        storage.saveLeakCheckSummary(LeakCheckSummary.of(1_760_000_000_000L, 3, List.of(entries.get(0), entries.get(2))));

        LeakCheckSummary loaded = PasswordStorage.unlock(PW).leakCheckSummary().orElseThrow();
        List<PasswordEntry> reloaded = PasswordStorage.unlock(PW).loadAll();
        assertEquals(List.of(true, false, true), reloaded.stream().map(loaded::affects).toList());

        PasswordEntry e0 = reloaded.get(0);
        PasswordEntry senhaNova = new PasswordEntry(e0.getService(), e0.getAccount(), "outra-senha",
                true, true, true, false, 12);
        assertFalse(loaded.affects(senhaNova));
    }

    @Test
    void linhaRoundTripERejeitaLixo() {
        assertEquals(Optional.of(SUMMARY), LeakCheckSummary.fromLine(SUMMARY.toLine()));
        String key = LeakCheckSummary.keyOf(someEntries(1).get(0));
        assertEquals(1, LeakCheckSummary.fromLine(P + "1|5|1|1|" + key).orElseThrow().affectedKeys().size());
        List<String> broken = new ArrayList<>(List.of(
                P + "2|1|1|0|",          // versão futura
                P + "1|abc|1|0|",
                P + "1|5|1|0",
                P + "1|5|1|2|",          // mais vazadas que verificadas
                P + "1|0|1|0|",
                P + "1|5|2|1|xyz",       // chave inválida
                P + "1|5|2|1|" + key + "," + key, // chave repetida
                P + "1|5|2|0|" + key,    // mais chaves que vazadas
                LeakCheckSummary.META_PREFIX + "outra-coisa|1"));
        for (String line : broken) {
            assertEquals(Optional.empty(), LeakCheckSummary.fromLine(line), line);
        }
        assertThrows(IllegalArgumentException.class, () -> new LeakCheckSummary(1, 1, 2, java.util.Set.of()));
        assertFalse(LeakCheckSummary.of(1, 4, List.of()).anyPwned());
        assertTrue(SUMMARY.anyPwned());
    }
}
