package com.revolkov.vault.service;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Ícones de marca conhecidos, para o avatar das credenciais (ver MainApp:
 * credentialCell/buildReadDetail). Os dados vêm de /icons/brands.tsv,
 * embutido nos recursos do app: caminho vetorial (SVGPath) + cor oficial de
 * cada marca, sem NENHUMA chamada de rede — o mesmo princípio "tudo local"
 * do resto do cofre.
 *
 * Fonte dos ícones: projeto Simple Icons (github.com/simple-icons/simple-icons),
 * desenhos sob licença CC0. Só entram marcas que o próprio projeto ainda
 * distribui hoje: várias marcas grandes — Microsoft (e Windows/Office/Outlook/
 * Skype/Xbox/OneDrive), Amazon (e AWS/Kindle/Prime), LinkedIn, Adobe (e todos
 * os produtos), Slack, Salesforce, Yahoo, Canva, Nintendo, Heroku, Bumble,
 * Kraken e Alibaba/MercadoLibre "puros" — foram retiradas de lá a pedido dos
 * detentores da marca. Essas credenciais simplesmente não têm entrada aqui e
 * caem no monograma colorido de sempre (ver MainApp.monogram/monogramColor);
 * não valeria a pena (nem seria prudente) buscar o desenho delas em outro
 * lugar só para contornar uma remoção que o próprio projeto de origem fez por
 * motivo legal.
 */
public final class BrandIcons {

    /** Um ícone de marca: o "d" de um &lt;path&gt; SVG (viewBox 0 0 24 24) + a cor oficial (hex sem "#"). */
    public record BrandIcon(String slug, String title, String hex, String pathData) {
    }

    private static final Map<String, BrandIcon> BY_SLUG = loadIcons();
    private static final Map<String, String> ALIASES = buildAliases();

    // Domínios brasileiros/comuns de 2º nível: sem isso, "gupy.com.br" daria
    // "com" como "nome" do site em vez de "gupy".
    private static final Set<String> TWO_LEVEL_TLDS = Set.of(
            "com.br", "net.br", "org.br", "gov.br", "co.uk", "com.mx", "com.ar");

    private BrandIcons() {
        // classe utilitária: só métodos estáticos
    }

    /**
     * Tenta achar um ícone de marca para esta credencial: primeiro pelo nome
     * do serviço digitado, depois (se não achar nada) pelo domínio da URL
     * cadastrada. Devolve vazio se não reconhecer nada — quem chama cai pro
     * monograma de sempre.
     */
    public static Optional<BrandIcon> lookup(String serviceName, String url) {
        String slug = matchAlias(normalize(serviceName));
        if (slug == null) {
            String host = hostOf(url);
            if (host != null) {
                slug = matchAlias(normalize(host));
                if (slug == null) {
                    slug = matchAlias(normalize(registrableLabel(host)));
                }
            }
        }
        return slug == null ? Optional.empty() : Optional.ofNullable(BY_SLUG.get(slug));
    }

    /**
     * Compara o texto normalizado contra os apelidos conhecidos: primeiro
     * igualdade exata; só depois tenta "contém", e mesmo assim só para
     * apelidos com pelo menos 5 caracteres — sem esse mínimo, apelidos curtos
     * como "x" ou "ea" combinariam com qualquer palavra que só passe por
     * acaso por essas letras.
     */
    private static String matchAlias(String normalized) {
        if (normalized == null || normalized.isEmpty()) {
            return null;
        }
        String exact = ALIASES.get(normalized);
        if (exact != null) {
            return exact;
        }
        for (Map.Entry<String, String> entry : ALIASES.entrySet()) {
            String alias = entry.getKey();
            if (alias.length() >= 5 && normalized.contains(alias)) {
                return entry.getValue();
            }
        }
        return null;
    }

