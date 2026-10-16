package com.revolkov.vault.service;

import org.junit.jupiter.api.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Desbloqueio com o Windows Hello (HelloUnlock) com um Hello FALSO: a
 * "assinatura" é um HMAC do desafio com um segredo por chave — determinística,
 * como a assinatura RSA do Windows Hello.
 */
class HelloUnlockTest extends VaultTestSupport {

    static final String PW = "Senha-Mestre-Hello-1";
    static final long T0 = 1_800_000_000_000L;
    static final long HOUR = 3_600_000L;

    static final class FakeBridge implements HelloUnlock.Bridge {
        final Map<String, byte[]> keys = new HashMap<>();
        final Set<String> removed = new HashSet<>();
        boolean cancelNext;
        int prompts;

        @Override public boolean available() { return true; }

        @Override public byte[] createAndSign(String name, byte[] challenge) throws HelloUnlock.HelloException {
            prompt();
            keys.put(name, VaultCrypto.randomBytes(32));
            return hmac(keys.get(name), challenge);
        }

        @Override public byte[] sign(String name, byte[] challenge) throws HelloUnlock.HelloException {
            prompt();
            byte[] k = keys.get(name);
            if (k == null) {
                throw new HelloUnlock.HelloException(HelloUnlock.HelloException.Reason.NOT_FOUND, "NotFound");
            }
            return hmac(k, challenge);
        }

        @Override public void remove(String name) {
            keys.remove(name);
            removed.add(name);
        }

        private void prompt() throws HelloUnlock.HelloException {
            prompts++;
            if (cancelNext) {
                cancelNext = false;
                throw new HelloUnlock.HelloException(HelloUnlock.HelloException.Reason.CANCELED, "UserCanceled");
            }
        }

