package com.revolkov.vault.bridge;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECFieldFp;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.util.Arrays;
import java.util.Base64;

/**
 * As contas do pareamento e do canal cifrado, iguais às da extensão
 * (browser-extension/src/crypto.js — WebCrypto). Tudo do próprio Java, sem
 * biblioteca: ECDH P-256, HKDF-SHA256 (RFC 5869), HMAC-SHA256, AES-256-GCM.
 * BridgeCryptoTest confere com valores fixos que a extensão também usa.
 *
 * Pareamento (E = extensão, A = app):
 *   compromisso = SHA-256("revolkov-commit-v1" ‖ pubE ‖ nE)       — E manda antes de ver pubA
 *   T           = "revolkov-pair-v1" ‖ pubE ‖ pubA ‖ nE ‖ nA
 *   chave       = HKDF(Z, sal = nE ‖ nA, info = T, 32)             — Z = ECDH
 *   código      = HKDF(Z, nE ‖ nA, T ‖ "sas", 4) como inteiro sem sinal mod 1 000 000
 *   prova final = HMAC(chave, "revolkov-paired-v1" ‖ id)
 *
 * Sessão (a cada conexão):
 *   prova       = HMAC(chave, "revolkov-accept-v1" ‖ id ‖ nE ‖ nA)
 *   kE2A ‖ kA2E = HKDF(chave, nE ‖ nA, "revolkov-session-v1" ‖ id, 64)
 *   selo        = AES-GCM(k, iv = dir ‖ 0 0 0 ‖ seq(8, big-endian), aad = "revolkov-sealed-v1" ‖ dir ‖ seq)
 */
public final class BridgeCrypto {

    private BridgeCrypto() {
    }

    public static final int NONCE_BYTES = 16;
    public static final byte DIR_EXTENSION_TO_APP = 1;
    public static final byte DIR_APP_TO_EXTENSION = 2;

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final ECParameterSpec P256 = p256();

