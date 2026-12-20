package com.revolkov.vault.bridge;

import com.revolkov.vault.model.Json;
import com.revolkov.vault.service.BrowserPairing;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.interfaces.ECPublicKey;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * O pareamento e a sessão cifrada de ponta a ponta, com uma "extensão" em
 * Java que segue o mesmo protocolo da extensão de verdade (crypto.js).
 */
class BridgePairingTest {

    static final String CHROME_ID = BridgeServerTest.CHROME_ID;
    static final String FIREFOX_ID = BridgeServerTest.FIREFOX_ID;

    @TempDir
    Path tempDir;

    final AtomicBoolean unlocked = new AtomicBoolean(true);
    final List<BrowserPairing> saved = new CopyOnWriteArrayList<>();
    final AtomicReference<String> shownSas = new AtomicReference<>();
    /** O que a "pessoa" responde na janela do app: true, false, ou null = não responde. */
    volatile Boolean answer = true;
    volatile CompletableFuture<Boolean> lastDecision;
    final List<String> saveCalls = new CopyOnWriteArrayList<>();
    BridgeServer server;

    @BeforeEach
    void start() throws IOException {
        server = BridgeServer.start(tempDir.resolve("bridge.json"), new BridgeServer.AppState() {
            @Override public boolean vaultUnlocked() {
                return unlocked.get();
            }
            @Override public String appVersion() {
                return "t";
            }
            @Override public List<BrowserPairing> pairings() {
                return unlocked.get() ? List.copyOf(saved) : List.of();
            }
            @Override public CompletableFuture<Boolean> approvePairing(BrowserPairing pairing, String sas) {
                shownSas.set(sas);
                CompletableFuture<Boolean> f = new CompletableFuture<>();
                lastDecision = f;
                if (answer != null) {
                    if (answer) {
                        saved.add(pairing);
                    }
                    f.complete(answer);
                }
                return f;
            }
            @Override public List<BridgeServer.LoginSummary> findLogins(String pageUrl) {
                return LOGINS.stream().filter(l -> com.revolkov.vault.service.SiteMatcher.matches(l[3], pageUrl))
                        .map(l -> new BridgeServer.LoginSummary(l[0], l[1], l[2])).toList();
            }
            @Override public java.util.Optional<BridgeServer.LoginSecret> loginForFill(String id, String pageUrl) {
                return LOGINS.stream().filter(l -> l[0].equals(id) && com.revolkov.vault.service.SiteMatcher.matches(l[3], pageUrl))
                        .findFirst().map(l -> new BridgeServer.LoginSecret(l[2], l[4]));
            }
            @Override public String saveLogin(String pageUrl, String account, String password, boolean commit) {
                saveCalls.add(pageUrl + "|" + account + "|" + password + "|" + commit);
                return commit ? "added" : "new";
            }
        }, Throwable::printStackTrace, 2000, 600);
    }

    @AfterEach
    void stop() {
        server.close();
    }

    /** A extensão de mentira: conexão já apresentada, com as contas do lado da extensão. */
    final class Ext implements AutoCloseable {
        final SocketChannel ch;
        final InputStream in;
        final OutputStream out;
        long nextId = 1;
        byte[] pairingKey;
        String pairingId;
        String sas;
        byte[] kE2A;
        byte[] kA2E;
        long seqOut;
        long seqIn;

        Ext(String browser, String caller) throws IOException {
            ch = SocketChannel.open(new InetSocketAddress(InetAddress.getLoopbackAddress(), server.port()));
            in = Channels.newInputStream(ch);
            out = Channels.newOutputStream(ch);
            String token = ConnectionFile.read(tempDir.resolve("bridge.json")).orElseThrow().token();
            send("{\"v\":1,\"type\":\"relay-hello\",\"browser\":\"" + browser + "\",\"caller\":\"" + caller + "\",\"token\":\"" + token + "\"}");
            assertEquals("relay-welcome", receive().get("type"));
        }

        void send(String json) throws IOException {
            NativeFrames.write(out, json, BridgeConfig.MAX_MESSAGE_BYTES);
        }

        Map<String, Object> receive() throws IOException {
            String s = NativeFrames.read(in, BridgeConfig.MAX_MESSAGE_BYTES);
            return s == null ? null : Json.parseObject(s);
        }

        Map<String, Object> ask(String fields) throws IOException {
            send("{\"v\":1,\"id\":" + (nextId++) + "," + fields + "}");
            return receive();
        }

