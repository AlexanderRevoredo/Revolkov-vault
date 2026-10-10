package com.revolkov.vault.service;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** A propriedade vault.dir troca a pasta do cofre para todo o app; sem ela, nada muda. */
class VaultDirectoryTest extends VaultTestSupport {

    @Test
    void todosOsArquivosDoAppSeguemVaultDir() {
        assertEquals(vaultDir, PasswordStorage.defaultDirectory());
        assertEquals(vaultDir.resolve("logs"), AppLog.logDirectory());
    }

    @Test
    void semAPropriedadeOPadraoContinuaOMesmo() {
        String saved = System.getProperty("vault.dir");
        System.clearProperty("vault.dir");
        try {
            // Só calcula o caminho — nada é lido nem gravado nele.
            assertEquals(Path.of(System.getProperty("user.home"), "password-manager"),
                    PasswordStorage.defaultDirectory());
        } finally {
            System.setProperty("vault.dir", saved);
        }
    }
}
