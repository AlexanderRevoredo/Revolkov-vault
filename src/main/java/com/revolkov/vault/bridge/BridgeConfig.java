package com.revolkov.vault.bridge;

import java.nio.file.Path;
import java.util.Set;

/**
 * Constantes da integração com o navegador. Os IDs de extensão aqui precisam
 * bater com browser-extension/extension-ids.json (de onde o script de
 * registro monta os manifestos do host nativo) — BridgeConfigTest confere.
 */
public final class BridgeConfig {

    private BridgeConfig() {
    }

    /** Nome do host nativo, o mesmo nos manifestos e no registro do Windows. */
    public static final String HOST_NAME = "com.revolkov.vault";

    /** Versão do protocolo das mensagens (campo "v"). */
    public static final int PROTOCOL_VERSION = 1;

    /** Teto de cada mensagem, nos dois sentidos. */
    public static final int MAX_MESSAGE_BYTES = 64 * 1024;

    /**
     * Extensões Chromium (Chrome, Edge, Opera GX) aceitas, como o navegador
     * passa ao relé: "chrome-extension://<id>/". Hoje só o ID de
     * desenvolvimento, fixado pelo campo "key" do manifesto; as lojas vão
     * acrescentar os delas.
     */
    public static final Set<String> CHROMIUM_EXTENSION_IDS = Set.of("nkocffcbolcbcnchedccnkgmgogcalij");

    /** Extensões Firefox aceitas (ID definido no próprio manifesto). */
    public static final Set<String> FIREFOX_EXTENSION_IDS = Set.of("revolkov-vault@revolkov.app");

    /** Porta + segredo da integração (ver ConnectionFile), na pasta do cofre. */
    public static Path connectionFile(Path vaultDirectory) {
        return vaultDirectory.resolve("bridge.json");
    }

    /** Quem está do outro lado, segundo os argumentos que o navegador passa ao relé. */
    public record Caller(String browser, String id) {
        public boolean allowed() {
            return switch (browser) {
                case "chromium" -> CHROMIUM_EXTENSION_IDS.contains(id);
                case "firefox" -> FIREFOX_EXTENSION_IDS.contains(id);
                default -> false;
            };
        }
    }

    /**
     * Interpreta os argumentos do relé. O Chromium passa a origem da
     * extensão ("chrome-extension://<id>/") e, no Windows, "--parent-window=N".
     * O Firefox passa o caminho do manifesto do host e o ID da extensão.
     */
    public static Caller callerFromArgs(String[] args) {
        if (args.length >= 1 && args[0].startsWith("chrome-extension://")) {
            String id = args[0].substring("chrome-extension://".length());
            if (id.endsWith("/")) {
                id = id.substring(0, id.length() - 1);
            }
            return new Caller("chromium", id);
        }
        if (args.length >= 2 && args[0].toLowerCase(java.util.Locale.ROOT).endsWith(".json")) {
            return new Caller("firefox", args[1]);
        }
        return new Caller("unknown", "");
    }
}
