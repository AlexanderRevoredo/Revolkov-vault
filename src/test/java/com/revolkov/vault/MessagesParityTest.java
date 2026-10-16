package com.revolkov.vault;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Os três idiomas têm exatamente as mesmas chaves, e toda chave usada na interface existe. */
class MessagesParityTest {

    private static Set<String> keys(String lang) throws IOException {
        Properties p = new Properties();
        try (InputStream in = MessagesParityTest.class.getResourceAsStream("/messages_" + lang + ".properties")) {
            p.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        return new TreeSet<>(p.stringPropertyNames());
    }

    @Test
    void mesmasChavesNosTresIdiomas() throws IOException {
        Set<String> pt = keys("pt");
        assertEquals(pt, keys("en"));
        assertEquals(pt, keys("es"));
    }

    @Test
    void toda_chave_usada_na_interface_existe() throws IOException {
        Set<String> pt = keys("pt");
        // MainApp usa tr("..."); as partes separadas (TrashPage, BackupPage...) usam app.text("...").
        Pattern use = Pattern.compile("(?:\\btr|\\bapp\\.text)\\(\"([a-z0-9._]+)\"(?!\\s*\\+)");
        Set<String> missing = new TreeSet<>();
        int files = 0;
        try (Stream<Path> sources = Files.list(Path.of("src/main/java/com/revolkov/vault"))) {
            for (Path file : sources.filter(f -> f.toString().endsWith(".java")).toList()) {
                files++;
                Matcher m = use.matcher(Files.readString(file));
                while (m.find()) {
                    if (!pt.contains(m.group(1))) {
                        missing.add(file.getFileName() + ": " + m.group(1));
                    }
                }
            }
        }
        assertTrue(files > 1, "não achou os arquivos da interface");
        // Chaves montadas em tempo de execução na página Segurança.
        for (String mode : new String[]{"never", "manual", "weekly", "monthly"}) {
            for (String prefix : new String[]{"leakcheck.mode.", "leakcheck.schedule.help."}) {
                if (!pt.contains(prefix + mode)) {
                    missing.add(prefix + mode);
                }
            }
        }
        // Estado do registro do componente nos navegadores (SettingsPage).
        for (String state : new String[]{"dev", "pending", "registered", "failed"}) {
            if (!pt.contains("settings.browser.host." + state)) {
                missing.add("settings.browser.host." + state);
            }
        }
        assertTrue(missing.isEmpty(), "chaves ausentes: " + missing);
    }
}