        /** O pareamento inteiro do lado da extensão. Devolve a última resposta do app. */
        Map<String, Object> pair() throws IOException {
            KeyPair mine = BridgeCrypto.newKeyPair();
            byte[] pubE = BridgeCrypto.rawPublic((ECPublicKey) mine.getPublic());
            byte[] nE = BridgeCrypto.random(16);
            Map<String, Object> offer = ask("\"type\":\"pair-start\",\"label\":\"Teste\",\"commit\":\""
                    + BridgeCrypto.b64(BridgeCrypto.commitment(pubE, nE)) + "\"");
            if (!"pair-offer".equals(offer.get("type"))) {
                return offer;
            }
            byte[] pubA = BridgeCrypto.unb64(offer.get("pub"), 65);
            byte[] nA = BridgeCrypto.unb64(offer.get("nonce"), 16);
            byte[] z = BridgeCrypto.ecdh(mine, BridgeCrypto.publicFromRaw(pubA));
            sas = BridgeCrypto.sas(z, pubE, pubA, nE, nA);
            byte[] key = BridgeCrypto.pairingKey(z, pubE, pubA, nE, nA);
            Map<String, Object> done = ask("\"type\":\"pair-reveal\",\"pub\":\"" + BridgeCrypto.b64(pubE)
                    + "\",\"nonce\":\"" + BridgeCrypto.b64(nE) + "\"");
            if ("pair-done".equals(done.get("type"))) {
                pairingId = (String) done.get("pairingId");
                assertArrayEquals(BridgeCrypto.pairedProof(key, pairingId), BridgeCrypto.unb64(done.get("proof"), 32));
                pairingKey = key;
            }
            return done;
        }

        Map<String, Object> session() throws IOException {
            byte[] nE = BridgeCrypto.random(16);
            Map<String, Object> r = ask("\"type\":\"session-start\",\"pairingId\":\"" + pairingId + "\",\"nonce\":\"" + BridgeCrypto.b64(nE) + "\"");
            if ("session-accept".equals(r.get("type"))) {
                byte[] nA = BridgeCrypto.unb64(r.get("nonce"), 16);
                assertArrayEquals(BridgeCrypto.acceptProof(pairingKey, pairingId, nE, nA), BridgeCrypto.unb64(r.get("proof"), 32));
                byte[][] k = BridgeCrypto.sessionKeys(pairingKey, pairingId, nE, nA);
                kE2A = k[0];
                kA2E = k[1];
                seqOut = 0;
                seqIn = 0;
            }
            return r;
        }

        String sealedFields(String innerJson, long seq) {
            byte[] ct = BridgeCrypto.seal(kE2A, BridgeCrypto.DIR_EXTENSION_TO_APP, seq, innerJson.getBytes(StandardCharsets.UTF_8));
            return "\"type\":\"sealed\",\"seq\":" + seq + ",\"ct\":\"" + BridgeCrypto.b64(ct) + "\"";
        }

        Map<String, Object> sealed(String innerJson) throws IOException {
            Map<String, Object> r = ask(sealedFields(innerJson, ++seqOut));
            if (r == null || !"sealed".equals(r.get("type"))) {
                return r;
            }
            long seq = (Long) r.get("seq");
            assertEquals(seqIn + 1, seq);
            seqIn = seq;
            byte[] plain = BridgeCrypto.open(kA2E, BridgeCrypto.DIR_APP_TO_EXTENSION, seq, BridgeCrypto.unb64(r.get("ct"), -1));
            return Json.parseObject(new String(plain, StandardCharsets.UTF_8));
        }

        /** A conexão foi derrubada pelo app (fim limpo ou reset). */
        boolean closedByApp() {
            try {
                return receive() == null;
            } catch (IOException e) {
                return true;
            }
        }

        @Override
        public void close() throws IOException {
            ch.close();
        }
    }

    @Test
    void pareiaComOMesmoCodigoNosDoisLadosEConversaCifrado() throws Exception {
        try (Ext ext = new Ext("firefox", FIREFOX_ID)) {
            assertEquals("pair-done", ext.pair().get("type"));
            assertEquals(ext.sas, shownSas.get()); // o mesmo código na extensão e no app
            assertTrue(ext.sas.matches("\\d{6}"));
            assertEquals(1, saved.size());
            BrowserPairing p = saved.get(0);
            assertEquals("firefox", p.browser());
            assertEquals(FIREFOX_ID, p.extensionId());
            assertArrayEquals(ext.pairingKey, p.key());

            // Nova conexão (como cada abertura da popup): sessão com chaves novas.
        }
        try (Ext ext = new Ext("firefox", FIREFOX_ID)) {
            ext.pairingId = saved.get(0).id();
            ext.pairingKey = saved.get(0).key();
            assertEquals("session-accept", ext.session().get("type"));
            Map<String, Object> st = ext.sealed("{\"type\":\"status\"}");
            assertEquals("unlocked", st.get("state"));
            assertEquals("Teste", st.get("label"));
            assertEquals("unknown-type", ext.sealed("{\"type\":\"get-all-passwords\"}").get("code"));
            assertEquals("unlocked", ext.sealed("{\"type\":\"status\"}").get("state"));
        }
    }

