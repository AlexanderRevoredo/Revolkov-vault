package com.revolkov.vault.service;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A versão que o app mostra é a do pom.xml, e num formato que o instalador do Windows aceita. */
class AppVersionTest {

    @Test
    void versaoVemDoPomEServeParaOInstalador() throws Exception {
        String pom = Files.readString(Path.of("pom.xml"));
        // A primeira <version> depois do <artifactId> do projeto é a do produto.
        Matcher m = Pattern.compile("<artifactId>password-manager</artifactId>\\s*(?:<!--.*?-->\\s*)*<version>([^<]+)</version>",
                Pattern.DOTALL).matcher(pom);
        assertTrue(m.find(), "versão do projeto não encontrada no pom.xml");
        String pomVersion = m.group(1).strip();
        assertEquals(pomVersion, AppVersion.get());
        assertTrue(pomVersion.matches("\\d{1,3}\\.\\d{1,3}\\.\\d{1,5}"),
                "jpackage/MSI só aceita x.y.z numérico (sem -SNAPSHOT): " + pomVersion);
    }
}
