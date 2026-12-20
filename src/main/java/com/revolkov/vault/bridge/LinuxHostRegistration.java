package com.revolkov.vault.bridge;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * O registro do host nativo no Linux: sem registro do Windows, cada navegador
 * lê o manifesto "com.revolkov.vault.json" de uma pasta própria do usuário.
 *
 * Navegadores da família Chromium só são registrados se a pasta de
 * configuração deles já existe (o app registra de novo a cada abertura, então
 * um navegador instalado depois entra na próxima). O Firefox é sempre
 * registrado: o do Ubuntu (snap) guarda o perfil em outro lugar, mas o
 * sistema procura o manifesto em ~/.mozilla do mesmo jeito.
 */
final class LinuxHostRegistration {

    static final String MANIFEST = BridgeConfig.HOST_NAME + ".json";

    /** Pastas de configuração, relativas a ~/.config. */
    static final List<String> CHROMIUM_CONFIG_DIRS = List.of(
            "google-chrome", "chromium", "microsoft-edge", "BraveSoftware/Brave-Browser");

    private final Path home;
    private final Path config;

    LinuxHostRegistration(Path home, Path config) {
        this.home = home;
        this.config = config;
    }

    static LinuxHostRegistration forCurrentUser() {
        Path home = Path.of(System.getProperty("user.home"));
        String xdg = System.getenv("XDG_CONFIG_HOME");
        // A especificação XDG manda ignorar caminho relativo.
        Path config = xdg != null && xdg.startsWith("/") ? Path.of(xdg) : home.resolve(".config");
        return new LinuxHostRegistration(home, config);
    }

    Path chromiumManifest(String browserDir) {
        return config.resolve(browserDir).resolve("NativeMessagingHosts").resolve(MANIFEST);
    }

    Path firefoxManifest() {
        return home.resolve(".mozilla").resolve("native-messaging-hosts").resolve(MANIFEST);
    }

    void register(Path relay) throws IOException {
        for (String dir : CHROMIUM_CONFIG_DIRS) {
            if (Files.isDirectory(config.resolve(dir))) {
                write(chromiumManifest(dir), HostRegistration.chromiumManifestJson(relay));
            }
        }
        write(firefoxManifest(), HostRegistration.firefoxManifestJson(relay));
    }

    void unregister() throws IOException {
        for (String dir : CHROMIUM_CONFIG_DIRS) {
            Files.deleteIfExists(chromiumManifest(dir));
        }
        Files.deleteIfExists(firefoxManifest());
    }

    private static void write(Path file, String json) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, json, StandardCharsets.UTF_8);
    }
}