    /** id, nome, conta, site, senha */
    static final List<String[]> LOGINS = List.of(
            new String[]{"id-github", "GitHub", "ana", "github.com", "senha-github"},
            new String[]{"id-google", "Google", "ana@gmail.com", "google.com", "senha-google"},
            new String[]{"id-pages", "Pages", "x", "github.io", "senha-pages"});

    @Test
    void buscaTrazSoNomeEContaDoSiteEPreenchimentoTrazASenhaDeUma() throws Exception {
        try (Ext ext = new Ext("firefox", FIREFOX_ID)) {
            ext.pair();
        }
        try (Ext ext = connectedSession()) {
            Map<String, Object> found = ext.sealed("{\"type\":\"find\",\"url\":\"https://accounts.google.com/signin\"}");
            assertEquals("found", found.get("type"));
            assertEquals("accounts.google.com", found.get("host"));
            String items = String.valueOf(found.get("items")); // lista crua (JSON)
            assertTrue(items.contains("\"id-google\"") && items.contains("ana@gmail.com"), items);
            assertTrue(!items.contains("id-github") && !items.contains("senha"), items); // nenhuma senha na busca

            Map<String, Object> cred = ext.sealed("{\"type\":\"fill\",\"id\":\"id-google\",\"url\":\"https://accounts.google.com/signin\"}");
            assertEquals("credential", cred.get("type"));
            assertEquals("ana@gmail.com", cred.get("account"));
            assertEquals("senha-google", cred.get("password"));

            // Pedir a senha de uma credencial de OUTRO site para esta página: não sai.
            Map<String, Object> other = ext.sealed("{\"type\":\"fill\",\"id\":\"id-github\",\"url\":\"https://accounts.google.com/\"}");
            assertEquals("not-found", other.get("code"));
            // Sufixo público: a credencial de "github.io" não vale para um site qualquer do GitHub Pages.
            assertEquals("not-found", ext.sealed("{\"type\":\"fill\",\"id\":\"id-pages\",\"url\":\"https://golpe.github.io/\"}").get("code"));
            assertEquals("bad-url", ext.sealed("{\"type\":\"find\",\"url\":\"file:///C:/x\"}").get("code"));

            unlocked.set(false);
            assertEquals("locked", ext.sealed("{\"type\":\"find\",\"url\":\"https://github.com\"}").get("code"));
            assertEquals("locked", ext.sealed("{\"type\":\"fill\",\"id\":\"id-github\",\"url\":\"https://github.com\"}").get("code"));
        }
    }

    @Test
    void salvarSoDentroDaSessaoComEnderecoEValoresConferidos() throws Exception {
        try (Ext ext = new Ext("firefox", FIREFOX_ID)) {
            assertEquals("unknown-type", ext.ask("\"type\":\"save\",\"url\":\"https://github.com\",\"password\":\"x\"").get("code"));
            ext.pair();
        }
        assertTrue(saveCalls.isEmpty());
        try (Ext ext = connectedSession()) {
            Map<String, Object> check = ext.sealed("{\"type\":\"save\",\"url\":\"https://github.com/login\",\"account\":\"ana\",\"password\":\"n0va\",\"commit\":false}");
            assertEquals("save-result", check.get("type"));
            assertEquals("new", check.get("result"));
            assertEquals("github.com", check.get("host"));
            assertEquals("added", ext.sealed("{\"type\":\"save\",\"url\":\"https://github.com/login\",\"account\":\"ana\",\"password\":\"n0va\",\"commit\":true}").get("result"));
            assertEquals(List.of("https://github.com/login|ana|n0va|false", "https://github.com/login|ana|n0va|true"), saveCalls);

            assertEquals("bad-url", ext.sealed("{\"type\":\"save\",\"url\":\"file:///x\",\"password\":\"a\"}").get("code"));
            assertEquals("bad-value", ext.sealed("{\"type\":\"save\",\"url\":\"https://github.com\",\"password\":\"\"}").get("code"));
            assertEquals("bad-value", ext.sealed("{\"type\":\"save\",\"url\":\"https://github.com\",\"password\":\"" + "x".repeat(513) + "\"}").get("code"));
            unlocked.set(false);
            assertEquals("locked", ext.sealed("{\"type\":\"save\",\"url\":\"https://github.com\",\"password\":\"a\"}").get("code"));
            assertEquals(2, saveCalls.size());
        }
    }

