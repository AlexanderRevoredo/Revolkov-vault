package com.revolkov.vault.bridge;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Registro do host nativo no Linux, sempre numa "home" temporária. */
class LinuxHostRegistrationTest {

    @TempDir
    Path home;

    @Test
    void registraSoNosNavegadoresQueExistemEDesfaz() throws Exception {
        Path config = home.resolve(".config");
        Files.createDirectories(config.resolve("google-chrome"));
        LinuxHostRegistration r = new LinuxHostRegistration(home, config);
        Path relay = home.resolve("revolkov-bridge");
        r.register(relay);
        r.register(relay); // de novo, como a cada abertura do app

        assertEquals(HostRegistration.chromiumManifestJson(relay), Files.readString(r.chromiumManifest("google-chrome")));
        assertEquals(HostRegistration.firefoxManifestJson(relay), Files.readString(
                home.resolve(".mozilla/native-messaging-hosts/com.revolkov.vault.json")));
        assertFalse(Files.exists(config.resolve("microsoft-edge")), "não cria pasta de navegador ausente");

        r.unregister();
        assertFalse(Files.exists(r.chromiumManifest("google-chrome")));
        assertFalse(Files.exists(r.firefoxManifest()));
        r.unregister(); // sem nada: tudo bem
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    void achaOReleAoLadoDoAppInstalado() throws Exception {
        String before = System.getProperty("jpackage.app-path");
        try {
            System.setProperty("jpackage.app-path", home.resolve("revolkov-vault").toString());
            assertEquals(Optional.empty(), HostRegistration.installedRelay());
            Path relay = Files.createFile(home.resolve("revolkov-bridge"));
            assertEquals(Optional.of(relay), HostRegistration.installedRelay());
            assertTrue(relay.isAbsolute());
        } finally {
            if (before == null) {
                System.clearProperty("jpackage.app-path");
            } else {
                System.setProperty("jpackage.app-path", before);
            }
        }
    }
}
