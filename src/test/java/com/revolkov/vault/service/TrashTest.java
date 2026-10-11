package com.revolkov.vault.service;

import com.revolkov.vault.model.PasswordEntry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Lixeira: excluir guarda a credencial por 30 dias (cifrada, no mesmo
 * cofre), fora da lista ativa; restaurar a traz de volta igual; o prazo
 * vencido só tira do arquivo num salvamento, nunca ao abrir.
 */
class TrashTest extends VaultTestSupport {

    private static final char[] PW = "Teste-Lixeira-1!".toCharArray();
    private static final long T0 = 1_760_000_000_000L;
    private static final long DAY = 86_400_000L;

    private long now = T0;

    @AfterEach
    void resetClock() {
        PasswordStorage.clock = System::currentTimeMillis;
    }

    private PasswordStorage storageAt() throws Exception {
        PasswordStorage.clock = () -> now;
        return PasswordStorage.createNew(PW);
    }

    private static PasswordEntry entry(String service) {
        return new PasswordEntry(service, "conta", "senha-" + service, "", "nota", true, true, true, false, 14).asNew(T0);
    }

    @Test
    void excluirTiraDaListaAtivaEGuardaNaLixeira() throws Exception {
        PasswordStorage s = storageAt();
        PasswordEntry a = entry("A");
        PasswordEntry b = entry("B");
        s.saveAll(List.of(a, b));

        s.saveAll(List.of(a), List.of(b.trashed(now)));

        PasswordStorage reopened = PasswordStorage.unlock(PW);
        assertEquals(List.of("A"), reopened.loadAll().stream().map(PasswordEntry::getService).toList());
        List<PasswordEntry> trash = reopened.loadTrash();
        assertEquals(1, trash.size());
        assertEquals(b.getId(), trash.get(0).getId());
        assertEquals(now, trash.get(0).getDeletedAt());
        assertEquals(b.toLine(), trash.get(0).toLine()); // nada perdido
    }

    @Test
    void salvarSoAsAtivasMantemALixeira() throws Exception {
        PasswordStorage s = storageAt();
        PasswordEntry a = entry("A");
        s.saveAll(List.of(), List.of(entry("B").trashed(now)));
        s.saveAll(List.of(a)); // uma edição qualquer, pelo caminho de sempre
        assertEquals(1, PasswordStorage.unlock(PW).loadTrash().size());
    }

    @Test
    void restaurarTrazDeVoltaComIdentidadeEHistorico() throws Exception {
        PasswordStorage s = storageAt();
        PasswordEntry v2 = new PasswordEntry("A", "conta", "nova", true, true, true, false, 12).editedFrom(entry("A"), T0 + 1);
        s.saveAll(List.of(), List.of(v2.trashed(now)));

        PasswordEntry back = s.loadTrash().get(0).restored();
        s.saveAll(List.of(back)); // a versão ativa tira a da lixeira sozinha

        PasswordStorage reopened = PasswordStorage.unlock(PW);
        assertTrue(reopened.loadTrash().isEmpty());
        PasswordEntry r = reopened.loadAll().get(0);
        assertEquals(v2.getId(), r.getId());
        assertEquals(v2.getHistory(), r.getHistory());
        assertEquals(v2.getCreatedAt(), r.getCreatedAt());
        assertFalse(r.isTrashed());
        assertFalse(r.toJsonLine().contains("deleted"));
    }

    @Test
    void lixeiraEmOrdemDaExclusaoMaisRecente() throws Exception {
        PasswordStorage s = storageAt();
        s.saveAll(List.of(), List.of(entry("Velha").trashed(now - 5 * DAY), entry("Nova").trashed(now - DAY)));
        assertEquals(List.of("Nova", "Velha"), s.loadTrash().stream().map(PasswordEntry::getService).toList());
    }