    @Test
    void buscaEPreenchimentoSoDentroDaSessaoCifrada() throws Exception {
        try (Ext ext = new Ext("firefox", FIREFOX_ID)) {
            Map<String, Object> r = ext.ask("\"type\":\"find\",\"url\":\"https://github.com\"");
            assertEquals("unknown-type", r.get("code")); // em texto puro, nem existe
            r = ext.ask("\"type\":\"fill\",\"url\":\"https://github.com\"");
            assertEquals("unknown-type", r.get("code"));
        }
    }

    @Test
    void recusadoNoAppNaoGravaNada() throws Exception {
        answer = false;
        try (Ext ext = new Ext("chromium", CHROME_ID)) {
            Map<String, Object> r = ext.pair();
            assertEquals("pair-error", r.get("type"));
            assertEquals("refused", r.get("code"));
        }
        assertTrue(saved.isEmpty());
        // Logo depois de uma recusa, outro pedido espera (contra enxurrada de janelas).
        answer = true;
        try (Ext ext = new Ext("chromium", CHROME_ID)) {
            assertEquals("busy", ext.pair().get("code"));
        }
    }

    @Test
    void semRespostaNoTempoEsgotaEFechaAJanela() throws Exception {
        answer = null; // ninguém clica
        try (Ext ext = new Ext("chromium", CHROME_ID)) {
            assertEquals("timeout", ext.pair().get("code"));
        }
        assertTrue(lastDecision.isCancelled()); // o app fecha a janela quando o futuro é cancelado
        assertTrue(saved.isEmpty());
    }

    @Test
    void cofreBloqueadoNaoPareiaNemAbreSessao() throws Exception {
        try (Ext ext = new Ext("firefox", FIREFOX_ID)) {
            ext.pair();
        }
        unlocked.set(false);
        try (Ext ext = new Ext("firefox", FIREFOX_ID)) {
            assertEquals("locked", ext.pair().get("code"));
        }
        try (Ext ext = new Ext("firefox", FIREFOX_ID)) {
            ext.pairingId = saved.get(0).id();
            ext.pairingKey = saved.get(0).key();
            assertEquals("locked", ext.session().get("code"));
        }
    }

    @Test
    void compromissoQueNaoBateEhRecusado() throws Exception {
        try (Ext ext = new Ext("firefox", FIREFOX_ID)) {
            KeyPair a = BridgeCrypto.newKeyPair();
            KeyPair b = BridgeCrypto.newKeyPair(); // promete uma chave e revela outra
            byte[] nE = BridgeCrypto.random(16);
            ext.ask("\"type\":\"pair-start\",\"commit\":\""
                    + BridgeCrypto.b64(BridgeCrypto.commitment(BridgeCrypto.rawPublic((ECPublicKey) a.getPublic()), nE)) + "\"");
            Map<String, Object> r = ext.ask("\"type\":\"pair-reveal\",\"pub\":\""
                    + BridgeCrypto.b64(BridgeCrypto.rawPublic((ECPublicKey) b.getPublic())) + "\",\"nonce\":\"" + BridgeCrypto.b64(nE) + "\"");
            assertEquals("commit-mismatch", r.get("code"));
            assertNull(shownSas.get()); // nem chegou a mostrar janela
        }
        assertTrue(saved.isEmpty());
    }

    @Test
    void pareamentoSoValeParaAMesmaExtensaoEMesmoNavegador() throws Exception {
        try (Ext ext = new Ext("firefox", FIREFOX_ID)) {
            ext.pair();
        }
        BrowserPairing p = saved.get(0);
        try (Ext other = new Ext("chromium", CHROME_ID)) { // ID e chave copiados para o Chrome
            other.pairingId = p.id();
            other.pairingKey = p.key();
            assertEquals("unknown-pairing", other.session().get("code"));
        }
        try (Ext ext = new Ext("firefox", FIREFOX_ID)) {
            ext.pairingId = "id-que-nao-existe-123456";
            ext.pairingKey = p.key();
            assertEquals("unknown-pairing", ext.session().get("code"));
        }
    }

