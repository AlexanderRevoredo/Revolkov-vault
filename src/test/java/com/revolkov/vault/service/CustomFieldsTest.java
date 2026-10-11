package com.revolkov.vault.service;

import com.revolkov.vault.model.CustomField;
import com.revolkov.vault.model.PasswordEntry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Campos personalizados: normalização, formato v3, edição, backup, CSV (exportar e importar). */
class CustomFieldsTest extends VaultTestSupport {

    private static final char[] PW = "Teste-Campos-1!".toCharArray();
    private static final long T0 = 1_760_000_000_000L;

    private static PasswordEntry base() {
        return new PasswordEntry("Banco", "ana", "senha", "", "", true, true, true, false, 14);
    }

    @Test
    void normalizacao() {
        List<CustomField> out = PasswordEntry.normalizeFields(List.of(
                new CustomField("  PIN  ", " 1234 ", true),
                new CustomField("", "", false),          // linha vazia some
                new CustomField("   ", "  ", true),       // só espaços também
                new CustomField("", "sem nome", false),   // nome vazio vira "Campo"
                new CustomField("Pergunta\nde segurança", "linha 1\r\nlinha 2", false)));
        assertEquals(List.of(
                new CustomField("PIN", " 1234 ", true),   // valor NÃO é aparado
                new CustomField("Campo", "sem nome", false),
                new CustomField("Pergunta de segurança", "linha 1 linha 2", false)), out);
    }

    @Test
    void limites() {
        List<CustomField> many = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            many.add(new CustomField("c" + i, "v", false));
        }
        assertEquals(PasswordEntry.MAX_FIELDS, PasswordEntry.normalizeFields(many).size());
        CustomField big = PasswordEntry.normalizeFields(List.of(
                new CustomField("n".repeat(100), "🔐".repeat(3000), false))).get(0);
        assertEquals(PasswordEntry.MAX_FIELD_NAME, big.name().length());
        assertEquals(PasswordEntry.MAX_FIELD_VALUE, big.value().codePointCount(0, big.value().length()));
    }

    @Test
    void idaEVoltaNoFormatoV3() {
        PasswordEntry e = base().withFields(List.of(
                new CustomField("PIN", "12\"34\\", true),
                new CustomField("Cliente", "nº 9, [x]}", false))).asNew(T0);
        String line = e.toJsonLine();
        assertFalse(line.contains("\n"));
        PasswordEntry back = PasswordEntry.fromJsonLine(line);
        assertEquals(e.getFields(), back.getFields());
        assertEquals(line, back.toJsonLine());
        assertFalse(base().asNew(T0).toJsonLine().contains("fields"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"fields\":\"x\"", "\"fields\":[\"x\"]", "\"fields\":[{\"name\":1}]",
            "\"fields\":[{\"name\":\"a\",\"value\":\"b\",\"hidden\":\"sim\"}]"})
    void valoresInvalidosSaoRecusados(String field) {
        String line = "{\"v\":3,\"id\":\"x\",\"service\":\"S\",\"account\":\"a\",\"password\":\"p\","
                + "\"upper\":true,\"lower\":true,\"numbers\":true,\"symbols\":true,\"length\":1," + field + "}";
        assertThrows(IllegalArgumentException.class, () -> PasswordEntry.fromJsonLine(line));
    }

    @Test
    void edicaoEBackup() throws Exception {
        PasswordEntry v1 = base().withFields(List.of(new CustomField("PIN", "1111", true))).asNew(T0);
        PasswordEntry v2 = base().withFields(List.of(new CustomField("PIN", "2222", true))).editedFrom(v1, T0 + 1);
        assertTrue(BackupPolicy.savedCredentialNeedsBackup(v1, v2));
        assertFalse(BackupPolicy.savedCredentialNeedsBackup(v1, v1.withFields(v1.getFields())));
        assertTrue(v2.getHistory().isEmpty()); // só a SENHA tem histórico

        PasswordStorage s = PasswordStorage.createNew(PW);
        s.saveAll(List.of(v2));
        assertEquals(v2.getFields(), PasswordStorage.unlock(PW).loadAll().get(0).getFields());
        var file = tempDir.resolve("campos.rvkv");
        s.createBackup(file, T0);
        assertEquals(v2.getFields(), PasswordStorage.restoreFromBackup(file, PW).loadAll().get(0).getFields());
    }

    @Test
    void exportaUmNomeValorPorLinhaDepoisDasEtiquetas() {
        PasswordEntry e = base().withTags(List.of("banco")).withFields(List.of(
                new CustomField("PIN", "1234", true), new CustomField("Cliente", "987", false))).asNew(T0);
        List<List<String>> rows = CsvParser.parse(CsvExporter.toCsv(List.of(e)));
        assertEquals("tags: banco\nPIN: 1234\nCliente: 987", rows.get(1).get(5));
    }

    @Test
    void importaCamposEEtiquetasDaColunaFields() {
        List<String> tags = new ArrayList<>();
        List<CustomField> f = VaultImporter.parseFieldsCell(
                "tags: a, b\r\nPIN: 0042\nsem separador\nURL: https://x.example: 8080\nvazio:\n\n", tags);
        assertEquals(List.of("a", " b"), tags); // normalizadas depois, em withTags
        assertEquals(List.of(
                new CustomField("PIN", "0042", true),
                new CustomField("", "sem separador", true),
                new CustomField("URL", "https://x.example: 8080", true),
                new CustomField("vazio", "", true)), f);
    }

    @Test
    void exportarEReimportarPreservaCamposEtiquetas() {
        PasswordEntry e = base().withTags(List.of("banco", "família")).withFields(List.of(
                new CustomField("PIN", " 0042 ", true), new CustomField("Cliente", "987", false))).asNew(T0);
        List<List<String>> rows = CsvParser.parse(CsvExporter.toCsv(List.of(e)));
        List<String> headers = rows.get(0);
        Map<VaultImporter.Field, Integer> map = VaultImporter.autoMap(headers, VaultImporter.detect(headers));
        PasswordEntry back = VaultImporter.build(rows.subList(1, rows.size()), map, null, headers).entries().get(0);
        assertEquals(e.getTags(), back.getTags());
        // O CSV não diz o que era oculto: tudo volta OCULTO, com nome e valor iguais.
        assertEquals(List.of(new CustomField("PIN", " 0042 ", true), new CustomField("Cliente", "987", true)),
                back.getFields());
    }
}
