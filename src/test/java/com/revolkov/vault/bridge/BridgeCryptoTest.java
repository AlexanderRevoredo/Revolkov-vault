package com.revolkov.vault.bridge;

import org.junit.jupiter.api.Test;

import java.security.KeyPair;
import java.security.interfaces.ECPublicKey;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BridgeCryptoTest {

    static final HexFormat HEX = HexFormat.of();

    @Test
    void hkdfBateComORfc5869() {
        // RFC 5869, caso de teste 1.
        byte[] okm = BridgeCrypto.hkdf(HEX.parseHex("0b".repeat(22)), HEX.parseHex("000102030405060708090a0b0c"),
                HEX.parseHex("f0f1f2f3f4f5f6f7f8f9"), 42);
        assertEquals("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865", HEX.formatHex(okm));
    }

    @Test
    void ecdhDosDoisLadosChegaAoMesmoSegredo() {
        KeyPair a = BridgeCrypto.newKeyPair();
        KeyPair b = BridgeCrypto.newKeyPair();
        byte[] rawA = BridgeCrypto.rawPublic((ECPublicKey) a.getPublic());
        byte[] rawB = BridgeCrypto.rawPublic((ECPublicKey) b.getPublic());
        assertEquals(65, rawA.length);
        assertArrayEquals(BridgeCrypto.ecdh(a, BridgeCrypto.publicFromRaw(rawB)),
                BridgeCrypto.ecdh(b, BridgeCrypto.publicFromRaw(rawA)));
    }

    @Test
    void chavePublicaForaDaCurvaOuMalFormadaEhRecusada() {
        byte[] raw = BridgeCrypto.rawPublic((ECPublicKey) BridgeCrypto.newKeyPair().getPublic());
        byte[] off = raw.clone();
        off[64] ^= 1; // y errado: ponto fora da curva
        assertThrows(IllegalArgumentException.class, () -> BridgeCrypto.publicFromRaw(off));
        byte[] compressed = raw.clone();
        compressed[0] = 2;
        assertThrows(IllegalArgumentException.class, () -> BridgeCrypto.publicFromRaw(compressed));
        assertThrows(IllegalArgumentException.class, () -> BridgeCrypto.publicFromRaw(new byte[64]));
        byte[] zeros = new byte[65];
        zeros[0] = 4;
        assertThrows(IllegalArgumentException.class, () -> BridgeCrypto.publicFromRaw(zeros));
    }

    @Test
    void seloSoAbreComMesmaChaveDirecaoESequencia() {
        byte[] k = BridgeCrypto.random(32);
        byte[] ct = BridgeCrypto.seal(k, BridgeCrypto.DIR_EXTENSION_TO_APP, 7, "olá".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertEquals("olá", new String(BridgeCrypto.open(k, BridgeCrypto.DIR_EXTENSION_TO_APP, 7, ct), java.nio.charset.StandardCharsets.UTF_8));
        assertThrows(IllegalArgumentException.class, () -> BridgeCrypto.open(k, BridgeCrypto.DIR_EXTENSION_TO_APP, 8, ct));
        assertThrows(IllegalArgumentException.class, () -> BridgeCrypto.open(k, BridgeCrypto.DIR_APP_TO_EXTENSION, 7, ct));
        assertThrows(IllegalArgumentException.class, () -> BridgeCrypto.open(BridgeCrypto.random(32), BridgeCrypto.DIR_EXTENSION_TO_APP, 7, ct));
        byte[] tampered = ct.clone();
        tampered[0] ^= 1;
        assertThrows(IllegalArgumentException.class, () -> BridgeCrypto.open(k, BridgeCrypto.DIR_EXTENSION_TO_APP, 7, tampered));
    }

    @Test
    void codigoTemSeisDigitosEMudaComQualquerEntrada() {
        byte[] z = BridgeCrypto.random(32);
        byte[] pe = BridgeCrypto.random(65);
        byte[] pa = BridgeCrypto.random(65);
        byte[] ne = BridgeCrypto.random(16);
        byte[] na = BridgeCrypto.random(16);
        String sas = BridgeCrypto.sas(z, pe, pa, ne, na);
        assertTrue(sas.matches("\\d{6}"), sas);
        assertEquals(sas, BridgeCrypto.sas(z, pe, pa, ne, na));
        assertNotEquals(HEX.formatHex(BridgeCrypto.pairingKey(z, pe, pa, ne, na)),
                HEX.formatHex(BridgeCrypto.pairingKey(z, pa, pe, ne, na)));
    }

    /**
     * Valores fixos conferidos com a extensão (crypto.js rodando no Firefox e
     * no Edge — ver docs/EXTENSAO-NAVEGADOR.md): se um lado mudar a conta, o
     * outro deixa de bater e este teste avisa.
     */
    @Test
    void valoresFixosIguaisAosDaExtensao() {
        byte[] z = HEX.parseHex("11".repeat(32));
        byte[] pe = HEX.parseHex("04" + "22".repeat(64));
        byte[] pa = HEX.parseHex("04" + "33".repeat(64));
        byte[] ne = HEX.parseHex("44".repeat(16));
        byte[] na = HEX.parseHex("55".repeat(16));
        byte[] key = BridgeCrypto.pairingKey(z, pe, pa, ne, na);
        assertEquals(CrossCheck.PAIRING_KEY, HEX.formatHex(key));
        assertEquals(CrossCheck.SAS, BridgeCrypto.sas(z, pe, pa, ne, na));
        assertEquals(CrossCheck.COMMIT, HEX.formatHex(BridgeCrypto.commitment(pe, ne)));
        assertEquals(CrossCheck.PAIRED_PROOF, HEX.formatHex(BridgeCrypto.pairedProof(key, "pairing-id-0001")));
        assertEquals(CrossCheck.ACCEPT_PROOF, HEX.formatHex(BridgeCrypto.acceptProof(key, "pairing-id-0001", ne, na)));
        byte[][] keys = BridgeCrypto.sessionKeys(key, "pairing-id-0001", ne, na);
        assertEquals(CrossCheck.K_E2A, HEX.formatHex(keys[0]));
        assertEquals(CrossCheck.K_A2E, HEX.formatHex(keys[1]));
        assertEquals(CrossCheck.SEALED, HEX.formatHex(BridgeCrypto.seal(keys[0], BridgeCrypto.DIR_EXTENSION_TO_APP, 1,
                "{\"type\":\"status\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8))));
    }

    /** Resultado de RevolkovCrypto.crossCheck() rodando no Edge 155 (WebCrypto). */
    static final class CrossCheck {
        static final String PAIRING_KEY = "62f0d88644ca3cdf05183194fef9973013e60525418d81d61acf51ab747a6aed";
        static final String SAS = "917270";
        static final String COMMIT = "4c6b61cc3f7f34f58637f44e6c572ef23e2f910a4b71cb665b74a26d0501ac56";
        static final String PAIRED_PROOF = "43304e5b07e6e3e4aa61997c5306659ac1bf3ad243981081dd4c95bff1c38c91";
        static final String ACCEPT_PROOF = "faeb53b894fd77f1b788ae51362ca95210814a1d72c5d03982634680b0eb137d";
        static final String K_E2A = "9775dbbed70ea2d8745ae8496613da9be52c4354a0d178c7f9fff6552d45d7f8";
        static final String K_A2E = "b452250f30e5c522ee870730a7808ec7277ca1e633a6039d7e06b94993f6e26f";
        static final String SEALED = "9e331198888e2325b68d15e95721b2b1f9437250a79d3158f59de7ac780e6bedea";
    }
}
