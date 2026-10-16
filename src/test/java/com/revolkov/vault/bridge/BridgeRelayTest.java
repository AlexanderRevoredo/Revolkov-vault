package com.revolkov.vault.bridge;

import com.revolkov.vault.model.Json;
import com.revolkov.vault.service.PasswordStorage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** O relé de ponta a ponta: navegador (streams) ↔ relé ↔ socket do app. */
class BridgeRelayTest {

    @TempDir
    Path tempDir;

    BridgeServer server;
    final AtomicBoolean unlocked = new AtomicBoolean(true);

    @AfterEach
    void stop() {
        if (server != null) {
            server.close();
        }
    }

    Path socket() {
        return tempDir.resolve("bridge.json");
    }

    void startApp() throws IOException {
        server = BridgeServer.start(socket(), new BridgeServer.AppState() {
            @Override public boolean vaultUnlocked() {
                return unlocked.get();
            }
            @Override public String appVersion() {
                return "1.2.3";
            }
        }, Throwable::printStackTrace, 2000);
    }

    /** O "navegador": escreve pedidos e lê respostas do relé, que roda em outra thread. */
    final class Browser implements AutoCloseable {
        final PipedOutputStream toRelay = new PipedOutputStream();
        final FrameSink fromRelay = new FrameSink();
        final Thread relayThread;
        final int[] exitCode = {-1};

        Browser(BridgeConfig.Caller caller) throws IOException {
            PipedInputStream relayIn = new PipedInputStream(toRelay, 1 << 17);
            BridgeRelay relay = new BridgeRelay(caller, socket(), fromRelay);
            relayThread = new Thread(() -> exitCode[0] = relay.run(relayIn));
            relayThread.setDaemon(true);
            relayThread.start();
        }

        Map<String, Object> ask(long id, String type) throws Exception {
            NativeFrames.write(toRelay, "{\"v\":1,\"id\":" + id + ",\"type\":\"" + type + "\"}", BridgeConfig.MAX_MESSAGE_BYTES);
            return fromRelay.next();
        }

        @Override
        public void close() throws Exception {
            toRelay.close();
            relayThread.join(3000);
        }
    }

    /** Recebe os bytes do relé e devolve mensagem por mensagem, esperando até 3 s. */
    static final class FrameSink extends OutputStream {
        private final ByteArrayOutputStream buf = new ByteArrayOutputStream();
        private int consumed;

        @Override
        public synchronized void write(int b) {
            buf.write(b);
            notifyAll();
        }

        @Override
        public synchronized void write(byte[] b, int off, int len) {
            buf.write(b, off, len);
            notifyAll();
        }

        synchronized Map<String, Object> next() throws Exception {
            long deadline = System.currentTimeMillis() + 3000;
            while (true) {
                byte[] all = buf.toByteArray();
                if (all.length - consumed >= 4) {
                    int n = (all[consumed] & 0xFF) | (all[consumed + 1] & 0xFF) << 8
                            | (all[consumed + 2] & 0xFF) << 16 | (all[consumed + 3] & 0xFF) << 24;
                    if (all.length - consumed >= 4 + n) {
                        String s = NativeFrames.read(new ByteArrayInputStream(all, consumed, 4 + n), 1 << 20);
                        consumed += 4 + n;
                        return Json.parseObject(s);
                    }
                }
                long left = deadline - System.currentTimeMillis();
                if (left <= 0) {
                    throw new AssertionError("o relé não respondeu");
                }
                wait(left);
            }
        }
    }

    static BridgeConfig.Caller chrome() {
        return BridgeConfig.callerFromArgs(new String[]{
                "chrome-extension://" + BridgeServerTest.CHROME_ID + "/", "--parent-window=0"});
    }

    @Test
    void appFechadoRespondeAppClosedComOMesmoId() throws Exception {
        try (Browser b = new Browser(chrome())) {
            Map<String, Object> r = b.ask(5, "status");
            assertEquals(5L, r.get("id"));
            assertEquals("status", r.get("type"));
            assertEquals("app-closed", r.get("state"));
        }
    }

    @Test
    void appAbertoRepassaOEstadoEReconectaSeOAppReiniciar() throws Exception {
        startApp();
        try (Browser b = new Browser(chrome())) {
            assertEquals("unlocked", b.ask(1, "status").get("state"));
            unlocked.set(false);
            assertEquals("locked", b.ask(2, "status").get("state"));

            server.close(); // app fechou no meio
            List<Object> states = new ArrayList<>();
            states.add(b.ask(3, "status").get("state"));
            assertEquals(List.of("app-closed"), states);

            startApp(); // abriu de novo
            unlocked.set(true);
            Map<String, Object> r = b.ask(4, "status");
            assertEquals(4L, r.get("id"));
            assertEquals("unlocked", r.get("state"));
        }
    }

    @Test
    void firefoxPermitidoPassaEExtensaoEstranhaEhRecusada() throws Exception {
        startApp();
        BridgeConfig.Caller firefox = BridgeConfig.callerFromArgs(new String[]{
                "C:\\x\\firefox.json", BridgeServerTest.FIREFOX_ID});
        try (Browser b = new Browser(firefox)) {
            assertEquals("unlocked", b.ask(1, "status").get("state"));
        }
        BridgeConfig.Caller stranger = BridgeConfig.callerFromArgs(new String[]{
                "chrome-extension://aaaabbbbccccddddeeeeffffgggghhhh/"});
        try (Browser b = new Browser(stranger)) {
            Map<String, Object> r = b.ask(9, "status");
            assertEquals(9L, r.get("id"));
            assertEquals("refused", r.get("state"));
        }
    }

    @Test
    void relePara0QuandoONavegadorFechaE1EmProtocoloQuebrado() throws Exception {
        Browser ok = new Browser(chrome());
        ok.close();
        assertEquals(0, ok.exitCode[0]);

        Browser broken = new Browser(chrome());
        broken.toRelay.write(new byte[]{0, 0, 2, 0}); // 128 KiB anunciados: acima do limite
        broken.toRelay.flush();
        broken.relayThread.join(3000);
        assertEquals(1, broken.exitCode[0]);
        broken.close();
    }

    @Test
    void argumentosDoNavegadorViramQuemChama() {
        assertEquals(new BridgeConfig.Caller("chromium", "abc"),
                BridgeConfig.callerFromArgs(new String[]{"chrome-extension://abc/", "--parent-window=123"}));
        assertEquals(new BridgeConfig.Caller("firefox", "x@y"),
                BridgeConfig.callerFromArgs(new String[]{"C:\\a\\b\\firefox.json", "x@y"}));
        assertEquals("unknown", BridgeConfig.callerFromArgs(new String[]{}).browser());
        assertEquals("unknown", BridgeConfig.callerFromArgs(new String[]{"qualquer"}).browser());
        assertTrue(!new BridgeConfig.Caller("unknown", "").allowed());
    }

    @Test
    void releUsaAMesmaPastaDoCofre() {
        String before = System.getProperty("vault.dir");
        try {
            System.setProperty("vault.dir", tempDir.toString());
            assertEquals(PasswordStorage.defaultDirectory(), BridgeRelay.vaultDirectory());
            System.clearProperty("vault.dir");
            assertEquals(PasswordStorage.defaultDirectory(), BridgeRelay.vaultDirectory());
        } finally {
            if (before == null) {
                System.clearProperty("vault.dir");
            } else {
                System.setProperty("vault.dir", before);
            }
        }
    }
}
