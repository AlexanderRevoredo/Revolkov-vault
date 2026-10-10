package com.revolkov.vault.service;

import com.revolkov.vault.model.PasswordEntry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Formato interno v3: uma linha JSON por credencial, com identificador
 * estável e datas. Cofres antigos migram ao abrir, sem perder nada, e os
 * identificadores sorteados na migração continuam os mesmos nas aberturas
 * seguintes.
 */
class FormatV3Test extends VaultTestSupport {

    private static final char[] PW = "Teste-Formato-v3!".toCharArray();
    private static final long T0 = 1_760_000_000_000L;

    private static PasswordEntry tricky() {
        return new PasswordEntry("Serviço \"aspas\" | pipe \\ barra", "conta\ttab",
                "s3nh@\u0001controle sep 🔐 ñ",
                "https://exemplo.com/?a=1&b=\"2\"", "linha 1\nlinha 2\r\nlinha 3 \\n literal",
                true, false, true, false, 23).asNew(T0);
    }

    @Test
    void idaEVoltaPreservaTudoEmUmaLinhaSo() {
        PasswordEntry e = tricky();
        String line = e.toJsonLine();
        assertFalse(line.contains("\n") || line.contains("\r") || line.contains(" "), line);
        assertTrue(PasswordEntry.isJsonLine(line));

        PasswordEntry back = PasswordEntry.fromJsonLine(line);
        assertEquals(e.toLine(), back.toLine()); // todos os campos de conteúdo
        assertEquals(e.getId(), back.getId());
        assertEquals(T0, back.getCreatedAt());
        assertEquals(T0, back.getUpdatedAt());
        assertEquals(line, back.toJsonLine()); // estável: regravar não muda nada
    }

