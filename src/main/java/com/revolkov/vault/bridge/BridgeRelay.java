package com.revolkov.vault.bridge;

import com.revolkov.vault.model.Json;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * O "host nativo": programa que o NAVEGADOR inicia quando a extensão chama
 * connectNative("com.revolkov.vault"). Fala com a extensão por stdin/stdout
 * (ver NativeFrames) e repassa cada mensagem ao app aberto, pela porta local
 * e com o segredo que o app deixou em bridge.json (ver ConnectionFile).
 *
 * É burro de propósito: não abre o cofre, não guarda nada, não grava
 * arquivo nem log com conteúdo. Erros técnicos vão para o stderr (o
 * navegador os guarda no log dele) — NUNCA para o stdout, que é o canal.
 *
 * Com o app fechado (ou com a integração desligada nele), responde por conta
 * própria {"type":"status","state":"app-closed"}. Se o app recusar a
 * extensão, responde "refused".
 *
 * Não usa nada do JavaFX nem da criptografia: sobe rápido e com pouca memória.
 */
public final class BridgeRelay {

    private final BridgeConfig.Caller caller;
    private final Path connectionFile;
    private final OutputStream browserOut;
    private final Object writeLock = new Object();
    // Pedidos já repassados ao app e ainda sem resposta: se o app fechar no
    // meio, cada um recebe "app-closed" — a extensão nunca fica esperando à toa.
    private final java.util.Set<Long> inFlight = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private SocketChannel app; // só a thread principal troca
    private OutputStream appOut;

    BridgeRelay(BridgeConfig.Caller caller, Path connectionFile, OutputStream browserOut) {
        this.caller = caller;
        this.connectionFile = connectionFile;
        this.browserOut = browserOut;
    }

    public static void main(String[] args) {
        // O stdout é o canal binário com o navegador: qualquer System.out.println
        // perdido quebraria o protocolo. Ele é guardado e o System.out vira stderr.
        OutputStream channel = new BufferedOutputStream(new FileOutputStream(FileDescriptor.out));
        System.setOut(new PrintStream(new FileOutputStream(FileDescriptor.err), true));
        InputStream in = new BufferedInputStream(new FileInputStream(FileDescriptor.in));
        BridgeConfig.Caller caller = BridgeConfig.callerFromArgs(args);
        int code = new BridgeRelay(caller, BridgeConfig.connectionFile(vaultDirectory()), channel).run(in);
        System.exit(code);
    }

    /**
     * Mesma regra de PasswordStorage.defaultDirectory() (repetida para o relé
     * não carregar a classe do cofre; BridgeRelayTest confere que batem).
     */
    static Path vaultDirectory() {
        String override = System.getProperty("vault.dir");
        if (override != null && !override.isBlank()) {
            return Path.of(override);
        }
        return Path.of(System.getProperty("user.home"), "password-manager");
    }

    /** Laço principal: cada mensagem do navegador vai para o app. 0 = o navegador fechou. */
    int run(InputStream browserIn) {
        try {
            while (true) {
                String msg = NativeFrames.read(browserIn, BridgeConfig.MAX_MESSAGE_BYTES);
                if (msg == null) {
                    return 0; // a extensão desconectou: o navegador fecha o stdin
                }
                Map<String, Object> request = Json.parseObject(msg);
                forward(msg, request.get("id"));
            }
        } catch (IOException | IllegalArgumentException e) {
            System.err.println("revolkov-bridge: " + e.getClass().getSimpleName());
            return 1;
        } finally {
            disconnect();
        }
    }

    private void forward(String msg, Object id) throws IOException {
        String refusal = ensureConnected();
        if (refusal != null) {
            toBrowser(status(id, refusal));
            return;
        }
        if (id instanceof Long n) {
            inFlight.add(n);
        }
        try {
            NativeFrames.write(appOut, msg, BridgeConfig.MAX_MESSAGE_BYTES);
        } catch (NativeFrames.FrameTooLargeException e) {
            throw e;
        } catch (IOException e) {
            disconnect(); // o app fechou entre uma mensagem e outra
            answerPendingAsClosed();
        }
    }

    /** Conecta (se ainda não) e se apresenta. null = pronto; senão, o estado a informar. */
    private String ensureConnected() throws IOException {
        if (app != null && app.isOpen()) {
            return null;
        }
        java.util.Optional<ConnectionFile.Info> info = ConnectionFile.read(connectionFile);
        if (info.isEmpty()) {
            return "app-closed"; // app fechado ou integração desligada
        }
        SocketChannel ch;
        try {
            ch = SocketChannel.open(new InetSocketAddress(InetAddress.getLoopbackAddress(), info.get().port()));
        } catch (IOException e) {
            return "app-closed"; // arquivo sobrou de uma queda
        }
        InputStream in = Channels.newInputStream(ch);
        OutputStream out = Channels.newOutputStream(ch);
        Map<String, Object> hello = new LinkedHashMap<>();
        hello.put("v", (long) BridgeConfig.PROTOCOL_VERSION);
        hello.put("type", "relay-hello");
        hello.put("browser", caller.browser());
        hello.put("caller", caller.id());
        hello.put("token", info.get().token());
        String answer;
        try {
            NativeFrames.write(out, Json.object(hello), BridgeConfig.MAX_MESSAGE_BYTES);
            answer = NativeFrames.read(in, BridgeConfig.MAX_MESSAGE_BYTES);
        } catch (IOException e) {
            ch.close();
            return "app-closed";
        }
        if (answer == null || !"relay-welcome".equals(Json.parseObject(answer).get("type"))) {
            ch.close();
            return "refused";
        }
        app = ch;
        appOut = out;
        Thread pump = new Thread(() -> pumpFromApp(ch, in), "relay-from-app");
        pump.setDaemon(true);
        pump.start();
        return null;
    }

    /** Respostas do app vão direto para o navegador, como chegaram. */
    private void pumpFromApp(SocketChannel ch, InputStream in) {
        try {
            String msg;
            while ((msg = NativeFrames.read(in, BridgeConfig.MAX_MESSAGE_BYTES)) != null) {
                if (Json.parseObject(msg).get("id") instanceof Long n) {
                    inFlight.remove(n);
                }
                toBrowser(msg);
            }
        } catch (IOException | IllegalArgumentException e) {
            // o app fechou (ou mandou lixo); o próximo pedido tenta reconectar
        } finally {
            try {
                ch.close();
            } catch (IOException ignored) {
                // já fechado
            }
            answerPendingAsClosed();
        }
    }

    private void answerPendingAsClosed() {
        for (Long n : List.copyOf(inFlight)) {
            if (inFlight.remove(n)) {
                try {
                    toBrowser(status(n, "app-closed"));
                } catch (IOException e) {
                    return; // o navegador também foi embora
                }
            }
        }
    }

    private void toBrowser(String json) throws IOException {
        synchronized (writeLock) {
            NativeFrames.write(browserOut, json, BridgeConfig.MAX_MESSAGE_BYTES);
        }
    }

    private static String status(Object id, String state) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("v", (long) BridgeConfig.PROTOCOL_VERSION);
        if (id instanceof Long n) {
            r.put("id", n);
        }
        r.put("type", "status");
        r.put("state", state);
        return Json.object(r);
    }

    private void disconnect() {
        if (app != null) {
            try {
                app.close();
            } catch (IOException ignored) {
                // já fechado
            }
            app = null;
            appOut = null;
        }
    }
}
