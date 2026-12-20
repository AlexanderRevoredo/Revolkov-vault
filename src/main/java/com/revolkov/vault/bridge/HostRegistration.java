package com.revolkov.vault.bridge;

import com.revolkov.vault.model.Json;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * Registra o host nativo nos navegadores do usuário atual (Windows, HKCU, sem
 * administrador): grava os manifestos em %LOCALAPPDATA%\REVOLKOV VAULT\native-host
 * e aponta para eles as chaves do Chrome (que o Opera e o Opera GX também
 * leem), do Edge e do Firefox.
 *
 * Só no app INSTALADO: o host é o revolkov-bridge.exe que o instalador põe ao
 * lado do REVOLKOV VAULT.exe. Rodando pelo Maven (desenvolvimento), não há
 * esse executável, e o registro é o do script browser-extension\register-native-host.ps1.
 *
 * No Linux, os manifestos vão para as pastas dos navegadores (ver
 * LinuxHostRegistration) e o relé se chama só "revolkov-bridge".
 *
 * Os manifestos só aceitam as extensões de BridgeConfig: o navegador recusa
 * qualquer outra extensão que tente chamar o host.
 */
public final class HostRegistration {

    public static final String RELAY_EXE = "revolkov-bridge.exe";
    public static final String RELAY_LINUX = "revolkov-bridge";

    static final List<String> CHROMIUM_KEYS = List.of(
            "HKCU\\Software\\Google\\Chrome\\NativeMessagingHosts\\" + BridgeConfig.HOST_NAME,
            "HKCU\\Software\\Microsoft\\Edge\\NativeMessagingHosts\\" + BridgeConfig.HOST_NAME);
    static final String FIREFOX_KEY = "HKCU\\Software\\Mozilla\\NativeMessagingHosts\\" + BridgeConfig.HOST_NAME;

    /** Executa um comando (reg.exe); trocado nos testes. Devolve o código de saída. */
    interface Runner {
        int run(List<String> command) throws IOException;
    }

    private final Path manifestDir;
    private final Runner runner;

    HostRegistration(Path manifestDir, Runner runner) {
        this.manifestDir = manifestDir;
        this.runner = runner;
    }

    private static boolean isLinux() {
        return System.getProperty("os.name", "").startsWith("Linux");
    }

    /** Registra o relé para o usuário atual, do jeito deste sistema. */
    public static void registerCurrentUser(Path relay) throws IOException {
        if (isLinux()) {
            LinuxHostRegistration.forCurrentUser().register(relay);
        } else {
            forCurrentUser().register(relay);
        }
    }

    /** Desfaz {@link #registerCurrentUser}. */
    public static void unregisterCurrentUser() throws IOException {
        if (isLinux()) {
            LinuxHostRegistration.forCurrentUser().unregister();
        } else {
            forCurrentUser().unregister();
        }
    }

    /** O registro do Windows de verdade, na pasta de dados do usuário. */
    private static HostRegistration forCurrentUser() {
        String local = System.getenv("LOCALAPPDATA");
        Path base = local != null ? Path.of(local) : Path.of(System.getProperty("user.home"), "AppData", "Local");
        return new HostRegistration(base.resolve("REVOLKOV VAULT").resolve("native-host"), HostRegistration::runReg);
    }

    /**
     * O relé do app instalado (revolkov-bridge.exe; sem ".exe" no Linux): o
     * lançador do jpackage informa onde está o executável do app
     * ("jpackage.app-path"), e o relé fica ao lado. Vazio em outros sistemas
     * ou rodando sem instalador.
     */
    public static Optional<Path> installedRelay() {
        if (!isLinux() && !System.getProperty("os.name", "").startsWith("Windows")) {
            return Optional.empty();
        }
        String appPath = System.getProperty("jpackage.app-path");
        if (appPath == null || appPath.isBlank()) {
            return Optional.empty();
        }
        Path relay = Path.of(appPath).toAbsolutePath().getParent().resolve(isLinux() ? RELAY_LINUX : RELAY_EXE);
        return Files.isRegularFile(relay) ? Optional.of(relay) : Optional.empty();
    }

    Path chromiumManifest() {
        return manifestDir.resolve("chromium.json");
    }

    Path firefoxManifest() {
        return manifestDir.resolve("firefox.json");
    }

    /** Manifesto do Chromium: só as nossas extensões, pela origem "chrome-extension://id/". */
    static String chromiumManifestJson(Path relay) {
        List<Object> origins = new ArrayList<>();
        BridgeConfig.CHROMIUM_EXTENSION_IDS.stream().sorted().forEach(id -> origins.add("chrome-extension://" + id + "/"));
        Map<String, Object> m = base(relay);
        m.put("allowed_origins", origins);
        return Json.object(m);
    }

    /** Manifesto do Firefox: só as nossas extensões, pelo ID. */
    static String firefoxManifestJson(Path relay) {
        List<Object> ids = new ArrayList<>(BridgeConfig.FIREFOX_EXTENSION_IDS.stream().sorted().toList());
        Map<String, Object> m = base(relay);
        m.put("allowed_extensions", ids);
        return Json.object(m);
    }

    private static Map<String, Object> base(Path relay) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", BridgeConfig.HOST_NAME);
        m.put("description", "REVOLKOV VAULT");
        m.put("path", relay.toAbsolutePath().toString());
        m.put("type", "stdio");
        return m;
    }

    /** Grava (ou regrava) manifestos e chaves. Idempotente: pode rodar a cada abertura do app. */
    public void register(Path relay) throws IOException {
        Files.createDirectories(manifestDir);
        Files.writeString(chromiumManifest(), chromiumManifestJson(relay), StandardCharsets.UTF_8);
        Files.writeString(firefoxManifest(), firefoxManifestJson(relay), StandardCharsets.UTF_8);
        for (String key : CHROMIUM_KEYS) {
            setDefault(key, chromiumManifest());
        }
        setDefault(FIREFOX_KEY, firefoxManifest());
    }

    /** Tira as chaves e os manifestos. Chave que já não existe não é erro. */
    public void unregister() throws IOException {
        List<String> keys = new ArrayList<>(CHROMIUM_KEYS);
        keys.add(FIREFOX_KEY);
        for (String key : keys) {
            runner.run(List.of("reg", "delete", key, "/f")); // 1 = não existia: tudo bem
        }
        Files.deleteIfExists(chromiumManifest());
        Files.deleteIfExists(firefoxManifest());
    }

    private void setDefault(String key, Path value) throws IOException {
        int code = runner.run(List.of("reg", "add", key, "/ve", "/t", "REG_SZ", "/d", value.toAbsolutePath().toString(), "/f"));
        if (code != 0) {
            throw new IOException("reg add falhou (" + code + "): " + key);
        }
    }

    private static int runReg(List<String> command) throws IOException {
        Process p = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        try {
            if (!p.waitFor(15, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                throw new IOException("reg.exe não respondeu");
            }
            return p.exitValue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrompido", e);
        }
    }
}
