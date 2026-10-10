package com.revolkov.vault.service;

import com.revolkov.vault.model.PasswordEntry;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Migração do passwords.txt em texto puro (B3): se ele não puder ser lido,
 * NÃO pode ser apagado — e nenhum cofre vazio é criado no lugar.
 */
class LegacyMigrationTest extends VaultTestSupport {

    private Path legacyFile() {
        return vaultDir.resolve("passwords.txt");
    }

    @Test
    void arquivoLegadoComLinhaInvalidaEhPreservado() throws Exception {
        byte[] content = ("Netflix|ana|s3nha|true|true|true|false|12\n"
                + "linha quebrada sem campos suficientes\n").getBytes(StandardCharsets.UTF_8);
        Files.write(legacyFile(), content);

        PasswordStorage.LegacyImportException e = assertThrows(PasswordStorage.LegacyImportException.class,
                () -> PasswordStorage.createNew("nova".toCharArray()));

        assertEquals(legacyFile(), e.file());
        assertArrayEquals(content, Files.readAllBytes(legacyFile()));
        assertFalse(Files.exists(vaultFile()));
    }

    @Test
    void arquivoLegadoComEncodingInvalidoEhPreservado() throws Exception {
        byte[] content = {'a', '|', 'b', '|', (byte) 0xC3, (byte) 0x28, '\n'}; // UTF-8 inválido
        Files.write(legacyFile(), content);

        assertThrows(PasswordStorage.LegacyImportException.class,
                () -> PasswordStorage.createNew("nova".toCharArray()));

        assertArrayEquals(content, Files.readAllBytes(legacyFile()));
        assertFalse(Files.exists(vaultFile()));
    }

    @Test
    void arquivoLegadoBomEhImportadoEDepoisApagado() throws Exception {
        Files.writeString(legacyFile(),
                "Netflix|ana|s3nha\\|x|true|true|true|false|12\nBanco|joão|pä|false|true|false|true|8\n",
                StandardCharsets.UTF_8);

        PasswordStorage storage = PasswordStorage.createNew("nova".toCharArray());

        List<PasswordEntry> expected = List.of(
                new PasswordEntry("Netflix", "ana", "s3nha|x", true, true, true, false, 12),
                new PasswordEntry("Banco", "joão", "pä", false, true, false, true, 8));
        assertSameEntries(expected, storage.loadAll());
        assertSameEntries(expected, PasswordStorage.unlock("nova".toCharArray()).loadAll());
        assertFalse(Files.exists(legacyFile()));
    }
}
