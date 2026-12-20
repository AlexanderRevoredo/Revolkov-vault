package com.revolkov.vault.bridge;

import com.revolkov.vault.model.Json;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.security.KeyPair;
import java.security.interfaces.ECPublicKey;
import java.util.Arrays;
import java.util.concurrent.CancellationException;
import com.revolkov.vault.service.BrowserPairing;
import com.revolkov.vault.service.SiteMatcher;
import java.util.ArrayList;
import java.util.Optional;

/**
 * Lado do APP da integração com o navegador: escuta em 127.0.0.1 (porta
 * livre qualquer) as conexões do relé que o navegador inicia, e responde aos
 * pedidos. Porta e segredo ficam em bridge.json, legível só pelo dono (ver
 * ConnectionFile).
 *
 * Em texto: "status" (aberto/bloqueado, para a extensão saber o que
 * mostrar) e o pareamento (código de 6 dígitos aprovado NO APP). Dentro da
 * sessão cifrada: estado, busca de credenciais pelo site da aba (só nome e
 * conta) e o preenchimento de UMA credencial escolhida pela pessoa.
 *
 * Regras de cada conexão:
 *  - a primeira mensagem TEM de ser "relay-hello" com o segredo certo e uma
 *    extensão da lista (BridgeConfig); senão o app responde "refused" e fecha;
 *  - quem não se apresenta em HELLO_TIMEOUT_MS é desconectado;
 *  - no máximo MAX_CONNECTIONS ao mesmo tempo;
 *  - mensagem acima do limite ou JSON inválido derruba a conexão.
 *
 * Thread-safe; tudo roda em threads próprias (daemon), nunca na da tela.
 */
public final class BridgeServer implements AutoCloseable {

    static final int MAX_CONNECTIONS = 4;
    static final long HELLO_TIMEOUT_MS = 5_000;

    /** Tempo para a pessoa conferir o código e aprovar o pareamento no app. */
    static final long PAIRING_TIMEOUT_MS = 120_000;
    /** Depois de um pareamento recusado ou esquecido, outro só depois disto (contra enxurrada de janelas). */
    static final long PAIRING_COOLDOWN_MS = 10_000;

    /**
     * O que o servidor precisa do app. Chamado fora da thread da tela. Os
     * métodos de pareamento já vêm negando: quem não os implementa não pareia.
     */
    public interface AppState {
        boolean vaultUnlocked();

        String appVersion();

        /** Extensões pareadas agora; vazio com o cofre bloqueado. */
        default List<BrowserPairing> pairings() {
            return List.of();
        }

        /**
         * Mostra o pedido à pessoa (com o código) e, se ela aprovar, grava o
         * pareamento no cofre. Completa com true só se foi aprovado E gravado.
         * Se o servidor cancelar o futuro (tempo esgotado), o app fecha a janela.
         */
        default CompletableFuture<Boolean> approvePairing(BrowserPairing pairing, String sas) {
            return CompletableFuture.completedFuture(false);
        }

        /**
         * Credenciais que valem para a página (ver SiteMatcher): só nome e
         * conta, nunca senha. Vazio com o cofre bloqueado.
         */
        default List<LoginSummary> findLogins(String pageUrl) {
            return List.of();
        }

        /**
         * Usuário e senha de UMA credencial, só se ela ainda existir e ainda
         * valer para a página (o app confere de novo, não confia na busca).
         */
        default Optional<LoginSecret> loginForFill(String id, String pageUrl) {
            return Optional.empty();
        }

        /**
         * Senha digitada ou gerada numa página (ver CredentialSave). Com
         * {@code commit} false só responde o que aconteceria: "same", "new" ou
         * "update". Com true grava e responde "added", "updated" ou "same".
         * "error" se não deu.
         */
        default String saveLogin(String pageUrl, String account, String password, boolean commit) {
            return "unsupported";
        }
    }

    /** Tamanhos máximos aceitos num pedido de salvar (conta e senha vindas da página). */
    static final int MAX_SAVE_ACCOUNT = 256;
    static final int MAX_SAVE_PASSWORD = 512;

    /** Item da busca: o que a popup mostra para a pessoa escolher. */
    public record LoginSummary(String id, String name, String account) {
    }

    /** O que vai para o preenchimento, uma vez, a pedido da pessoa. */
    public record LoginSecret(String account, String password) {
        @Override
        public String toString() {
            return "LoginSecret[" + account + "]"; // sem a senha
        }
    }

