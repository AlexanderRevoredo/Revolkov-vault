package com.revolkov.vault.service;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.net.IDN;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Decide se uma credencial vale para a página aberta no navegador (extensão,
 * etapa 4). As regras são conservadoras de propósito, porque oferecer a senha
 * no site errado é exatamente o que um site falso quer:
 *
 *  - compara só o HOST do campo "Site" da credencial com o da página: nunca
 *    nome do serviço, título da página ou endereço "parecido";
 *  - mesmo host: vale. Subdomínio do host salvo (salvo google.com, página
 *    accounts.google.com): vale, DESDE QUE o host salvo não seja um sufixo
 *    público (Public Suffix List da Mozilla, embutida). Sem isso, uma
 *    credencial salva como "github.io" valeria para qualquer site do GitHub
 *    Pages. O contrário (salvo accounts.google.com, página google.com) nunca;
 *  - página em HTTPS: vale para credencial https ou http (é o mesmo site,
 *    mais seguro). Página em HTTP: só se a credencial também for HTTP e o
 *    host for idêntico;
 *  - porta: se a credencial tem porta, a página precisa ter a mesma; se não
 *    tem, a página precisa estar na porta padrão;
 *  - IP, "localhost" e nomes sem ponto: só idênticos;
 *  - credencial sem "Site" preenchido nunca aparece.
 */
public final class SiteMatcher {

    private SiteMatcher() {
    }

    // --- Public Suffix List ---

    private static volatile Rules rules;

    private record Rules(Set<String> normal, Set<String> wildcard, Set<String> exception) {
    }

    private static Rules rules() {
        Rules r = rules;
        if (r == null) {
            synchronized (SiteMatcher.class) {
                if (rules == null) {
                    rules = load();
                }
                r = rules;
            }
        }
        return r;
    }

    private static Rules load() {
        Set<String> normal = new HashSet<>();
        Set<String> wildcard = new HashSet<>();
        Set<String> exception = new HashSet<>();
        try (InputStream in = SiteMatcher.class.getResourceAsStream("/psl/public_suffix_list.dat")) {
            if (in == null) {
                throw new IllegalStateException("public_suffix_list.dat ausente");
            }
            BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            String line;
            while ((line = r.readLine()) != null) {
                line = line.strip();
                if (line.isEmpty() || line.startsWith("//")) {
                    continue;
                }
                line = line.split("\\s")[0];
                if (line.startsWith("!")) {
                    exception.add(ascii(line.substring(1)));
                } else if (line.startsWith("*.")) {
                    wildcard.add(ascii(line.substring(2)));
                } else {
                    normal.add(ascii(line));
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return new Rules(normal, wildcard, exception);
    }

    private static String ascii(String domain) {
        return IDN.toASCII(domain, IDN.ALLOW_UNASSIGNED).toLowerCase(Locale.ROOT);
    }

    /** O sufixo público do host ("com", "com.br", "github.io"...). Sem regra conhecida, o último rótulo. */
    static String publicSuffix(String host) {
        Rules r = rules();
        String[] labels = host.split("\\.");
        for (int i = 0; i < labels.length; i++) {
            String candidate = String.join(".", java.util.Arrays.copyOfRange(labels, i, labels.length));
            if (r.exception().contains(candidate)) {
                return String.join(".", java.util.Arrays.copyOfRange(labels, i + 1, labels.length));
            }
            if (r.normal().contains(candidate)) {
                return candidate;
            }
            if (i + 1 < labels.length
                    && r.wildcard().contains(String.join(".", java.util.Arrays.copyOfRange(labels, i + 1, labels.length)))) {
                return candidate;
            }
        }
        return labels[labels.length - 1];
    }

    /** true se o host inteiro é um sufixo público (ninguém "é dono" dele). */
    static boolean isPublicSuffix(String host) {
        return publicSuffix(host).equals(host);
    }

    // --- Endereços ---

    /** Uma página ou credencial já reduzida ao que importa para comparar. */
    record Site(String scheme, String host, int port) {
        boolean ipOrSingleLabel() {
            return !host.contains(".") || host.matches("\\d+(\\.\\d+){3}") || host.contains(":");
        }
    }

    /** A página do navegador: só http/https com host. */
    static Optional<Site> page(String url) {
        if (url == null || url.length() > 4096) {
            return Optional.empty();
        }
        try {
            return site(new URI(url));
        } catch (URISyntaxException e) {
            return Optional.empty();
        }
    }

    private static Optional<Site> site(URI uri) {
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost();
        if (host == null && uri.getRawAuthority() != null) {
            // Host com acento ("açaí.com.br"): o URI do Java não o reconhece como
            // host, então tira usuário e porta da "autoridade" na mão.
            String auth = uri.getRawAuthority();
            auth = auth.substring(auth.lastIndexOf('@') + 1);
            host = auth.replaceFirst(":\\d+$", "");
        }
        if (!(scheme.equals("http") || scheme.equals("https")) || host == null || host.isBlank()) {
            return Optional.empty();
        }
        try {
            host = ascii(host.endsWith(".") ? host.substring(0, host.length() - 1) : host);
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }
        int defaultPort = scheme.equals("https") ? 443 : 80;
        int port = uri.getPort() == defaultPort ? -1 : uri.getPort();
        return Optional.of(new Site(scheme, host, port));
    }

    /** O "Site" da credencial; sem esquema, vale como https (como em SiteUrl). */
    static Optional<Site> saved(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        String u = raw.strip();
        if (u.isEmpty() || u.length() > 4096 || u.chars().anyMatch(Character::isWhitespace)) {
            return Optional.empty();
        }
        if (!u.matches("(?i)^[a-z][a-z0-9+.-]*://.*")) {
            u = "https://" + u;
        }
        return page(u);
    }

    /** O host da página para mostrar ("accounts.google.com"); vazio se não for http/https. */
    public static Optional<String> pageHost(String pageUrl) {
        return page(pageUrl).map(Site::host);
    }

    /** A credencial com o "Site" {@code savedUrl} vale para a página {@code pageUrl}? */
    public static boolean matches(String savedUrl, String pageUrl) {
        Optional<Site> page = page(pageUrl);
        Optional<Site> saved = saved(savedUrl);
        if (page.isEmpty() || saved.isEmpty()) {
            return false;
        }
        Site p = page.get();
        Site s = saved.get();
        if (p.port() != s.port()) {
            return false;
        }
        if (p.scheme().equals("http") && !s.scheme().equals("http")) {
            return false; // credencial de site seguro nunca vai para página sem HTTPS
        }
        if (p.host().equals(s.host())) {
            return true;
        }
        if (p.scheme().equals("http") || s.ipOrSingleLabel() || p.ipOrSingleLabel()) {
            return false; // sem HTTPS, IP ou nome sem ponto: só idêntico
        }
        return p.host().endsWith("." + s.host()) && !isPublicSuffix(s.host());
    }
}
