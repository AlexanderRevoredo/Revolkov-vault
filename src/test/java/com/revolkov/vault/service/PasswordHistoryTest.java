package com.revolkov.vault.service;

import com.revolkov.vault.model.PasswordEntry;
import com.revolkov.vault.model.PasswordHistoryItem;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Histórico de senhas: trocar a senha guarda a anterior (no máximo 10, a
 * mais recente primeiro); editar outros campos não mexe no histórico; tudo
 * fica dentro do conteúdo cifrado e sobrevive a salvar, abrir e backup.
 */
class PasswordHistoryTest extends VaultTestSupport {

    private static final char[] PW = "Teste-Historico-1!".toCharArray();
    private static final long T0 = 1_760_000_000_000L;

    private static PasswordEntry withPassword(String pw) {
        return new PasswordEntry("Serviço", "conta", pw, "", "", true, true, true, false, 16);
    }

    @Test
    void trocarASenhaGuardaAAnteriorNoTopo() {
        PasswordEntry v1 = withPassword("primeira").asNew(T0);
        PasswordEntry v2 = withPassword("segunda").editedFrom(v1, T0 + 1);
        PasswordEntry v3 = withPassword("terceira").editedFrom(v2, T0 + 2);

        assertEquals(List.of(new PasswordHistoryItem("segunda", T0 + 2), new PasswordHistoryItem("primeira", T0 + 1)),
                v3.getHistory());
        assertTrue(v3.usedBefore("primeira"));
        assertFalse(v3.usedBefore("terceira"));
        assertTrue(v1.getHistory().isEmpty());
    }

    @Test
    void editarOutrosCamposNaoMexeNoHistorico() {
        PasswordEntry v1 = withPassword("a").asNew(T0);
        PasswordEntry v2 = withPassword("b").editedFrom(v1, T0 + 1);
        PasswordEntry renamed = new PasswordEntry("Outro nome", "conta", "b", "https://x.example", "nota",
                true, true, true, false, 16).editedFrom(v2, T0 + 2);
        assertEquals(v2.getHistory(), renamed.getHistory());
    }

    @Test
    void guardaNoMaximoDezEDescartaAMaisAntiga() {
        PasswordEntry e = withPassword("p0").asNew(T0);
        for (int i = 1; i <= 13; i++) {
            e = withPassword("p" + i).editedFrom(e, T0 + i);
        }
        assertEquals(PasswordEntry.HISTORY_LIMIT, e.getHistory().size());
        assertEquals("p12", e.getHistory().get(0).password());
        assertEquals("p3", e.getHistory().get(9).password());
        assertFalse(e.usedBefore("p2"));
    }

    @Test
    void duplicarNaoLevaOHistoricoEApagarMantemIdentidade() {
        PasswordEntry v2 = withPassword("b").editedFrom(withPassword("a").asNew(T0), T0 + 1);
        assertTrue(v2.asNew(T0 + 5).getHistory().isEmpty());

        PasswordEntry cleared = v2.withoutHistory();
        assertTrue(cleared.getHistory().isEmpty());
        assertEquals(v2.getId(), cleared.getId());
        assertEquals(v2.getUpdatedAt(), cleared.getUpdatedAt());
        assertEquals(v2.toLine(), cleared.toLine());
        assertFalse(cleared.toJsonLine().contains("history"));
    }

    @Test
    void historicoComCaracteresDificeisIdaEVolta() {
        String tricky = "x\"]},{\\|\n\u0001🔐";
        PasswordEntry e = withPassword("nova").editedFrom(withPassword(tricky).asNew(T0), T0 + 7);
        String line = e.toJsonLine();
        assertFalse(line.contains("\n"), line);
        PasswordEntry back = PasswordEntry.fromJsonLine(line);
        assertEquals(List.of(new PasswordHistoryItem(tricky, T0 + 7)), back.getHistory());
        assertEquals(line, back.toJsonLine());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "\"history\":\"texto\"",
            "\"history\":[1]",
            "\"history\":[{\"replaced\":1}]",
            "\"history\":[{\"password\":2,\"replaced\":1}]",
            "\"history\":[{\"password\":\"a\",\"replaced\":\"ontem\"}]",
            "\"history\":[{\"password\":\"a\"},]"})
    void historicoInvalidoERecusado(String history) {
        String line = "{\"v\":3,\"id\":\"x\",\"service\":\"S\",\"account\":\"a\",\"password\":\"p\","
                + "\"upper\":true,\"lower\":true,\"numbers\":true,\"symbols\":true,\"length\":1," + history + "}";
        assertThrows(IllegalArgumentException.class, () -> PasswordEntry.fromJsonLine(line));
    }

    @Test
    void historicoSobreviveASalvarAbrirEBackup() throws Exception {
        PasswordStorage storage = PasswordStorage.createNew(PW);
        PasswordEntry v1 = withPassword("antiga-1").asNew(T0);
        PasswordEntry v2 = withPassword("antiga-2").editedFrom(v1, T0 + 1);
        PasswordEntry v3 = withPassword("atual").editedFrom(v2, T0 + 2);
        storage.saveAll(List.of(v3));

        PasswordEntry reopened = PasswordStorage.unlock(PW).loadAll().get(0);
        assertEquals(v3.getHistory(), reopened.getHistory());

        var backup = tempDir.resolve("historico.rvkv");
        storage.createBackup(backup, T0 + 3);
        PasswordEntry restored = PasswordStorage.restoreFromBackup(backup, PW).loadAll().get(0);
        assertEquals(v3.getHistory(), restored.getHistory());

        // Os valores antigos não aparecem em texto puro no arquivo.
        String raw = new String(Files.readAllBytes(vaultFile()), java.nio.charset.StandardCharsets.ISO_8859_1);
        assertFalse(raw.contains("antiga-1") || raw.contains("antiga-2"));
    }

    @Test
    void apagarOHistoricoMudaOConteudoDoBackup() throws Exception {
        PasswordStorage storage = PasswordStorage.createNew(PW);
        PasswordEntry v2 = withPassword("b").editedFrom(withPassword("a").asNew(T0), T0 + 1);
        storage.saveAll(List.of(v2));
        storage.createBackup(tempDir.resolve("b.rvkv"), T0 + 2);
        BackupRecord record = storage.backupRecord().orElseThrow();

        storage.saveAll(List.of(v2.withoutHistory()));
        assertTrue(storage.changedSince(record)); // a página Backups percebe a diferença
    }
}
