package com.revolkov.vault.service;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.Optional;

/**
 * Decide se o "Site" de uma credencial pode ser aberto no navegador.
 *
 * Só aceita http/https com um host plausível. Sem esquema, assume https
 * ("netflix.com" -> https://netflix.com). Qualquer outra coisa (javascript:,
 * file:, texto solto, espaços) devolve vazio — e aí o botão "Abrir site"
 * simplesmente não aparece, em vez de abrir algo inesperado.
 */
public final class SiteUrl {

    private SiteUrl() {
    }

    public static Optional<URI> browsable(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        String u = raw.strip();
        if (u.isEmpty() || u.chars().anyMatch(Character::isWhitespace)) {
            return Optional.empty();
        }
        if (!u.matches("(?i)^[a-z][a-z0-9+.-]*://.*")) {
            if (u.contains(":") && !u.matches("^[^/]+:\\d+(/.*)?$")) {
                return Optional.empty(); // "javascript:..." e outros esquemas sem "//"
            }
            u = "https://" + u;
        }
        try {
            URI uri = new URI(u);
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            String host = uri.getHost();
            if (!scheme.equals("http") && !scheme.equals("https")) {
                return Optional.empty();
            }
            if (host == null || !(host.contains(".") || host.equalsIgnoreCase("localhost"))) {
                return Optional.empty();
            }
            return Optional.of(uri);
        } catch (URISyntaxException e) {
            return Optional.empty();
        }
    }
}
