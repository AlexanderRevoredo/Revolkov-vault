package com.revolkov.vault.service;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.Locale;
import java.util.Properties;

/**
 * Trava de período de avaliação.
 *
 * SÓ é ativada quando o build inclui um recurso {@code /trial.properties} no
 * classpath (ver package-trial.ps1). Nos builds normais esse arquivo não
 * existe e {@link #evaluate()} devolve "sem limite".
 *
 * NÃO é DRM: um usuário determinado contorna (atrasar o relógio do sistema,
 * apagar o arquivo de estado). Serve para um teste com prazo combinado, não
 * para impedir cópia. Duas travas combinadas:
 *   - janela de N horas contada a partir da PRIMEIRA execução;
 *   - "hardExpiry": instante absoluto gravado no build, que nem apagar o
 *     estado local ultrapassa.
 * Vale a que vencer primeiro.
 */
public final class TrialGate {

    /**
     * limited  = este build tem prazo (existe /trial.properties);
     * expired  = o prazo já venceu;
     * expiresAt = quando vence (só faz sentido se limited).
     */
    public record Status(boolean limited, boolean expired, Instant expiresAt) {
    }

    private static final String STATE_FILE = ".trial";
    // Se o relógio "voltar" mais que isto em relação ao último acesso, tratamos
    // como adulteração e vencemos o teste.
    private static final long CLOCK_ROLLBACK_SLACK_MS = 3_600_000L;

    private TrialGate() {
    }

    public static Status evaluate() {
        Properties cfg = loadTrialConfig();
        if (cfg == null) {
            return new Status(false, false, null); // build normal
        }

        long hardExpiry = parseLong(cfg.getProperty("hardExpiry"), Long.MAX_VALUE);
        long windowMs = parseLong(cfg.getProperty("windowHours"), 48) * 3_600_000L;

        Path stateFile = PasswordStorage.defaultDirectory().resolve(STATE_FILE);
        long now = System.currentTimeMillis();
        long firstRun = now;
        long lastSeen = 0;

        try {
            if (Files.exists(stateFile)) {
                Properties st = new Properties();
                try (InputStream in = Files.newInputStream(stateFile)) {
                    st.load(in);
                }
                firstRun = parseLong(st.getProperty("firstRun"), now);
                lastSeen = parseLong(st.getProperty("lastSeen"), 0);
            }
        } catch (IOException ignored) {
            // estado ilegível: trata como primeira execução agora
        }

        long effectiveExpiry = Math.min(hardExpiry, firstRun + windowMs);
        boolean clockRolledBack = lastSeen > 0 && now < lastSeen - CLOCK_ROLLBACK_SLACK_MS;
        boolean expired = clockRolledBack || now >= effectiveExpiry;

        if (!expired) {
            persist(stateFile, firstRun, Math.max(now, lastSeen));
        }
        return new Status(true, expired, Instant.ofEpochMilli(effectiveExpiry));
    }

    public static String formatExpiry(Instant instant, Locale locale) {
        return DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)
                .withLocale(locale)
                .withZone(ZoneId.systemDefault())
                .format(instant);
    }

    private static Properties loadTrialConfig() {
        try (InputStream in = TrialGate.class.getResourceAsStream("/trial.properties")) {
            if (in == null) {
                return null;
            }
            Properties p = new Properties();
            p.load(in);
            return p;
        } catch (IOException e) {
            return null;
        }
    }

    private static void persist(Path file, long firstRun, long lastSeen) {
        Properties p = new Properties();
        p.setProperty("firstRun", Long.toString(firstRun));
        p.setProperty("lastSeen", Long.toString(lastSeen));
        try {
            Files.createDirectories(file.getParent());
            try (OutputStream out = Files.newOutputStream(file)) {
                p.store(out, "REVOLKOV VAULT trial state");
            }
        } catch (IOException ignored) {
            // sem persistência: a janela de N horas reinicia na próxima
            // abertura, mas o hardExpiry do build continua valendo
        }
    }

    private static long parseLong(String value, long fallback) {
        try {
            return value == null ? fallback : Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
