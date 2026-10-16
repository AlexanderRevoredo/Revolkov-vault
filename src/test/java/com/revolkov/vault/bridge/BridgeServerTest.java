package com.revolkov.vault.bridge;

import com.revolkov.vault.model.Json;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclFileAttributeView;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A porta local do app: quem entra, o que responde, e o que derruba a conexão. */
class BridgeServerTest {

    static final String CHROME_ID = BridgeConfig.CHROMIUM_EXTENSION_IDS.iterator().next();
    static final String FIREFOX_ID = BridgeConfig.FIREFOX_EXTENSION_IDS.iterator().next();

    @TempDir
    Path tempDir;

    final AtomicBoolean unlocked = new AtomicBoolean(true);
    BridgeServer server;
    Path file;

    BridgeServer.AppState state() {
        return new BridgeServer.AppState() {
            @Override public boolean vaultUnlocked() {
                return unlocked.get();
            }
            @Override public String appVersion() {
                return "9.9.9";
            }
        };
    }

    @BeforeEach
    void start() throws IOException {
        file = tempDir.resolve("bridge.json");
        server = BridgeServer.start(file, state(), Throwable::printStackTrace, 400);
    }

    @AfterEach
    void stop() {
        server.close();
    }

    String token() {
        return ConnectionFile.read(file).orElseThrow().token();
    }

    /** Uma conexão "crua", como um relé (ou um intruso) faria. */
    final class Conn implements AutoCloseable {
        final SocketChannel ch;
        final InputStream in;
        final OutputStream out;

        Conn() throws IOException {
            ch = SocketChannel.open(new InetSocketAddress(InetAddress.getLoopbackAddress(), server.port()));
            in = Channels.newInputStream(ch);
            out = Channels.newOutputStream(ch);
        }

        void send(String json) throws IOException {
            NativeFrames.write(out, json, BridgeConfig.MAX_MESSAGE_BYTES);
        }

        Map<String, Object> receive() throws IOException {
            String s = NativeFrames.read(in, BridgeConfig.MAX_MESSAGE_BYTES);
            return s == null ? null : Json.parseObject(s);
        }

        Map<String, Object> hello(String browser, String caller, String token) throws IOException {
            send("{\"v\":1,\"type\":\"relay-hello\",\"browser\":\"" + browser + "\",\"caller\":\"" + caller
                    + "\",\"token\":\"" + token + "\"}");
            return receive();
        }

        Map<String, Object> hello(String browser, String caller) throws IOException {
            return hello(browser, caller, token());
        }

        @Override
        public void close() throws IOException {
            ch.close();
        }
    }

    /** Fechou do lado do app: fim limpo ou "connection reset", conforme o sistema. */
    static void assertClosed(Conn c) {
        try {
            assertNull(c.receive());
        } catch (IOException reset) {
            // também é fechada
        }
    }

    @Test
    void extensaoPermitidaRecebeOEstadoDoCofre() throws Exception {
        try (Conn c = new Conn()) {
            assertEquals("relay-welcome", c.hello("chromium", CHROME_ID).get("type"));
            c.send("{\"v\":1,\"id\":7,\"type\":\"status\"}");
            Map<String, Object> r = c.receive();
            assertEquals(7L, r.get("id"));
            assertEquals("unlocked", r.get("state"));
            assertEquals("9.9.9", r.get("app"));

            unlocked.set(false);
            c.send("{\"v\":1,\"id\":8,\"type\":\"status\"}");
            assertEquals("locked", c.receive().get("state"));

            c.send("{\"v\":1,\"id\":9,\"type\":\"get-password\"}");
            Map<String, Object> err = c.receive();
            assertEquals("error", err.get("type"));
            assertEquals("unknown-type", err.get("code"));
        }
        try (Conn c = new Conn()) {
            assertEquals("relay-welcome", c.hello("firefox", FIREFOX_ID).get("type"));
        }
    }

    @Test
    void semOSegredoCertoNinguemEntraMesmoComOIdCerto() throws Exception {
        String good = token();
        String[] wrong = {"", "x", good.substring(1), good + "a", good.toUpperCase().equals(good) ? good.toLowerCase() : good.toUpperCase()};
        for (String t : wrong) {
            try (Conn c = new Conn()) {
                assertEquals("refused", c.hello("chromium", CHROME_ID, t).get("type"), t);
                assertClosed(c);
            }
        }
        try (Conn c = new Conn()) { // sem o campo "token"
            c.send("{\"v\":1,\"type\":\"relay-hello\",\"browser\":\"chromium\",\"caller\":\"" + CHROME_ID + "\"}");
            assertEquals("refused", c.receive().get("type"));
        }
    }

