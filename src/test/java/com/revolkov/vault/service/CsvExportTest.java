package com.revolkov.vault.service;

import com.revolkov.vault.model.PasswordEntry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Exportação CSV (layout Bitwarden) e o "apagar com segurança" do arquivo exportado. */
class CsvExportTest {

    private static final long T0 = 1_760_000_000_000L;

    private static List<PasswordEntry> sample() {
        return List.of(
                new PasswordEntry("Serviço \"aspas\", vírgula", "ana@example.com", "=SOMA(1;2)\"x,y",
                        "https://exemplo.com/?a=1&b=2", "linha 1\nlinha 2, com vírgula\r\nlinha \"3\" 🔐",
                        true, true, true, true, 16).withTags(List.of("banco", "família")).withFavorite(true).asNew(T0),
                new PasswordEntry("Steam", "jogador", "Hy6&Kp1!Zq", true, true, true, true, 10).asNew(T0));
    }

    @Test
    void cabecalhoBomEFavoritaEtiquetas() {
        String csv = CsvExporter.toCsv(sample());
        assertTrue(csv.startsWith("﻿\"folder\",\"favorite\",\"type\",\"name\""), csv);
        List<List<String>> rows = CsvParser.parse(csv);
        assertEquals(CsvExporter.HEADER, rows.get(0));
        assertEquals("1", rows.get(1).get(1));
        assertEquals("tags: banco, família", rows.get(1).get(5));
        assertEquals("", rows.get(2).get(1));
        assertEquals("", rows.get(2).get(5));
        assertEquals("login", rows.get(2).get(2));
    }

    @Test
    void valoresSaemExatamenteComoNoCofre() {
        List<List<String>> rows = CsvParser.parse(CsvExporter.toCsv(sample()));
        PasswordEntry e = sample().get(0);
        List<String> r = rows.get(1);
        assertEquals(e.getService(), r.get(3));
        assertEquals(e.getNotes(), r.get(4));
        assertEquals(e.getUrl(), r.get(7));
        assertEquals(e.getAccount(), r.get(8));
        assertEquals(e.getPassword(), r.get(9)); // "=" no começo continua lá
        assertEquals(3, rows.size());
    }

    @Test
    void espacosNasPontasDaSenhaSaoPreservadosNoArquivo() {
        PasswordEntry e = new PasswordEntry("S", "a", "  com espaços  ", true, true, true, true, 15).asNew(T0);
        assertEquals("  com espaços  ", CsvParser.parse(CsvExporter.toCsv(List.of(e))).get(1).get(9));
    }

    @Test
    void oProprioImportadorReconheceEReimporta() {
        List<List<String>> rows = CsvParser.parse(CsvExporter.toCsv(sample()));
        List<String> headers = rows.get(0);
        VaultImporter.Preset preset = VaultImporter.detect(headers);
        assertEquals("bitwarden", preset.id());
        Map<VaultImporter.Field, Integer> map = VaultImporter.autoMap(headers, preset);
        List<PasswordEntry> back = VaultImporter.build(rows.subList(1, rows.size()), map, null, headers).entries();
        assertEquals(2, back.size());
        for (int i = 0; i < 2; i++) {
            PasswordEntry orig = sample().get(i);
            assertEquals(orig.getService(), back.get(i).getService());
            assertEquals(orig.getAccount(), back.get(i).getAccount());
            assertEquals(orig.getPassword(), back.get(i).getPassword());
            assertEquals(orig.getUrl(), back.get(i).getUrl());
            assertEquals(orig.getNotes().strip(), back.get(i).getNotes());
        }
    }

    @Test
    void importarPreservaEspacosNasPontasDaSenha() {
        PasswordEntry e = new PasswordEntry("S", "a", "  com espaços  ", true, true, true, true, 15).asNew(T0);
        List<List<String>> rows = CsvParser.parse(CsvExporter.toCsv(List.of(e)));
        List<String> headers = rows.get(0);
        var map = VaultImporter.autoMap(headers, VaultImporter.detect(headers));
        assertEquals("  com espaços  ",
                VaultImporter.build(rows.subList(1, rows.size()), map, null, headers).entries().get(0).getPassword());
    }

    @Test
    void importarIgnoraSenhaVaziaOuSoComEspacos() {
        List<String> headers = List.of("name", "url", "username", "password", "note");
        List<List<String>> data = List.of(
                List.of("A", "", "a", "   ", ""),
                List.of("B", "", "b", "", ""),
                List.of("C", "", "c", " x ", ""));
        var map = VaultImporter.autoMap(headers, VaultImporter.detect(headers));
        VaultImporter.Result r = VaultImporter.build(data, map, null, headers);
        assertEquals(2, r.skippedNoPassword());
        assertEquals(" x ", r.entries().get(0).getPassword());
        assertEquals("C", r.entries().get(0).getService());
    }

    @Test
    void lixeiraNaoEExportada() {
        PasswordEntry trashed = new PasswordEntry("Apagada", "x", "segredo-da-lixeira", true, true, true, true, 18)
                .asNew(T0).trashed(T0 + 1);
        String csv = CsvExporter.toCsv(List.of(sample().get(1), trashed));
        assertFalse(csv.contains("segredo-da-lixeira"));
        assertEquals(2, CsvParser.parse(csv).size());
    }

    @Test
    void historicoNaoEExportado() {
        PasswordEntry v1 = new PasswordEntry("S", "a", "senha-antiga-123", true, true, true, true, 16).asNew(T0);
        PasswordEntry v2 = new PasswordEntry("S", "a", "senha-nova-456", true, true, true, true, 14).editedFrom(v1, T0 + 1);
        assertFalse(CsvExporter.toCsv(List.of(v2)).contains("senha-antiga-123"));
    }

    @Test
    void bytesEmUtf8() {
        byte[] bytes = CsvExporter.toCsvBytes(sample());
        assertEquals((byte) 0xEF, bytes[0]);
        assertTrue(new String(bytes, StandardCharsets.UTF_8).contains("família"));
    }

    @Test
    void apagarComSegurancaSobrescreveERemove(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("export.csv");
        Files.write(f, CsvExporter.toCsvBytes(sample()));
        SecureDelete.overwriteAndDelete(f);
        assertFalse(Files.exists(f));
        try (var left = Files.list(dir)) {
            assertEquals(0, left.count()); // nem o arquivo renomeado sobra
        }
    }

    @Test
    void apagarComSegurancaFuncionaComArquivoVazioEGrande(@TempDir Path dir) throws Exception {
        Path empty = Files.createFile(dir.resolve("vazio.csv"));
        SecureDelete.overwriteAndDelete(empty);
        assertFalse(Files.exists(empty));
        Path big = dir.resolve("grande.csv");
        Files.write(big, new byte[200_000]);
        SecureDelete.overwriteAndDelete(big);
        assertFalse(Files.exists(big));
    }

    @Test
    void apagarComSegurancaRecusaPasta(@TempDir Path dir) throws Exception {
        Path sub = Files.createDirectory(dir.resolve("pasta"));
        assertThrows(java.io.IOException.class, () -> SecureDelete.overwriteAndDelete(sub));
        assertTrue(Files.exists(sub));
    }
}
