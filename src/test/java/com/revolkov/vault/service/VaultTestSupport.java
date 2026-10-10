package com.revolkov.vault.service;

import com.revolkov.vault.model.PasswordEntry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * Base de todos os testes que tocam em disco: cada teste ganha uma pasta de
 * cofre DESCARTÁVEL (@TempDir) via a propriedade "vault.dir". Nenhum teste
 * pode ler ou gravar o ~/password-manager real — o setUp confere isso.
 */
abstract class VaultTestSupport {

    /** Senhas e frase dos cofres de exemplo em src/test/resources/fixtures (ver README lá). */
    static final String FIXTURE_PASSWORD_1 = "Fixture-Senha-1!";
    static final String FIXTURE_PASSWORD_2 = "Fixture-Senha-2!";
    static final String FIXTURE_PASSWORD_3 = "Fixture-Senha-3!";

    @TempDir
    Path tempDir;

    Path vaultDir;
    private String previousVaultDir;

    @BeforeEach
    void isolateVaultDirectory() throws IOException {
        vaultDir = tempDir.resolve("vault");
        Files.createDirectories(vaultDir);
        previousVaultDir = System.getProperty("vault.dir");
        System.setProperty("vault.dir", vaultDir.toString());

        Path real = Path.of(System.getProperty("user.home"), "password-manager").toAbsolutePath().normalize();
        Path used = PasswordStorage.defaultDirectory().toAbsolutePath().normalize();
        assertFalse(used.startsWith(real), "teste apontando para o cofre REAL: " + used);
        assertEquals(vaultDir.toAbsolutePath().normalize(), used);
    }

    @AfterEach
    void restoreVaultDirectory() {
        if (previousVaultDir == null) {
            System.clearProperty("vault.dir");
        } else {
            System.setProperty("vault.dir", previousVaultDir);
        }
    }

    Path vaultFile() {
        return vaultDir.resolve("vault.dat");
    }

    static byte[] fixture(String name) throws IOException {
        try (InputStream in = VaultTestSupport.class.getResourceAsStream("/fixtures/" + name)) {
            if (in == null) {
                throw new IOException("fixture ausente: " + name);
            }
            return in.readAllBytes();
        }
    }

    static List<String> fixturePhrase() throws IOException {
        return Arrays.asList(new String(fixture("v2-com-frase.phrase.txt"), StandardCharsets.UTF_8).trim().split(" "));
    }

    /** Exatamente o que o gerador gravou em cada cofre de exemplo (tag A, B ou C). */
    static List<PasswordEntry> fixtureEntries(String tag) {
        return List.of(
                new PasswordEntry("Netflix", "ana@example.com", "S3nh@|com\\barra", "https://netflix.com",
                        "linha 1\nlinha 2 com | pipe e \\ barra\r\nação, coração, ñandú", true, true, true, true, 16),
                new PasswordEntry("Banco Ç", "joão.silva", "pässwörd-ção", "", "", true, false, true, false, 12),
                new PasswordEntry("GitHub " + tag, "dev", "x|y\\z\nw", "github.com", "nota simples", false, true, false, true, 20));
    }

    /** Compara pelo formato de linha gravado (todos os campos, inclusive url/notas/opções). */
    static void assertSameEntries(List<PasswordEntry> expected, List<PasswordEntry> actual) {
        assertEquals(expected.stream().map(PasswordEntry::toLine).toList(),
                actual.stream().map(PasswordEntry::toLine).toList());
    }

    static List<PasswordEntry> someEntries(int n) {
        return java.util.stream.IntStream.range(0, n)
                .mapToObj(i -> new PasswordEntry("Serviço " + i, "conta" + i, "senha|" + i, true, true, true, false, 12))
                .toList();
    }
}
