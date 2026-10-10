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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Os três idiomas têm exatamente as mesmas chaves, e toda chave usada no MainApp existe. */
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
    void toda_chave_usada_no_MainApp_existe() throws IOException {
        Set<String> pt = keys("pt");
        String source = Files.readString(Path.of("src/main/java/com/revolkov/vault/MainApp.java"));
        Matcher m = Pattern.compile("\\btr\\(\"([a-z0-9._]+)\"(?!\\s*\\+)").matcher(source);
        Set<String> missing = new TreeSet<>();
        while (m.find()) {
            if (!pt.contains(m.group(1))) {
                missing.add(m.group(1));
            }
        }
        // Chaves montadas em tempo de execução na página Segurança.
        for (String mode : new String[]{"never", "manual", "weekly", "monthly"}) {
            for (String prefix : new String[]{"leakcheck.mode.", "leakcheck.schedule.help."}) {
                if (!pt.contains(prefix + mode)) {
                    missing.add(prefix + mode);
                }
            }
        }
        assertTrue(missing.isEmpty(), "chaves ausentes: " + missing);
    }
}