        static byte[] hmac(byte[] key, byte[] data) {
            try {
                Mac mac = Mac.getInstance("HmacSHA256");
                mac.init(new SecretKeySpec(key, "HmacSHA256"));
                byte[] out = new byte[256];
                byte[] block = mac.doFinal(data);
                for (int i = 0; i < out.length; i++) {
                    out[i] = block[i % block.length];
                }
                return out;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private PasswordStorage vaultWith(int n) throws Exception {
        PasswordStorage s = PasswordStorage.createNew(PW.toCharArray());
        s.saveAll(someEntries(n));
        return s;
    }

    private Path helloFile() {
        return vaultDir.resolve(HelloUnlock.FILE_NAME);
    }

    @Test
    void ligarEAbrirPeloHello() throws Exception {
        PasswordStorage s = vaultWith(3);
        FakeBridge hello = new FakeBridge();
        assertFalse(HelloUnlock.isEnabled());
        HelloUnlock.enable(s, hello, T0);
        assertTrue(HelloUnlock.isEnabled());
        assertEquals(1, hello.prompts, "ligar pede o Hello uma vez só");

        PasswordStorage opened = HelloUnlock.unlock(hello, T0 + HOUR);
        assertSameEntries(someEntries(3), opened.loadAll());
        // A senha mestre continua conferindo num cofre aberto pelo Hello...
        assertFalse(opened.matchesPassword("errada".toCharArray()));
        assertTrue(opened.matchesPassword(PW.toCharArray()));
        // ...e o cofre aberto assim grava normalmente.
        opened.saveAll(someEntries(4));
        assertSameEntries(someEntries(4), PasswordStorage.unlock(PW.toCharArray()).loadAll());
    }

    @Test
    void cancelarNaoAbreENemDesliga() throws Exception {
        PasswordStorage s = vaultWith(2);
        FakeBridge hello = new FakeBridge();
        HelloUnlock.enable(s, hello, T0);
        hello.cancelNext = true;
        HelloUnlock.HelloException e = assertThrows(HelloUnlock.HelloException.class, () -> HelloUnlock.unlock(hello, T0 + HOUR));
        assertEquals(HelloUnlock.HelloException.Reason.CANCELED, e.reason());
        assertTrue(HelloUnlock.isEnabled());
        assertSameEntries(someEntries(2), HelloUnlock.unlock(hello, T0 + 2 * HOUR).loadAll());
    }

    @Test
    void depoisDe7DiasPedeASenhaMestre() throws Exception {
        PasswordStorage s = vaultWith(1);
        FakeBridge hello = new FakeBridge();
        HelloUnlock.enable(s, hello, T0);
        long eightDays = T0 + 8 * 24 * HOUR;
        assertTrue(HelloUnlock.expired(eightDays));
        int before = hello.prompts;
        assertThrows(HelloUnlock.ExpiredException.class, () -> HelloUnlock.unlock(hello, eightDays));
        assertEquals(before, hello.prompts, "vencido: nem chega a abrir a janela do Hello");

        // A senha mestre foi usada: o prazo recomeça.
        HelloUnlock.recordMasterUnlock(PasswordStorage.unlock(PW.toCharArray()), eightDays);
        assertFalse(HelloUnlock.expired(eightDays + HOUR));
        assertSameEntries(someEntries(1), HelloUnlock.unlock(hello, eightDays + HOUR).loadAll());
    }

    @Test
    void mexerNaDataEmClaroNaoAdiaOPrazo() throws Exception {
        PasswordStorage s = vaultWith(1);
        FakeBridge hello = new FakeBridge();
        HelloUnlock.enable(s, hello, T0);
        long eightDays = T0 + 8 * 24 * HOUR;
        // Alguém troca a data em claro por "agora": a tela deixa tentar, mas a data cifrada vale.
        byte[] f = Files.readAllBytes(helloFile());
        ByteBuffer.wrap(f).putLong(4 + 1 + 32 + VaultCrypto.WRAPPED_KEY_LENGTH, eightDays);
        Files.write(helloFile(), f);
        assertFalse(HelloUnlock.expired(eightDays));
        assertThrows(HelloUnlock.ExpiredException.class, () -> HelloUnlock.unlock(hello, eightDays));
    }

    @Test
    void cofreTrocadoPorOutroDesligaOHello() throws Exception {
        PasswordStorage s = vaultWith(2);
        FakeBridge hello = new FakeBridge();
        HelloUnlock.enable(s, hello, T0);
        // Outro cofre no lugar (como um backup de outra época restaurado): dek diferente.
        Files.delete(vaultFile());
        Files.deleteIfExists(vaultDir.resolve("vault.bak"));
        byte[] keep = Files.readAllBytes(helloFile());
        Files.delete(helloFile());
        PasswordStorage.createNew(PW.toCharArray()).saveAll(someEntries(5));
        Files.write(helloFile(), keep);

        assertThrows(HelloUnlock.InvalidException.class, () -> HelloUnlock.unlock(hello, T0 + HOUR));
        assertFalse(HelloUnlock.isEnabled(), "o acesso que não abre o cofre é apagado");
        assertTrue(hello.removed.contains(HelloUnlock.keyName()), "e a chave do Windows também");
    }

    @Test
    void chaveDoWindowsRecriadaDesligaOHello() throws Exception {
        PasswordStorage s = vaultWith(1);
        FakeBridge hello = new FakeBridge();
        HelloUnlock.enable(s, hello, T0);
        hello.keys.put(HelloUnlock.keyName(), VaultCrypto.randomBytes(32)); // outra chave, mesmo nome
        assertThrows(HelloUnlock.InvalidException.class, () -> HelloUnlock.unlock(hello, T0 + HOUR));
        assertFalse(HelloUnlock.isEnabled());
    }

    @Test
    void desligarApagaArquivoEChave() throws Exception {
        PasswordStorage s = vaultWith(1);
        FakeBridge hello = new FakeBridge();
        HelloUnlock.enable(s, hello, T0);
        byte[] vaultBefore = Files.readAllBytes(vaultFile());
        HelloUnlock.disable(hello);
        assertFalse(HelloUnlock.isEnabled());
        assertFalse(hello.keys.containsKey(HelloUnlock.keyName()));
        assertArrayEquals(vaultBefore, Files.readAllBytes(vaultFile()), "o cofre em si não muda");
        assertThrows(HelloUnlock.InvalidException.class, () -> HelloUnlock.unlock(hello, T0 + HOUR));
    }

    @Test
    void oCofreNaoMudaDeFormatoAoLigar() throws Exception {
        PasswordStorage s = vaultWith(2);
        byte[] before = Files.readAllBytes(vaultFile());
        HelloUnlock.enable(s, new FakeBridge(), T0);
        assertArrayEquals(before, Files.readAllBytes(vaultFile()), "o Hello fica no hello.dat, não no vault.dat");
    }
}