    @Test
    void semAChaveNaoDaParaFalarNaSessao() throws Exception {
        try (Ext ext = new Ext("firefox", FIREFOX_ID)) {
            ext.pair();
        }
        try (Ext ext = new Ext("firefox", FIREFOX_ID)) {
            ext.pairingId = saved.get(0).id();
            ext.pairingKey = BridgeCrypto.random(32); // sabe o ID, não a chave
            Map<String, Object> accept = ext.ask("\"type\":\"session-start\",\"pairingId\":\"" + ext.pairingId
                    + "\",\"nonce\":\"" + BridgeCrypto.b64(BridgeCrypto.random(16)) + "\"");
            assertEquals("session-accept", accept.get("type"));
            // Sem a chave certa, o primeiro selo não abre no app e a conexão cai.
            byte[] wrong = BridgeCrypto.random(32);
            ext.send("{\"v\":1,\"id\":9,\"type\":\"sealed\",\"seq\":1,\"ct\":\""
                    + BridgeCrypto.b64(BridgeCrypto.seal(wrong, BridgeCrypto.DIR_EXTENSION_TO_APP, 1, "{\"type\":\"status\"}".getBytes(StandardCharsets.UTF_8))) + "\"}");
            assertTrue(ext.closedByApp());
        }
    }

    @Test
    void mensagemRepetidaForaDeOrdemOuAdulteradaDerrubaASessao() throws Exception {
        try (Ext ext = new Ext("firefox", FIREFOX_ID)) {
            ext.pair();
        }
        // Repetida (replay)
        try (Ext ext = connectedSession()) {
            String first = ext.sealedFields("{\"type\":\"status\"}", 1);
            ext.send("{\"v\":1,\"id\":50," + first + "}");
            assertEquals("sealed", ext.receive().get("type"));
            ext.send("{\"v\":1,\"id\":51," + first + "}");
            assertTrue(ext.closedByApp());
        }
        // Pulando número
        try (Ext ext = connectedSession()) {
            ext.send("{\"v\":1,\"id\":52," + ext.sealedFields("{\"type\":\"status\"}", 2) + "}");
            assertTrue(ext.closedByApp());
        }
        // Adulterada
        try (Ext ext = connectedSession()) {
            byte[] ct = BridgeCrypto.seal(ext.kE2A, BridgeCrypto.DIR_EXTENSION_TO_APP, 1, "{\"type\":\"status\"}".getBytes(StandardCharsets.UTF_8));
            ct[3] ^= 1;
            ext.send("{\"v\":1,\"id\":53,\"type\":\"sealed\",\"seq\":1,\"ct\":\"" + BridgeCrypto.b64(ct) + "\"}");
            assertTrue(ext.closedByApp());
        }
        // Selo sem sessão
        try (Ext ext = new Ext("firefox", FIREFOX_ID)) {
            ext.send("{\"v\":1,\"id\":54,\"type\":\"sealed\",\"seq\":1,\"ct\":\"AAAA\"}");
            assertTrue(ext.closedByApp());
        }
    }

    @Test
    void bloquearOuRemoverPareamentoDerrubaSessoesAbertas() throws Exception {
        try (Ext ext = new Ext("firefox", FIREFOX_ID)) {
            ext.pair();
        }
        try (Ext ext = connectedSession()) {
            assertEquals("unlocked", ext.sealed("{\"type\":\"status\"}").get("state"));
            server.dropConnections(); // o app chama ao bloquear e ao remover pareamento
            assertTrue(ext.closedByApp());
        }
    }

    @Test
    void doisPareamentosAoMesmoTempoNaoPassam() throws Exception {
        answer = null; // o primeiro fica esperando a pessoa
        try (Ext first = new Ext("firefox", FIREFOX_ID); Ext second = new Ext("chromium", CHROME_ID)) {
            KeyPair k = BridgeCrypto.newKeyPair();
            byte[] nE = BridgeCrypto.random(16);
            byte[] pub = BridgeCrypto.rawPublic((ECPublicKey) k.getPublic());
            assertEquals("pair-offer", first.ask("\"type\":\"pair-start\",\"commit\":\""
                    + BridgeCrypto.b64(BridgeCrypto.commitment(pub, nE)) + "\"").get("type"));
            assertEquals("busy", second.pair().get("code"));
        }
    }

    private Ext connectedSession() throws IOException {
        Ext ext = new Ext("firefox", FIREFOX_ID);
        ext.pairingId = saved.get(0).id();
        ext.pairingKey = saved.get(0).key();
        assertNotNull(ext.session().get("nonce"));
        return ext;
    }
}
