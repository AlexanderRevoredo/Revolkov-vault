package com.revolkov.vault.service;

import com.revolkov.vault.model.PasswordEntry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Favoritas e etiquetas: normalização, formato v3, edição, backup e lixeira. */
class TagsFavoritesTest extends VaultTestSupport {

    private static final char[] PW = "Teste-Etiquetas-1!".toCharArray();
    private static final long T0 = 1_760_000_000_000L;

    private static PasswordEntry base() {
        return new PasswordEntry("Serviço", "conta", "senha", "", "", true, true, true, false, 14);
    }

    @Test
    void entradaDoFormularioViraEtiquetasLimpas() {
        assertEquals(List.of("Trabalho", "banco", "família feliz"),
                PasswordEntry.parseTagInput("  Trabalho , banco;;  família   feliz , trabalho, ,BANCO "));
        assertEquals(List.of(), PasswordEntry.parseTagInput("  , ; "));
        assertEquals(List.of(), PasswordEntry.parseTagInput(null));
    }

    @Test
    void limitesDeTamanhoEQuantidade() {
        String longTag = "🔐".repeat(40);
        List<String> one = PasswordEntry.normalizeTags(List.of(longTag));
        assertEquals(PasswordEntry.MAX_TAG_LENGTH, one.get(0).codePointCount(0, one.get(0).length()));

        List<String> many = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            many.add("t" + i);
        }
        List<String> kept = PasswordEntry.normalizeTags(many);
        assertEquals(PasswordEntry.MAX_TAGS, kept.size());
        assertEquals("t0", kept.get(0));
    }

    @Test
    void idaEVoltaNoFormatoV3() {
        PasswordEntry e = base().withTags(List.of("a\"b", "vírgula, não", "x]y")).withFavorite(true).asNew(T0);
        String line = e.toJsonLine();
        assertTrue(line.contains("\"favorite\":true"), line);
        PasswordEntry back = PasswordEntry.fromJsonLine(line);
        assertTrue(back.isFavorite());
        assertEquals(e.getTags(), back.getTags());
        assertEquals(line, back.toJsonLine());
    }

    @Test
    void semFavoritaNemEtiquetasALinhaNaoMuda() {
        String line = base().asNew(T0).toJsonLine();
        assertFalse(line.contains("favorite") || line.contains("tags"), line);
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"favorite\":\"sim\"", "\"favorite\":1", "\"tags\":\"a\"", "\"tags\":[1]", "\"tags\":[\"a\",]", "\"tags\":[{\"a\":1}]"})
    void valoresInvalidosSaoRecusados(String field) {
        String line = "{\"v\":3,\"id\":\"x\",\"service\":\"S\",\"account\":\"a\",\"password\":\"p\","
                + "\"upper\":true,\"lower\":true,\"numbers\":true,\"symbols\":true,\"length\":1," + field + "}";
        assertThrows(IllegalArgumentException.class, () -> PasswordEntry.fromJsonLine(line));
    }

    @Test
    void etiquetasLidasDoArquivoTambemSaoNormalizadas() {
        String line = "{\"v\":3,\"id\":\"x\",\"service\":\"S\",\"account\":\"a\",\"password\":\"p\","
                + "\"upper\":true,\"lower\":true,\"numbers\":true,\"symbols\":true,\"length\":1,"
                + "\"tags\":[\" A \",\"a\",\"\",\"B\"]}";
        assertEquals(List.of("A", "B"), PasswordEntry.fromJsonLine(line).getTags());
    }

    @Test
    void edicaoUsaOQueOFormularioMandaEFavoritarNaoMudaDatas() {
        PasswordEntry v1 = base().withTags(List.of("a")).withFavorite(true).asNew(T0);
        PasswordEntry v2 = base().withTags(List.of("b", "c")).editedFrom(v1, T0 + 5);
        assertEquals(List.of("b", "c"), v2.getTags());
        assertFalse(v2.isFavorite());

        PasswordEntry fav = v2.withFavorite(true);
        assertEquals(v2.getUpdatedAt(), fav.getUpdatedAt());
        assertEquals(v2.getId(), fav.getId());
        assertTrue(fav.hasTag("B"));
    }

    @Test
    void favoritarOuEtiquetarContaParaOLembreteDeBackup() {
        PasswordEntry v1 = base().asNew(T0);
        assertTrue(BackupPolicy.savedCredentialNeedsBackup(v1, v1.withFavorite(true)));
        assertTrue(BackupPolicy.savedCredentialNeedsBackup(v1, v1.withTags(List.of("x"))));
        assertFalse(BackupPolicy.savedCredentialNeedsBackup(v1, v1.withTags(List.of())));
    }

    @Test
    void sobrevivemASalvarAbrirLixeiraEBackup() throws Exception {
        PasswordStorage s = PasswordStorage.createNew(PW);
        PasswordEntry a = base().withTags(Arrays.asList("trabalho", "banco")).withFavorite(true).asNew(T0);
        s.saveAll(List.of(a));
        PasswordEntry reopened = PasswordStorage.unlock(PW).loadAll().get(0);
        assertEquals(a.getTags(), reopened.getTags());
        assertTrue(reopened.isFavorite());

        s.saveAll(List.of(), List.of(reopened.trashed(System.currentTimeMillis())));
        PasswordEntry back = PasswordStorage.unlock(PW).loadTrash().get(0).restored();
        assertEquals(a.getTags(), back.getTags());
        assertTrue(back.isFavorite());

        s.saveAll(List.of(back));
        var file = tempDir.resolve("tags.rvkv");
        s.createBackup(file, T0);
        PasswordEntry restored = PasswordStorage.restoreFromBackup(file, PW).loadAll().get(0);
        assertEquals(a.getTags(), restored.getTags());
        assertTrue(restored.isFavorite());
    }
}
