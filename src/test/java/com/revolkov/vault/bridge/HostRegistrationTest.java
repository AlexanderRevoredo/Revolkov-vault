package com.revolkov.vault.bridge;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Registro do host nativo, com um "reg.exe" de mentira (o teste nunca toca o registro do Windows). */
class HostRegistrationTest {

    @TempDir
    Path tempDir;

    final List<List<String>> commands = new ArrayList<>();
    int exitCode = 0;

    HostRegistration reg() {
        return new HostRegistration(tempDir.resolve("native-host"), cmd -> {
            commands.add(cmd);
            return exitCode;
        });
    }

    @Test
    void registraManifestosSoComAsNossasExtensoesEAsTresChaves() throws Exception {
        Path relay = tempDir.resolve("REVOLKOV VAULT").resolve("revolkov-bridge.exe");
        HostRegistration r = reg();
        r.register(relay);

        String chromium = Files.readString(r.chromiumManifest());
        String firefox = Files.readString(r.firefoxManifest());
        for (String id : BridgeConfig.CHROMIUM_EXTENSION_IDS) {
            assertTrue(chromium.contains("\"chrome-extension://" + id + "/\""), chromium);
        }
        for (String id : BridgeConfig.FIREFOX_EXTENSION_IDS) {
            assertTrue(firefox.contains("\"" + id + "\""), firefox);
        }
        assertTrue(chromium.contains("\"name\":\"com.revolkov.vault\"") && chromium.contains("\"type\":\"stdio\""));
        assertTrue(chromium.contains(relay.toString().replace("\\", "\\\\")), chromium); // caminho absoluto, escapado
        assertFalse(chromium.contains("allowed_extensions"));
        assertFalse(firefox.contains("allowed_origins"));
        // O mesmo JSON que o navegador vai ler: válido e com os campos certos.
        assertEquals("com.revolkov.vault", com.revolkov.vault.model.Json.parseObject(chromium).get("name"));

        assertEquals(3, commands.size());
        assertEquals(List.of("reg", "add", HostRegistration.CHROMIUM_KEYS.get(0), "/ve", "/t", "REG_SZ", "/d",
                r.chromiumManifest().toAbsolutePath().toString(), "/f"), commands.get(0));
        assertTrue(commands.get(1).get(2).contains("Microsoft\\Edge"));
        assertTrue(commands.get(2).get(2).contains("Mozilla") && commands.get(2).get(7).endsWith("firefox.json"));
        // O Opera e o Opera GX usam a chave do Chrome: nenhuma chave própria.
        assertTrue(commands.stream().noneMatch(c -> c.get(2).contains("Opera")));
    }

    @Test
    void falhaNoRegAvisa() {
        exitCode = 5;
        assertThrows(IOException.class, () -> reg().register(tempDir.resolve("x.exe")));
    }

    @Test
    void desregistrarTiraChavesEManifestosMesmoSeNaoExistirem() throws Exception {
        HostRegistration r = reg();
        r.register(tempDir.resolve("x.exe"));
        commands.clear();
        exitCode = 1; // "não existe": não é erro
        r.unregister();
        assertEquals(3, commands.size());
        assertTrue(commands.stream().allMatch(c -> c.get(1).equals("delete") && c.contains("/f")));
        assertFalse(Files.exists(r.chromiumManifest()));
        assertFalse(Files.exists(r.firefoxManifest()));
        r.unregister(); // de novo, sem nada: tudo bem
    }

    @Test
    void foraDoAppInstaladoNaoHaRele() {
        String before = System.getProperty("jpackage.app-path");
        try {
            System.clearProperty("jpackage.app-path");
            assertTrue(HostRegistration.installedRelay().isEmpty());
            System.setProperty("jpackage.app-path", tempDir.resolve("REVOLKOV VAULT.exe").toString());
            assertTrue(HostRegistration.installedRelay().isEmpty()); // sem o .exe ao lado
        } finally {
            if (before == null) {
                System.clearProperty("jpackage.app-path");
            } else {
                System.setProperty("jpackage.app-path", before);
            }
        }
    }
}