    /** Minúsculas, sem acento, só letras e números — pra comparar "Proton Mail" com "protonmail". */
    private static String normalize(String s) {
        if (s == null) {
            return "";
        }
        String semAcento = Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        return semAcento.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    private static String hostOf(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        try {
            String comEsquema = url.strip().matches("(?i)^https?://.*") ? url.strip() : "https://" + url.strip();
            String host = URI.create(comEsquema).getHost();
            if (host == null) {
                return null;
            }
            return host.startsWith("www.") ? host.substring(4) : host;
        } catch (RuntimeException e) {
            return null; // URL mal formada: sem host, sem correspondência por domínio
        }
    }

    /** "linkedin" a partir de "www.linkedin.com"; "gupy" a partir de "gupy.com.br". */
    private static String registrableLabel(String host) {
        for (String suffix : TWO_LEVEL_TLDS) {
            if (host.endsWith("." + suffix)) {
                String semSufixo = host.substring(0, host.length() - suffix.length() - 1);
                String[] partes = semSufixo.split("\\.");
                return partes.length == 0 ? null : partes[partes.length - 1];
            }
        }
        String[] labels = host.split("\\.");
        return labels.length < 2 ? host : labels[labels.length - 2];
    }

    private static Map<String, BrandIcon> loadIcons() {
        Map<String, BrandIcon> map = new LinkedHashMap<>();
        try (InputStream in = BrandIcons.class.getResourceAsStream("/icons/brands.tsv")) {
            if (in == null) {
                return map;
            }
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.isBlank()) {
                        continue;
                    }
                    String[] parts = line.split("\t", 4);
                    if (parts.length == 4) {
                        map.put(parts[0], new BrandIcon(parts[0], parts[1], parts[2], parts[3]));
                    }
                }
            }
        } catch (IOException e) {
            AppLog.fine("falha ao carregar o pacote de ícones de marca", e);
        }
        return map;
    }

    /**
     * Apelidos conhecidos -> slug do ícone. Gerado a partir do título/slug de
     * cada ícone em brands.tsv, mais alguns apelidos comuns em pt-BR/en/es
     * (ex.: "zap"/"whats" para WhatsApp) escolhidos à mão.
     */
    private static Map<String, String> buildAliases() {
        Map<String, String> m = new LinkedHashMap<>();
            m.put("1pass", "1password");
            m.put("1password", "1password");
            m.put("airbnb", "airbnb");
            m.put("aliexpress", "aliexpress");
            m.put("amd", "amd");
            m.put("americanexpress", "americanexpress");
            m.put("amex", "americanexpress");
            m.put("apple", "apple");
            m.put("applemusic", "applemusic");
            m.put("appstore", "appstore");
            m.put("asana", "asana");
            m.put("battledotnet", "battledotnet");
            m.put("battlenet", "battledotnet");
            m.put("behance", "behance");
            m.put("binance", "binance");
            m.put("bitbucket", "bitbucket");
            m.put("bitwarden", "bitwarden");
            m.put("booking", "bookingdotcom");
            m.put("bookingcom", "bookingdotcom");
            m.put("bookingdotcom", "bookingdotcom");
            m.put("box", "box");
            m.put("chrome", "googlechrome");
            m.put("cloudflare", "cloudflare");
            m.put("coinbase", "coinbase");
            m.put("confluence", "confluence");
            m.put("coursera", "coursera");
            m.put("deezer", "deezer");
            m.put("dell", "dell");
            m.put("digitalocean", "digitalocean");
            m.put("discord", "discord");
            m.put("docker", "docker");
            m.put("dribbble", "dribbble");
            m.put("drivegoogle", "googledrive");
            m.put("dropbox", "dropbox");
            m.put("duolingo", "duolingo");
            m.put("ea", "ea");
            m.put("eaplay", "ea");
            m.put("ebay", "ebay");
            m.put("edx", "edx");
            m.put("epicgames", "epicgames");
            m.put("etsy", "etsy");
            m.put("evernote", "evernote");
            m.put("expedia", "expedia");
            m.put("expressvpn", "expressvpn");
            m.put("facebook", "facebook");
            m.put("figma", "figma");
            m.put("firebase", "firebase");
            m.put("gdrive", "googledrive");
            m.put("github", "github");
            m.put("gitlab", "gitlab");
            m.put("gmail", "gmail");
            m.put("google", "google");
            m.put("googlechrome", "googlechrome");
            m.put("googledrive", "googledrive");
            m.put("googlemaps", "googlemaps");
            m.put("googlemeet", "googlemeet");
            m.put("hbo", "hbomax");
            m.put("hbomax", "hbomax");
            m.put("hp", "hp");
            m.put("huawei", "huawei");
            m.put("hubspot", "hubspot");
            m.put("icloud", "icloud");
            m.put("ifood", "ifood");
            m.put("insta", "instagram");
            m.put("instagram", "instagram");
            m.put("intel", "intel");
            m.put("intercom", "intercom");
            m.put("itunes", "itunes");
            m.put("jira", "jira");
            m.put("khan", "khanacademy");
            m.put("khanacademy", "khanacademy");
            m.put("kubernetes", "kubernetes");
            m.put("lastpass", "lastpass");
            m.put("lenovo", "lenovo");
            m.put("lg", "lg");
            m.put("mailchimp", "mailchimp");
            m.put("maps", "googlemaps");
            m.put("mastercard", "mastercard");
            m.put("max", "hbomax");
            m.put("medium", "medium");
            m.put("meet", "googlemeet");
            m.put("mercadolivre", "mercadopago");
            m.put("mercadolivrepagamentos", "mercadopago");
            m.put("mercadopago", "mercadopago");
            m.put("messenger", "messenger");
            m.put("mongodb", "mongodb");
            m.put("mysql", "mysql");
            m.put("netflix", "netflix");
            m.put("netlify", "netlify");
            m.put("nokia", "nokia");
            m.put("nordvpn", "nordvpn");
            m.put("notion", "notion");
            m.put("nubank", "nubank");
            m.put("nvidia", "nvidia");
            m.put("okcupid", "okcupid");
            m.put("oneplus", "oneplus");
            m.put("originea", "ea");
            m.put("pagseguro", "pagseguro");
            m.put("paypal", "paypal");
            m.put("picpay", "picpay");
            m.put("pinterest", "pinterest");
            m.put("playstation", "playstation");
            m.put("plex", "plex");
            m.put("postgresql", "postgresql");
            m.put("proton", "protonmail");
            m.put("protondrive", "protondrive");
            m.put("protonmail", "protonmail");
            m.put("protonvpn", "protonvpn");
            m.put("ps", "playstation");
            m.put("psn", "playstation");
            m.put("quora", "quora");
            m.put("reddit", "reddit");
            m.put("riotgames", "riotgames");
            m.put("robinhood", "robinhood");
            m.put("roblox", "roblox");
            m.put("samsung", "samsung");
            m.put("shopify", "shopify");
            m.put("signal", "signal");
            m.put("snapchat", "snapchat");
            m.put("sony", "sony");
            m.put("soundcloud", "soundcloud");
            m.put("spotify", "spotify");
            m.put("squarespace", "squarespace");
            m.put("steam", "steam");
            m.put("stripe", "stripe");
            m.put("telegram", "telegram");
            m.put("tiktok", "tiktok");
            m.put("tinder", "tinder");
            m.put("todoist", "todoist");
            m.put("trello", "trello");
            m.put("tripadvisor", "tripadvisor");
            m.put("twitch", "twitch");
            m.put("uber", "uber");
            m.put("ubereats", "ubereats");
            m.put("ubisoft", "ubisoft");
            m.put("udemy", "udemy");
            m.put("vercel", "vercel");
            m.put("vimeo", "vimeo");
            m.put("visa", "visa");
            m.put("whats", "whatsapp");
            m.put("whatsapp", "whatsapp");
            m.put("wise", "wise");
            m.put("wix", "wix");
            m.put("wordpress", "wordpress");
            m.put("wpp", "whatsapp");
            m.put("x", "x");
            m.put("xiaomi", "xiaomi");
            m.put("youtube", "youtube");
            m.put("zap", "whatsapp");
            m.put("zendesk", "zendesk");
            m.put("zoom", "zoom");
        return m;
    }
}