    @Test
    void extensaoDesconhecidaEhRecusadaMesmoComOSegredo() throws Exception {
        String[][] intrusos = {
                {"chromium", "aaaabbbbccccddddeeeeffffgggghhhh"},
                {"firefox", "outra@extensao"},
                {"chromium", FIREFOX_ID},  // ID certo no navegador errado
                {"firefox", CHROME_ID},
                {"unknown", ""},
        };
        for (String[] who : intrusos) {
            try (Conn c = new Conn()) {
                assertEquals("refused", c.hello(who[0], who[1]).get("type"), who[1]);
                assertClosed(c);
            }
        }
    }

    @Test
    void pedidoSemSeApresentarEhRecusado() throws Exception {
        try (Conn c = new Conn()) {
            c.send("{\"v\":1,\"id\":1,\"type\":\"status\"}");
            assertEquals("refused", c.receive().get("type"));
            assertClosed(c);
        }
    }

    @Test
    void quemNaoSeApresentaATempoEhDesconectado() throws Exception {
        try (Conn c = new Conn()) {
            assertClosed(c); // o watchdog (400 ms no teste) fecha
        }
    }

    @Test
    void mensagemGrandeDemaisOuJsonInvalidoDerrubaAConexao() throws Exception {
        try (Conn c = new Conn()) {
            c.hello("chromium", CHROME_ID);
            c.out.write(new byte[]{0, 0, 2, 0}); // 128 KiB anunciados
            c.out.flush();
            assertClosed(c);
        }
        try (Conn c = new Conn()) {
            c.hello("chromium", CHROME_ID);
            c.send("não é json");
            assertClosed(c);
        }
    }

    @Test
    void limiteDeConexoesSimultaneas() throws Exception {
        Conn[] held = new Conn[BridgeServer.MAX_CONNECTIONS];
        try {
            for (int i = 0; i < held.length; i++) {
                held[i] = new Conn();
                held[i].hello("chromium", CHROME_ID);
            }
            try (Conn extra = new Conn()) {
                assertThrows(IOException.class, () -> {
                    extra.hello("chromium", CHROME_ID);
                    if (extra.receive() == null) {
                        throw new IOException("fechada");
                    }
                });
            } catch (IOException refusedAtConnect) {
                // também vale: a fila do servidor recusou a conexão
            }
        } finally {
            for (Conn c : held) {
                if (c != null) {
                    c.close();
                }
            }
        }
    }

    @Test
    void arquivoSoDoDonoEApagadoAoFechar() throws Exception {
        AclFileAttributeView view = Files.getFileAttributeView(file, AclFileAttributeView.class);
        if (view != null) {
            List<AclEntry> acl = view.getAcl();
            assertEquals(1, acl.size(), acl.toString());
            assertEquals(System.getProperty("user.name").toLowerCase(),
                    acl.get(0).principal().getName().replaceAll(".*\\\\", "").toLowerCase());
        }
        assertFalse(Files.exists(file.resolveSibling("bridge.json.tmp")));
        int port = server.port();
        server.close();
        assertFalse(Files.exists(file));
        assertThrows(IOException.class,
                () -> SocketChannel.open(new InetSocketAddress(InetAddress.getLoopbackAddress(), port)).close());
    }

    @Test
    void cadaInicioTemSegredoNovoEArquivoVelhoNaoAtrapalha() throws Exception {
        String first = token();
        server.close();
        Files.writeString(file, "resto de uma queda");
        server = BridgeServer.start(file, state(), Throwable::printStackTrace, 400);
        assertNotEquals(first, token());
        try (Conn c = new Conn()) {
            assertEquals("refused", c.hello("chromium", CHROME_ID, first).get("type"));
        }
        try (Conn c = new Conn()) {
            assertEquals("relay-welcome", c.hello("chromium", CHROME_ID).get("type"));
        }
        assertTrue(token().length() >= 43); // 32 bytes aleatórios
    }

    @Test
    void escutaSoNoLoopback() throws Exception {
        // Nenhuma interface além do loopback aceita conexão na porta.
        java.util.Enumeration<java.net.NetworkInterface> nics = java.net.NetworkInterface.getNetworkInterfaces();
        while (nics.hasMoreElements()) {
            for (java.net.InterfaceAddress a : nics.nextElement().getInterfaceAddresses()) {
                InetAddress addr = a.getAddress();
                if (addr.isLoopbackAddress() || addr.isLinkLocalAddress()) {
                    continue;
                }
                assertThrows(IOException.class,
                        () -> SocketChannel.open(new InetSocketAddress(addr, server.port())).close(), addr.toString());
            }
        }
    }
}
