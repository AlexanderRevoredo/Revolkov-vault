package com.revolkov.vault.service;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

/**
 * Versão do produto, lida de /app-version.properties — arquivo que o Maven
 * gera a partir do {@code <version>} do pom.xml (a única fonte da versão).
 * Rodando sem o Maven ter processado os recursos, devolve "dev".
 */
public final class AppVersion {

    private static final String VERSION = load();

    private AppVersion() {
    }

    public static String get() {
        return VERSION;
    }

    private static String load() {
        try (InputStream in = AppVersion.class.getResourceAsStream("/app-version.properties")) {
            if (in == null) {
                return "dev";
            }
            Properties p = new Properties();
            p.load(in);
            String v = p.getProperty("version", "").strip();
            return v.isEmpty() || v.contains("${") ? "dev" : v;
        } catch (IOException e) {
            return "dev";
        }
    }
}