    @Test
    void camposDesconhecidosDeUmaVersaoNovaSaoPreservados() {
        String id = "11111111-2222-3333-4444-555555555555";
        String line = "{\"v\":3,\"id\":\"" + id + "\",\"service\":\"S\",\"account\":\"a\",\"password\":\"p\","
                + "\"url\":\"\",\"notes\":\"\",\"upper\":true,\"lower\":true,\"numbers\":true,\"symbols\":false,"
                + "\"length\":12,\"created\":5,\"updated\":6,"
                + "\"history\":[{\"password\":\"antiga\",\"at\":4},{\"password\":\"x]}\\\"\",\"at\":3}],"
                + "\"tags\":[\"trabalho\"],\"favorite\":true,\"futuro\":null}";
        PasswordEntry e = PasswordEntry.fromJsonLine(line);
        String out = e.toJsonLine();
        assertTrue(out.contains("\"history\":[{\"password\":\"antiga\",\"at\":4},{\"password\":\"x]}\\\"\",\"at\":3}]"), out);
        assertTrue(out.contains("\"tags\":[\"trabalho\"]"), out);
        assertTrue(out.contains("\"favorite\":true"), out);
        assertTrue(out.contains("\"futuro\":null"), out);
        // E sobrevivem a uma EDIÇÃO feita por esta versão.
        PasswordEntry edited = new PasswordEntry("S", "a", "nova", true, true, true, false, 12).editedFrom(e, 9);
        assertTrue(edited.toJsonLine().contains("\"history\":["));
        assertEquals(id, edited.getId());
        assertEquals(5, edited.getCreatedAt());
        assertEquals(9, edited.getUpdatedAt());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"v\":4,\"id\":\"x\",\"service\":\"S\",\"account\":\"a\",\"password\":\"p\",\"upper\":true,\"lower\":true,\"numbers\":true,\"symbols\":true,\"length\":1}",
            "{\"v\":3,\"service\":\"S\",\"account\":\"a\",\"password\":\"p\",\"upper\":true,\"lower\":true,\"numbers\":true,\"symbols\":true,\"length\":1}",
            "{\"v\":3,\"id\":\"x\",\"service\":1,\"account\":\"a\",\"password\":\"p\",\"upper\":true,\"lower\":true,\"numbers\":true,\"symbols\":true,\"length\":1}",
            "{\"v\":3,\"id\":\"x\",\"service\":\"S\",\"account\":\"a\",\"password\":\"p\",\"upper\":\"sim\",\"lower\":true,\"numbers\":true,\"symbols\":true,\"length\":1}",
            "{\"v\":3,\"id\":\"x\",\"id\":\"y\",\"service\":\"S\",\"account\":\"a\",\"password\":\"p\",\"upper\":true,\"lower\":true,\"numbers\":true,\"symbols\":true,\"length\":1}",
            "{\"v\":3,\"id\":\"x\",\"service\":\"S\",\"account\":\"a\",\"password\":\"p\",\"upper\":true,\"lower\":true,\"numbers\":true,\"symbols\":true,\"length\":1} lixo",
            "{\"v\":3,\"id\":\"x\",\"service\":\"S\\q\"}",
            "{\"v\":3,\"id\":\"x\",\"service\":\"sem fim",
            "{"})
    void linhasInvalidasSaoRecusadas(String bad) {
        assertThrows(IllegalArgumentException.class, () -> PasswordEntry.fromJsonLine(bad));
    }

    @Test
    void cofreV2AntigoAbreSemGravarComIdsEstaveisEPassaAV3AoSalvar() throws Exception {
        byte[] original = fixture("v2-sem-frase.dat");
        Files.write(vaultFile(), original);

        PasswordStorage storage = PasswordStorage.unlock(FIXTURE_PASSWORD_1.toCharArray());
        List<PasswordEntry> first = storage.loadAll();
        assertSameEntries(fixtureEntries("A"), first); // nada perdido
        first.forEach(e -> {
            assertNotNull(e.getId());
            assertEquals(0, e.getCreatedAt()); // data desconhecida: o app não inventa
        });
        assertArrayEquals(original, Files.readAllBytes(vaultFile())); // abrir não grava nada
        assertFalse(Files.exists(vaultDir.resolve("vault.bak")));

        // Abrir de novo: os MESMOS identificadores (calculados do conteúdo).
        assertEquals(ids(first), ids(PasswordStorage.unlock(FIXTURE_PASSWORD_1.toCharArray()).loadAll()));

        // Salvar grava em v3 com esses mesmos identificadores.
        storage.saveAll(first);
        assertEquals(ids(first), ids(PasswordStorage.unlock(FIXTURE_PASSWORD_1.toCharArray()).loadAll()));
        assertArrayEquals(original, Files.readAllBytes(vaultDir.resolve("vault.bak"))); // o antigo fica no .bak
    }

    @Test
    void cofreV1MigraDiretoParaV3() throws Exception {
        Files.write(vaultFile(), fixture("v1-argon2id.dat"));
        List<PasswordEntry> first = PasswordStorage.unlock("Fixture-Legado-2!".toCharArray()).loadAll();
        List<PasswordEntry> second = PasswordStorage.unlock("Fixture-Legado-2!".toCharArray()).loadAll();
        assertEquals(ids(first), ids(second));
        assertEquals(3, first.size());
    }

    @Test
    void novasEditadasEExcluidasMantemIdentidadeEntreAberturas() throws Exception {
        PasswordStorage storage = PasswordStorage.createNew(PW);
        PasswordEntry a = new PasswordEntry("A", "a", "pa", true, true, true, false, 12).asNew(T0);
        PasswordEntry b = new PasswordEntry("B", "b", "pb", true, true, true, false, 12).asNew(T0);
        storage.saveAll(List.of(a, b));

        PasswordEntry aEdited = new PasswordEntry("A renomeada", "a", "pa2", true, true, true, false, 12)
                .editedFrom(a, T0 + 5000);
        storage.saveAll(List.of(aEdited)); // b excluída

        List<PasswordEntry> reopened = PasswordStorage.unlock(PW).loadAll();
        assertEquals(1, reopened.size());
        PasswordEntry r = reopened.get(0);
        assertEquals(a.getId(), r.getId());
        assertEquals("A renomeada", r.getService());
        assertEquals(T0, r.getCreatedAt());
        assertEquals(T0 + 5000, r.getUpdatedAt());
    }

    @Test
    void metadadosFraseEBackupContinuamFuncionandoNoV3() throws Exception {
        PasswordStorage storage = PasswordStorage.createNew(PW);
        storage.saveAll(List.of(tricky()));
        storage.saveLeakCheckSummary(LeakCheckSummary.of(T0, 1, List.of()));
        List<String> phrase = storage.generateRecoveryPhrase();
        Path backup = tempDir.resolve("v3.rvkv");
        storage.createBackup(backup, T0);

        assertEquals(tricky().toLine(), PasswordStorage.unlockWithRecoveryPhrase(phrase).peekEntries().get(0).toLine());
        assertTrue(PasswordStorage.unlock(PW).leakCheckSummary().isPresent());
        PasswordStorage restored = PasswordStorage.restoreFromBackup(backup, PW);
        assertEquals(tricky().toLine(), restored.loadAll().get(0).toLine());
        assertTrue(restored.backupRecord().isPresent());
        assertFalse(restored.changedSince(restored.backupRecord().get()));
    }

    @Test
    void conversaoDeConteudoMantemMetadadosEOrdem() {
        String legacy = new PasswordEntry("X", "x", "p|1", true, true, true, true, 10).toLine();
        String json = tricky().toJsonLine();
        String meta = LeakCheckSummary.of(T0, 2, List.of()).toLine();
        String content = String.join("\n", legacy, json, meta);

        assertTrue(PasswordStorage.needsUpgrade(content));
        String up = PasswordStorage.upgradeContent(content);
        assertFalse(PasswordStorage.needsUpgrade(up));
        String[] lines = up.split("\n");
        assertEquals(3, lines.length);
        assertEquals("X", PasswordEntry.fromJsonLine(lines[0]).getService());
        assertEquals(json, lines[1]);
        assertEquals(meta, lines[2]);
    }

    private static Map<String, String> ids(List<PasswordEntry> entries) {
        return entries.stream().collect(Collectors.toMap(PasswordEntry::toLine, PasswordEntry::getId));
    }
}