    private static ECParameterSpec p256() {
        try {
            AlgorithmParameters ap = AlgorithmParameters.getInstance("EC");
            ap.init(new ECGenParameterSpec("secp256r1"));
            return ap.getParameterSpec(ECParameterSpec.class);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public static byte[] random(int n) {
        byte[] b = new byte[n];
        RANDOM.nextBytes(b);
        return b;
    }

    public static String b64(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** Decodifica base64url; texto inválido ou de tamanho errado = IllegalArgumentException. */
    public static byte[] unb64(Object value, int expectedLength) {
        if (!(value instanceof String s) || s.length() > 4 * 1024 * 1024) {
            throw new IllegalArgumentException("campo binário ausente");
        }
        byte[] b = Base64.getUrlDecoder().decode(s);
        if (expectedLength >= 0 && b.length != expectedLength) {
            throw new IllegalArgumentException("tamanho inesperado");
        }
        return b;
    }

    static byte[] ascii(String s) {
        return s.getBytes(StandardCharsets.US_ASCII);
    }

    static byte[] concat(byte[]... parts) {
        int n = 0;
        for (byte[] p : parts) {
            n += p.length;
        }
        ByteBuffer bb = ByteBuffer.allocate(n);
        for (byte[] p : parts) {
            bb.put(p);
        }
        return bb.array();
    }

    // --- ECDH P-256 ---

    public static KeyPair newKeyPair() {
        try {
            KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
            g.initialize(new ECGenParameterSpec("secp256r1"), RANDOM);
            return g.generateKeyPair();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Ponto não comprimido: 0x04 ‖ x(32) ‖ y(32) — o formato "raw" do WebCrypto. */
    public static byte[] rawPublic(ECPublicKey key) {
        return concat(new byte[]{4}, fixed32(key.getW().getAffineX()), fixed32(key.getW().getAffineY()));
    }

    private static byte[] fixed32(BigInteger v) {
        byte[] b = v.toByteArray();
        if (b.length == 32) {
            return b;
        }
        byte[] out = new byte[32];
        if (b.length > 32) {
            System.arraycopy(b, b.length - 32, out, 0, 32); // tirou o zero de sinal
        } else {
            System.arraycopy(b, 0, out, 32 - b.length, b.length);
        }
        return out;
    }

    /** Lê uma chave pública "raw", conferindo que o ponto está na curva (nada de ponto inválido). */
    public static ECPublicKey publicFromRaw(byte[] raw) {
        if (raw.length != 65 || raw[0] != 4) {
            throw new IllegalArgumentException("chave pública inválida");
        }
        BigInteger x = new BigInteger(1, Arrays.copyOfRange(raw, 1, 33));
        BigInteger y = new BigInteger(1, Arrays.copyOfRange(raw, 33, 65));
        BigInteger p = ((ECFieldFp) P256.getCurve().getField()).getP();
        BigInteger a = P256.getCurve().getA();
        BigInteger b = P256.getCurve().getB();
        if (x.compareTo(p) >= 0 || y.compareTo(p) >= 0
                || !y.modPow(BigInteger.TWO, p).equals(x.pow(3).add(a.multiply(x)).add(b).mod(p))) {
            throw new IllegalArgumentException("ponto fora da curva");
        }
        try {
            return (ECPublicKey) KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(new ECPoint(x, y), P256));
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException("chave pública inválida", e);
        }
    }

    public static byte[] ecdh(KeyPair mine, ECPublicKey theirs) {
        try {
            KeyAgreement ka = KeyAgreement.getInstance("ECDH");
            ka.init(mine.getPrivate());
            ka.doPhase(theirs, true);
            return ka.generateSecret();
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException("troca de chaves falhou", e);
        }
    }

    // --- HMAC / HKDF / hash ---

    public static byte[] hmac(byte[] key, byte[] data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public static byte[] hkdf(byte[] ikm, byte[] salt, byte[] info, int length) {
        byte[] prk = hmac(salt, ikm);
        byte[] out = new byte[length];
        byte[] t = new byte[0];
        int done = 0;
        for (int i = 1; done < length; i++) {
            t = hmac(prk, concat(t, info, new byte[]{(byte) i}));
            int n = Math.min(t.length, length - done);
            System.arraycopy(t, 0, out, done, n);
            done += n;
        }
        Arrays.fill(prk, (byte) 0);
        return out;
    }

    public static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    // --- Pareamento ---

    public static byte[] commitment(byte[] extensionPublic, byte[] extensionNonce) {
        return sha256(concat(ascii("revolkov-commit-v1"), extensionPublic, extensionNonce));
    }

    static byte[] transcript(byte[] pubE, byte[] pubA, byte[] nE, byte[] nA) {
        return concat(ascii("revolkov-pair-v1"), pubE, pubA, nE, nA);
    }

    public static byte[] pairingKey(byte[] z, byte[] pubE, byte[] pubA, byte[] nE, byte[] nA) {
        return hkdf(z, concat(nE, nA), transcript(pubE, pubA, nE, nA), 32);
    }

    /** O código de 6 dígitos que os dois lados mostram ("042137"). */
    public static String sas(byte[] z, byte[] pubE, byte[] pubA, byte[] nE, byte[] nA) {
        byte[] b = hkdf(z, concat(nE, nA), concat(transcript(pubE, pubA, nE, nA), ascii("sas")), 4);
        long v = ((b[0] & 0xFFL) << 24) | ((b[1] & 0xFFL) << 16) | ((b[2] & 0xFFL) << 8) | (b[3] & 0xFFL);
        return String.format("%06d", v % 1_000_000L);
    }

    public static byte[] pairedProof(byte[] pairingKey, String pairingId) {
        return hmac(pairingKey, concat(ascii("revolkov-paired-v1"), ascii(pairingId)));
    }

    // --- Sessão ---

    public static byte[] acceptProof(byte[] pairingKey, String pairingId, byte[] nE, byte[] nA) {
        return hmac(pairingKey, concat(ascii("revolkov-accept-v1"), ascii(pairingId), nE, nA));
    }

    /** [0] = chave extensão→app, [1] = chave app→extensão. */
    public static byte[][] sessionKeys(byte[] pairingKey, String pairingId, byte[] nE, byte[] nA) {
        byte[] okm = hkdf(pairingKey, concat(nE, nA), concat(ascii("revolkov-session-v1"), ascii(pairingId)), 64);
        byte[][] keys = {Arrays.copyOfRange(okm, 0, 32), Arrays.copyOfRange(okm, 32, 64)};
        Arrays.fill(okm, (byte) 0);
        return keys;
    }

    private static byte[] ivAndAad(byte dir, long seq, boolean aad) {
        byte[] seqBytes = ByteBuffer.allocate(8).putLong(seq).array();
        return aad ? concat(ascii("revolkov-sealed-v1"), new byte[]{dir}, seqBytes)
                : concat(new byte[]{dir, 0, 0, 0}, seqBytes);
    }

    public static byte[] seal(byte[] key, byte dir, long seq, byte[] plaintext) {
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, ivAndAad(dir, seq, false)));
            c.updateAAD(ivAndAad(dir, seq, true));
            return c.doFinal(plaintext);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Abre um selo; qualquer adulteração (ou número de sequência errado) = IllegalArgumentException. */
    public static byte[] open(byte[] key, byte dir, long seq, byte[] sealed) {
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, ivAndAad(dir, seq, false)));
            c.updateAAD(ivAndAad(dir, seq, true));
            return c.doFinal(sealed);
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException("selo inválido", e);
        }
    }
}