    /** No máximo isto de itens numa busca (a popup não mostra uma lista enorme). */
    static final int MAX_FOUND = 50;

    private final Path connectionFile;
    private final byte[] token;
    private final AppState state;
    private final Consumer<Throwable> errorLog;
    private final long helloTimeoutMs;
    private final ServerSocketChannel server;
    private final Set<SocketChannel> open = ConcurrentHashMap.newKeySet();
    private volatile boolean closed;
    private final AtomicBoolean pairingBusy = new AtomicBoolean();
    private volatile long pairingCooldownUntil;
    private final long pairingTimeoutMs;

    private BridgeServer(Path connectionFile, byte[] token, AppState state, Consumer<Throwable> errorLog,
                         ServerSocketChannel server, long helloTimeoutMs, long pairingTimeoutMs) {
        this.pairingTimeoutMs = pairingTimeoutMs;
        this.connectionFile = connectionFile;
        this.token = token;
        this.state = state;
        this.errorLog = errorLog;
        this.server = server;
        this.helloTimeoutMs = helloTimeoutMs;
    }

    /** Abre a porta local, grava bridge.json (segredo novo) e começa a aceitar conexões. */
    public static BridgeServer start(Path connectionFile, AppState state, Consumer<Throwable> errorLog) throws IOException {
        return start(connectionFile, state, errorLog, HELLO_TIMEOUT_MS, PAIRING_TIMEOUT_MS);
    }

    static BridgeServer start(Path connectionFile, AppState state, Consumer<Throwable> errorLog, long helloTimeoutMs)
            throws IOException {
        return start(connectionFile, state, errorLog, helloTimeoutMs, PAIRING_TIMEOUT_MS);
    }

