package com.revolkov.vault.service;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Uma extensão de navegador pareada com este cofre (ver bridge.BridgeServer
 * e docs/EXTENSAO-NAVEGADOR.md). Fica DENTRO do conteúdo cifrado do cofre,
 * como linha de metadados:
 *
 *     \@bridge|1|<id>|<navegador>|<id da extensão>|<nome em base64url>|<criado em ms>|<chave em base64url>
 *
 * A chave de pareamento (32 bytes) só existe aqui e na extensão. Por estar
 * no cofre, com ele bloqueado ninguém consegue usá-la, e trocar a senha
 * mestre ou restaurar um backup apaga todas (o app chama isso).
 *
 * O pareamento vale só para o mesmo navegador e a mesma extensão que o
 * fizeram: um ID copiado para outra extensão não serve.
 */
public record BrowserPairing(String id, String browser, String extensionId, String label, long createdAt, byte[] key) {

    static final String LINE_PREFIX = LeakCheckSummary.META_PREFIX + "bridge|";
    private static final String VERSION = "1";
    /** Mais que isso não faz sentido para uma pessoa; também limita lixo. */
    public static final int MAX_PAIRINGS = 10;
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{16,64}");
    private static final Pattern EXTENSION_ID = Pattern.compile("[A-Za-z0-9@._-]{1,128}");

    public BrowserPairing {
        if (id == null || !ID.matcher(id).matches()
                || !("chromium".equals(browser) || "firefox".equals(browser))
                || extensionId == null || !EXTENSION_ID.matcher(extensionId).matches()
                || label == null || key == null || key.length != 32 || createdAt <= 0) {
            throw new IllegalArgumentException("pareamento inválido");
        }
        label = cleanLabel(label);
        key = key.clone();
    }

    @Override
    public byte[] key() {
        return key.clone();
    }

    /** Nome mostrado na lista: só texto simples, uma linha, no máximo 60 caracteres. */
    public static String cleanLabel(String raw) {
        String s = raw == null ? "" : raw.replaceAll("[\\p{Cntrl}\\p{Cf}]", " ").strip().replaceAll("\\s+", " ");
        if (s.length() > 60) {
            s = s.substring(0, 60);
        }
        return s.isEmpty() ? "?" : s;
    }

    String toLine() {
        Base64.Encoder b64 = Base64.getUrlEncoder().withoutPadding();
        return LINE_PREFIX + VERSION + "|" + id + "|" + browser + "|" + extensionId + "|"
                + b64.encodeToString(label.getBytes(StandardCharsets.UTF_8)) + "|" + createdAt + "|" + b64.encodeToString(key);
    }

    /** Linha estragada ou de versão futura = vazio, nunca exceção (não pode fazer o cofre parecer danificado). */
    static Optional<BrowserPairing> fromLine(String line) {
        if (line == null || !line.startsWith(LINE_PREFIX)) {
            return Optional.empty();
        }
        String[] p = line.substring(LINE_PREFIX.length()).split("\\|", -1);
        if (p.length != 7 || !VERSION.equals(p[0])) {
            return Optional.empty();
        }
        try {
            Base64.Decoder b64 = Base64.getUrlDecoder();
            return Optional.of(new BrowserPairing(p[1], p[2], p[3],
                    new String(b64.decode(p[4]), StandardCharsets.UTF_8), Long.parseLong(p[5]), b64.decode(p[6])));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof BrowserPairing b && id.equals(b.id) && browser.equals(b.browser)
                && extensionId.equals(b.extensionId) && label.equals(b.label) && createdAt == b.createdAt
                && Arrays.equals(key, b.key);
    }

    @Override
    public int hashCode() {
        return id.hashCode();
    }

    @Override
    public String toString() {
        return "BrowserPairing[" + id + ", " + browser + ", " + label + "]"; // sem a chave
    }
}
