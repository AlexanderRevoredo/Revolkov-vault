package com.revolkov.vault.service;

import com.revolkov.vault.model.CustomField;
import com.revolkov.vault.model.PasswordEntry;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Notas seguras: tipo no formato v3, fora das verificações de senha, CSV e cofre. */
class SecureNotesTest extends VaultTestSupport {

    private static final char[] PW = "Teste-Notas-1!".toCharArray();
    private static final long T0 = 1_760_000_000_000L;

    private static PasswordEntry note(String title, String text) {
        return PasswordEntry.note(title, text).asNew(T0);
    }

    @Test
    void notaNoFormatoV3() {
        PasswordEntry n = note("Wi-Fi de casa", "Rede: Casa\nSenha: abc \"123\"")
                .withTags(List.of("casa")).withFields(List.of(new CustomField("PIN", "0000", true)));
        String line = n.toJsonLine();
        assertTrue(line.contains("\"type\":\"note\""), line);
        PasswordEntry back = PasswordEntry.fromJsonLine(line);
        assertTrue(back.isNote());
        assertEquals("Wi-Fi de casa", back.getService());
        assertEquals(n.getNotes(), back.getNotes());
        assertEquals("", back.getPassword());
        assertEquals(n.getFields(), back.getFields());
        assertEquals(line, back.toJsonLine());
        // Credencial comum não escreve o tipo (as linhas antigas ficam iguais).
        assertFalse(new PasswordEntry("S", "a", "p", true, true, true, true, 10).asNew(T0).toJsonLine().contains("type"));
    }

    @Test
    void tipoDeUmaVersaoFuturaEPreservadoEApareceComoCredencial() {
        String line = "{\"v\":3,\"id\":\"x\",\"service\":\"Cartão\",\"account\":\"\",\"password\":\"\","
                + "\"upper\":true,\"lower\":true,\"numbers\":true,\"symbols\":true,\"length\":1,\"type\":\"card\"}";
        PasswordEntry e = PasswordEntry.fromJsonLine(line);
        assertFalse(e.isNote());
        assertEquals("card", e.getType());
        assertTrue(e.toJsonLine().contains("\"type\":\"card\""));
    }

    @Test
    void edicaoMantemOTipoEIdentidade() {
        PasswordEntry v1 = note("A", "texto 1");
        PasswordEntry v2 = PasswordEntry.note("A renomeada", "texto 2").editedFrom(v1, T0 + 1);
        assertTrue(v2.isNote());
        assertEquals(v1.getId(), v2.getId());
        assertTrue(v2.getHistory().isEmpty()); // sem senha, sem histórico
        assertTrue(BackupPolicy.savedCredentialNeedsBackup(v1, v2));
    }

    @Test
    void notasFicamForaDosRelatoriosDeSenha() {
        PasswordStrengthEvaluator ev = new PasswordStrengthEvaluator();
        List<PasswordEntry> all = List.of(note("N1", "a"), note("N2", "b"),
                new PasswordEntry("Fraca", "x", "123", true, true, true, false, 3).asNew(T0));
        // Sem o filtro, as duas notas (senha vazia) apareceriam como "reutilizadas" e "fracas".
        assertTrue(SecurityReport.reused(all).isEmpty());
        assertEquals(List.of("Fraca"), SecurityReport.weak(all, ev).stream().map(PasswordEntry::getService).toList());
    }

    @Test
    void salvarAbrirLixeiraEBackup() throws Exception {
        PasswordStorage s = PasswordStorage.createNew(PW);
        PasswordEntry n = note("Seguro do carro", "Apólice 123");
        s.saveAll(List.of(n));
        assertTrue(PasswordStorage.unlock(PW).loadAll().get(0).isNote());
        s.saveAll(List.of(), List.of(n.trashed(System.currentTimeMillis())));
        PasswordEntry back = PasswordStorage.unlock(PW).loadTrash().get(0).restored();
        assertTrue(back.isNote());
        s.saveAll(List.of(back));
        var file = tempDir.resolve("notas.rvkv");
        s.createBackup(file, T0);
        assertTrue(PasswordStorage.restoreFromBackup(file, PW).loadAll().get(0).isNote());
    }

    @Test
    void exportaComoNotaDoBitwardenEReimporta() {
        PasswordEntry n = note("Wi-Fi", "Senha: x, \"y\"\nlinha 2").withTags(List.of("casa"))
                .withFields(List.of(new CustomField("Roteador", "admin", false)));
        PasswordEntry login = new PasswordEntry("Steam", "j", "p1", true, true, true, true, 10).asNew(T0);
        List<List<String>> rows = CsvParser.parse(CsvExporter.toCsv(List.of(n, login)));
        assertEquals("note", rows.get(1).get(2));
        assertEquals("", rows.get(1).get(9)); // sem senha
        assertEquals("login", rows.get(2).get(2));

        List<String> headers = rows.get(0);
        var map = VaultImporter.autoMap(headers, VaultImporter.detect(headers));
        VaultImporter.Result r = VaultImporter.build(rows.subList(1, rows.size()), map, null, headers, true);
        assertEquals(0, r.skippedNoPassword()); // a nota NÃO é descartada por não ter senha
        PasswordEntry back = r.entries().get(0);
        assertTrue(back.isNote());
        assertEquals("Wi-Fi", back.getService());
        assertEquals(n.getNotes(), back.getNotes());
        assertEquals(List.of("casa"), back.getTags());
        assertEquals("Roteador", back.getFields().get(0).name());
        assertFalse(r.entries().get(1).isNote());
    }

    @Test
    void outrosTiposDoBitwardenSemSenhaContinuamDescartados() {
        List<String> headers = List.of("folder", "favorite", "type", "name", "notes", "fields",
                "reprompt", "login_uri", "login_username", "login_password", "login_totp");
        List<List<String>> data = List.of(
                List.of("", "", "card", "Cartão", "", "", "", "", "", "", ""),
                List.of("Pessoal", "", "note", "", "texto", "", "", "", "", "", ""));
        var map = VaultImporter.autoMap(headers, VaultImporter.detect(headers));
        VaultImporter.Result r = VaultImporter.build(data, map, null, headers, true);
        assertEquals(1, r.skippedNoPassword());
        assertEquals("Pessoal / Nota", r.entries().get(0).getService());
    }
}