    static BridgeServer start(Path connectionFile, AppState state, Consumer<Throwable> errorLog, long helloTimeoutMs,
                              long pairingTimeoutMs) throws IOException {
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        String tokenText = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        ServerSocketChannel server = ServerSocketChannel.open();
        try {
            // Só a interface de loopback: nada de fora do computador alcança.
            server.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), MAX_CONNECTIONS);
            int port = ((InetSocketAddress) server.getLocalAddress()).getPort();
            ConnectionFile.write(connectionFile, port, tokenText);
        } catch (IOException | RuntimeException e) {
            server.close();
            throw e;
        }
        BridgeServer s = new BridgeServer(connectionFile, tokenText.getBytes(StandardCharsets.UTF_8),
                state, errorLog, server, helloTimeoutMs, pairingTimeoutMs);
        Thread accept = new Thread(s::acceptLoop, "bridge-accept");
        accept.setDaemon(true);
        accept.start();
        return s;
    }

    public int port() throws IOException {
        return ((InetSocketAddress) server.getLocalAddress()).getPort();
    }

    private void acceptLoop() {
        while (!closed) {
            SocketChannel ch;
            try {
                ch = server.accept();
            } catch (IOException e) {
                if (!closed) {
                    errorLog.accept(e);
                }
                return;
            }
            if (open.size() >= MAX_CONNECTIONS) {
                closeQuietly(ch);
                continue;
            }
            open.add(ch);
            Thread t = new Thread(() -> serve(ch), "bridge-conn");
            t.setDaemon(true);
            t.start();
        }
    }

    private void serve(SocketChannel ch) {
        java.util.concurrent.atomic.AtomicBoolean welcomed = new java.util.concurrent.atomic.AtomicBoolean();
        Thread watchdog = Thread.ofVirtual().start(() -> {
            try {
                Thread.sleep(helloTimeoutMs);
            } catch (InterruptedException e) {
                return;
            }
            if (!welcomed.get()) {
                closeQuietly(ch); // não se apresentou a tempo
            }
        });
        try (InputStream in = Channels.newInputStream(ch); OutputStream out = Channels.newOutputStream(ch)) {
            String first = NativeFrames.read(in, BridgeConfig.MAX_MESSAGE_BYTES);
            if (first == null) {
                return;
            }
            Map<String, Object> hello = Json.parseObject(first);
            BridgeConfig.Caller caller = new BridgeConfig.Caller(
                    String.valueOf(hello.get("browser")), String.valueOf(hello.get("caller")));
            byte[] offered = String.valueOf(hello.get("token")).getBytes(StandardCharsets.UTF_8);
            // Comparação em tempo constante: não dá para descobrir o segredo
            // letra por letra medindo quanto a recusa demora.
            boolean tokenOk = MessageDigest.isEqual(offered, token);
            if (!"relay-hello".equals(hello.get("type")) || !tokenOk || !caller.allowed()) {
                send(out, reply(null, "refused"));
                return;
            }
            welcomed.set(true);
            watchdog.interrupt();
            send(out, reply(null, "relay-welcome"));
            Conversation conv = new Conversation(caller);
            while (!closed) {
                String msg = NativeFrames.read(in, BridgeConfig.MAX_MESSAGE_BYTES);
                if (msg == null) {
                    return;
                }
                send(out, conv.handle(Json.parseObject(msg)));
            }
        } catch (IOException | IllegalArgumentException e) {
            // protocolo quebrado ou o relé foi embora: só fecha esta conexão
        } finally {
            watchdog.interrupt();
            open.remove(ch);
            closeQuietly(ch);
        }
    }

    /**
     * O estado de UMA conexão (um relé = uma extensão aberta). Mensagens em
     * texto: "status", "pair-start", "pair-reveal", "session-start". Depois
     * da sessão aberta, os pedidos vêm em "sealed" (cifrados, numerados).
     * Qualquer desvio do protocolo vira IllegalArgumentException, e a
     * conexão cai — melhor recomeçar do zero que tentar adivinhar.
     */
    final class Conversation {
        private final BridgeConfig.Caller caller;
        // pareamento em andamento nesta conexão
        private byte[] commit;
        private String label;
        private KeyPair appKeys;
        private byte[] appNonce;
        // sessão aberta
        private byte[] keyIn;   // extensão → app
        private byte[] keyOut;  // app → extensão
        private long seqIn;
        private long seqOut;
        private String sessionLabel;

        Conversation(BridgeConfig.Caller caller) {
            this.caller = caller;
        }

        Map<String, Object> handle(Map<String, Object> request) {
            Object id = request.get("id");
            Object type = request.get("type");
            if ("status".equals(type)) {
                Map<String, Object> r = reply(id, "status");
                r.put("state", state.vaultUnlocked() ? "unlocked" : "locked");
                r.put("app", state.appVersion());
                return r;
            }
            if ("pair-start".equals(type)) {
                return pairStart(id, request);
            }
            if ("pair-reveal".equals(type)) {
                return pairReveal(id, request);
            }
            if ("session-start".equals(type)) {
                return sessionStart(id, request);
            }
            if ("sealed".equals(type)) {
                return sealed(id, request);
            }
            return error(id, "error", "unknown-type");
        }

        private Map<String, Object> error(Object id, String type, String code) {
            Map<String, Object> r = reply(id, type);
            r.put("code", code);
            return r;
        }

        // --- pareamento ---

        private Map<String, Object> pairStart(Object id, Map<String, Object> request) {
            if (appKeys != null || keyIn != null) {
                throw new IllegalArgumentException("pair-start fora de hora");
            }
            byte[] c = BridgeCrypto.unb64(request.get("commit"), 32);
            String name = request.get("label") instanceof String l ? l : "";
            if (!state.vaultUnlocked()) {
                return error(id, "pair-error", "locked");
            }
            if (state.pairings().size() >= BrowserPairing.MAX_PAIRINGS) {
                return error(id, "pair-error", "too-many");
            }
            if (System.currentTimeMillis() < pairingCooldownUntil || !pairingBusy.compareAndSet(false, true)) {
                return error(id, "pair-error", "busy");
            }
            commit = c;
            label = BrowserPairing.cleanLabel(name);
            appKeys = BridgeCrypto.newKeyPair();
            appNonce = BridgeCrypto.random(BridgeCrypto.NONCE_BYTES);
            Map<String, Object> r = reply(id, "pair-offer");
            r.put("pub", BridgeCrypto.b64(BridgeCrypto.rawPublic((ECPublicKey) appKeys.getPublic())));
            r.put("nonce", BridgeCrypto.b64(appNonce));
            return r;
        }

        private Map<String, Object> pairReveal(Object id, Map<String, Object> request) {
            if (appKeys == null) {
                throw new IllegalArgumentException("pair-reveal sem pair-start");
            }
            try {
                byte[] pubE = BridgeCrypto.unb64(request.get("pub"), 65);
                byte[] nE = BridgeCrypto.unb64(request.get("nonce"), BridgeCrypto.NONCE_BYTES);
                if (!MessageDigest.isEqual(commit, BridgeCrypto.commitment(pubE, nE))) {
                    return error(id, "pair-error", "commit-mismatch");
                }
                byte[] pubA = BridgeCrypto.rawPublic((ECPublicKey) appKeys.getPublic());
                byte[] z = BridgeCrypto.ecdh(appKeys, BridgeCrypto.publicFromRaw(pubE));
                byte[] key = BridgeCrypto.pairingKey(z, pubE, pubA, nE, appNonce);
                String sas = BridgeCrypto.sas(z, pubE, pubA, nE, appNonce);
                Arrays.fill(z, (byte) 0);
                String pairingId = BridgeCrypto.b64(BridgeCrypto.random(18));
                BrowserPairing pairing = new BrowserPairing(pairingId, caller.browser(), caller.id(), label,
                        System.currentTimeMillis(), key);
                CompletableFuture<Boolean> decision = state.approvePairing(pairing, sas);
                boolean approved;
                try {
                    approved = Boolean.TRUE.equals(decision.get(pairingTimeoutMs, TimeUnit.MILLISECONDS));
                } catch (TimeoutException e) {
                    decision.cancel(true);
                    pairingCooldownUntil = System.currentTimeMillis() + PAIRING_COOLDOWN_MS;
                    return error(id, "pair-error", "timeout");
                } catch (InterruptedException | ExecutionException | CancellationException e) {
                    decision.cancel(true);
                    approved = false;
                }
                if (!approved) {
                    pairingCooldownUntil = System.currentTimeMillis() + PAIRING_COOLDOWN_MS;
                    return error(id, "pair-error", "refused");
                }
                Map<String, Object> r = reply(id, "pair-done");
                r.put("pairingId", pairingId);
                r.put("proof", BridgeCrypto.b64(BridgeCrypto.pairedProof(key, pairingId)));
                Arrays.fill(key, (byte) 0);
                return r;
            } finally {
                appKeys = null;
                commit = null;
                pairingBusy.set(false);
            }
        }

        // --- sessão ---

        private Map<String, Object> sessionStart(Object id, Map<String, Object> request) {
            if (keyIn != null || appKeys != null) {
                throw new IllegalArgumentException("session-start fora de hora");
            }
            String pairingId = request.get("pairingId") instanceof String s ? s : "";
            byte[] nE = BridgeCrypto.unb64(request.get("nonce"), BridgeCrypto.NONCE_BYTES);
            if (!state.vaultUnlocked()) {
                return error(id, "session-error", "locked");
            }
            // Só vale para a MESMA extensão do mesmo navegador que pareou.
            BrowserPairing pairing = state.pairings().stream()
                    .filter(p -> p.id().equals(pairingId) && p.browser().equals(caller.browser())
                            && p.extensionId().equals(caller.id()))
                    .findFirst().orElse(null);
            if (pairing == null) {
                return error(id, "session-error", "unknown-pairing");
            }
            byte[] key = pairing.key();
            byte[] nA = BridgeCrypto.random(BridgeCrypto.NONCE_BYTES);
            byte[][] keys = BridgeCrypto.sessionKeys(key, pairingId, nE, nA);
            Map<String, Object> r = reply(id, "session-accept");
            r.put("nonce", BridgeCrypto.b64(nA));
            r.put("proof", BridgeCrypto.b64(BridgeCrypto.acceptProof(key, pairingId, nE, nA)));
            Arrays.fill(key, (byte) 0);
            keyIn = keys[0];
            keyOut = keys[1];
            seqIn = 0;
            seqOut = 0;
            sessionLabel = pairing.label();
            return r;
        }

        private Map<String, Object> sealed(Object id, Map<String, Object> request) {
            if (keyIn == null) {
                throw new IllegalArgumentException("selo sem sessão");
            }
            // A sequência é obrigatória e estrita: mensagem repetida, pulada ou
            // fora de ordem não abre (o número entra no IV e no AAD do selo).
            if (!(request.get("seq") instanceof Long seq) || seq != seqIn + 1) {
                throw new IllegalArgumentException("sequência inválida");
            }
            byte[] plain = BridgeCrypto.open(keyIn, BridgeCrypto.DIR_EXTENSION_TO_APP, seq,
                    BridgeCrypto.unb64(request.get("ct"), -1));
            seqIn = seq;
            Map<String, Object> answer = sealedAnswer(Json.parseObject(new String(plain, StandardCharsets.UTF_8)));
            seqOut++;
            Map<String, Object> r = reply(id, "sealed");
            r.put("seq", seqOut);
            r.put("ct", BridgeCrypto.b64(BridgeCrypto.seal(keyOut, BridgeCrypto.DIR_APP_TO_EXTENSION, seqOut,
                    Json.object(answer).getBytes(StandardCharsets.UTF_8))));
            return r;
        }

        /** Pedidos dentro da sessão cifrada: estado, busca por site e preenchimento. */
        private Map<String, Object> sealedAnswer(Map<String, Object> inner) {
            Map<String, Object> a = new LinkedHashMap<>();
            Object type = inner.get("type");
            if ("status".equals(type)) {
                a.put("type", "status");
                a.put("state", state.vaultUnlocked() ? "unlocked" : "locked");
                a.put("app", state.appVersion());
                a.put("label", sessionLabel);
                return a;
            }
            if (("find".equals(type) || "fill".equals(type) || "save".equals(type)) && !state.vaultUnlocked()) {
                a.put("type", "error");
                a.put("code", "locked");
                return a;
            }
            if ("find".equals(type)) {
                String url = inner.get("url") instanceof String u ? u : "";
                Optional<String> host = SiteMatcher.pageHost(url);
                if (host.isEmpty()) {
                    a.put("type", "error");
                    a.put("code", "bad-url");
                    return a;
                }
                List<Map<String, Object>> items = new ArrayList<>();
                for (LoginSummary l : state.findLogins(url)) {
                    if (items.size() >= MAX_FOUND) {
                        break;
                    }
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("id", l.id());
                    item.put("name", l.name());
                    item.put("account", l.account());
                    items.add(item);
                }
                a.put("type", "found");
                a.put("host", host.get());
                a.put("items", items);
                return a;
            }
            if ("fill".equals(type)) {
                String id = inner.get("id") instanceof String i ? i : "";
                String url = inner.get("url") instanceof String u ? u : "";
                Optional<LoginSecret> secret = state.loginForFill(id, url);
                if (secret.isEmpty()) {
                    a.put("type", "error");
                    a.put("code", "not-found");
                    return a;
                }
                a.put("type", "credential");
                a.put("account", secret.get().account());
                a.put("password", secret.get().password());
                return a;
            }
            if ("save".equals(type)) {
                String url = inner.get("url") instanceof String u ? u : "";
                String account = inner.get("account") instanceof String s ? s : "";
                String password = inner.get("password") instanceof String s ? s : "";
                boolean commit = Boolean.TRUE.equals(inner.get("commit"));
                if (SiteMatcher.pageHost(url).isEmpty()) {
                    a.put("type", "error");
                    a.put("code", "bad-url");
                    return a;
                }
                if (password.isEmpty() || password.length() > MAX_SAVE_PASSWORD || account.length() > MAX_SAVE_ACCOUNT) {
                    a.put("type", "error");
                    a.put("code", "bad-value");
                    return a;
                }
                a.put("type", "save-result");
                a.put("result", state.saveLogin(url, account, password, commit));
                a.put("host", SiteMatcher.pageHost(url).get());
                return a;
            }
            a.put("type", "error");
            a.put("code", "unknown-type");
            return a;
        }
    }

    private static Map<String, Object> reply(Object id, String type) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("v", (long) BridgeConfig.PROTOCOL_VERSION);
        if (id instanceof Long n) {
            r.put("id", n);
        }
        r.put("type", type);
        return r;
    }

    private static void send(OutputStream out, Map<String, Object> message) throws IOException {
        NativeFrames.write(out, Json.object(message), BridgeConfig.MAX_MESSAGE_BYTES);
    }

    private static void closeQuietly(SocketChannel ch) {
        try {
            ch.close();
        } catch (IOException ignored) {
            // já fechado
        }
    }

    /**
     * Derruba todas as conexões (as extensões reconectam sozinhas). O app chama
     * ao bloquear o cofre e ao remover um pareamento: nenhuma sessão aberta
     * sobrevive a isso, e as chaves dela somem junto com a conexão.
     */
    public void dropConnections() {
        open.forEach(BridgeServer::closeQuietly);
    }

    /** Para de aceitar, derruba as conexões abertas e apaga bridge.json. */
    @Override
    public void close() {
        closed = true;
        try {
            server.close();
        } catch (IOException ignored) {
            // segue para as conexões
        }
        open.forEach(BridgeServer::closeQuietly);
        open.clear();
        try {
            Files.deleteIfExists(connectionFile);
        } catch (IOException e) {
            errorLog.accept(e);
        }
    }
}