    @Test
    void prazoVencidoSomeDaListaMasSoSaiDoArquivoAoSalvar() throws Exception {
        PasswordStorage s = storageAt();
        PasswordEntry a = entry("A");
        s.saveAll(List.of(a), List.of(entry("B").trashed(now)));
        byte[] before = Files.readAllBytes(vaultFile());

        now = T0 + 30 * DAY; // venceu
        PasswordStorage reopened = PasswordStorage.unlock(PW);
        assertTrue(reopened.loadTrash().isEmpty());
        assertArrayEquals(before, Files.readAllBytes(vaultFile())); // abrir não grava

        reopened.saveAll(reopened.loadAll());
        PasswordStorage.clock = () -> T0; // mesmo "voltando no tempo", já saiu do arquivo
        assertTrue(PasswordStorage.unlock(PW).loadTrash().isEmpty());
        assertEquals(1, PasswordStorage.unlock(PW).loadAll().size());
    }

    @Test
    void umDiaAntesDoPrazoContinuaNaLixeira() throws Exception {
        PasswordStorage s = storageAt();
        s.saveAll(List.of(), List.of(entry("B").trashed(now)));
        now = T0 + 29 * DAY;
        s.saveAll(List.of());
        assertEquals(1, PasswordStorage.unlock(PW).loadTrash().size());
    }

    @Test
    void esvaziarEExcluirDeVez() throws Exception {
        PasswordStorage s = storageAt();
        PasswordEntry b = entry("B").trashed(now);
        PasswordEntry c = entry("C").trashed(now);
        s.saveAll(List.of(), List.of(b, c));
        s.saveAll(List.of(), List.of(c)); // "Excluir de vez" B
        assertEquals(List.of("C"), PasswordStorage.unlock(PW).loadTrash().stream().map(PasswordEntry::getService).toList());
        s.saveAll(List.of(), List.of()); // esvaziar
        assertTrue(PasswordStorage.unlock(PW).loadTrash().isEmpty());
        String raw = new String(Files.readAllBytes(vaultFile()), java.nio.charset.StandardCharsets.ISO_8859_1);
        assertFalse(raw.contains("senha-B"));
    }

    @Test
    void itemSemDataDeExclusaoNaoEntraNaLixeira() throws Exception {
        PasswordStorage s = storageAt();
        assertThrows(IllegalArgumentException.class, () -> s.saveAll(List.of(), List.of(entry("X"))));
    }

    @Test
    void lixeiraNaoContaComoCredencialNoBackupNaFraseENaRestauracao() throws Exception {
        PasswordStorage s = storageAt();
        s.saveAll(List.of(entry("A")), List.of(entry("B").trashed(now)));
        List<String> phrase = s.generateRecoveryPhrase();
        var backup = tempDir.resolve("lixeira.rvkv");
        s.createBackup(backup, now);

        assertEquals(1, PasswordStorage.inspectBackup(backup, PW).entryCount());
        assertEquals(1, PasswordStorage.unlockWithRecoveryPhrase(phrase).peekEntries().size());
        PasswordStorage restored = PasswordStorage.restoreFromBackup(backup, PW);
        assertEquals(1, restored.loadAll().size());
        assertEquals(1, restored.loadTrash().size()); // a lixeira vem junto no backup
    }

    @Test
    void moverParaALixeiraMudaOConteudoDoBackup() throws Exception {
        PasswordStorage s = storageAt();
        PasswordEntry a = entry("A");
        s.saveAll(List.of(a));
        s.createBackup(tempDir.resolve("b.rvkv"), now);
        BackupRecord record = s.backupRecord().orElseThrow();
        s.saveAll(List.of(), List.of(a.trashed(now)));
        assertTrue(s.changedSince(record));
    }

    @Test
    void campoDeletedInvalidoERecusado() {
        String line = "{\"v\":3,\"id\":\"x\",\"service\":\"S\",\"account\":\"a\",\"password\":\"p\","
                + "\"upper\":true,\"lower\":true,\"numbers\":true,\"symbols\":true,\"length\":1,\"deleted\":";
        assertThrows(IllegalArgumentException.class, () -> PasswordEntry.fromJsonLine(line + "\"ontem\"}"));
        assertThrows(IllegalArgumentException.class, () -> PasswordEntry.fromJsonLine(line + "-5}"));
        assertEquals(7, PasswordEntry.fromJsonLine(line + "7}").getDeletedAt());
    }
}
