package com.revolkov.vault.service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Códigos de verificação em duas etapas (TOTP, RFC 6238) — os de 6 dígitos
 * que mudam a cada 30 segundos, como num app autenticador. Só Java puro
 * (HMAC do javax.crypto), sem biblioteca nem rede.
 *
 * Aceita o que os sites mostram ao ativar o 2FA:
 *  - o link {@code otpauth://totp/Emissor:conta?secret=...&issuer=...}
 *    (o mesmo conteúdo do QR code), com algorithm/digits/period opcionais;
 *  - ou só a chave secreta em Base32 ("JBSW Y3DP EHPK 3PXP"), com ou sem
 *    espaços, hífens e "=" no fim.
 *
 * O cofre guarda sempre o link canônico (toUri) — assim os parâmetros não se
 * perdem e a exportação CSV leva o que outros gerenciadores entendem.
 */
public final class Totp {

    /** Configuração de um código. {@code secret} são os bytes já decodificados. */
    public record Config(byte[] secret, String algorithm, int digits, int period, String issuer, String label) {

        /** Link otpauth canônico (o que o cofre grava). */
        public String toUri() {
            StringBuilder sb = new StringBuilder("otpauth://totp/");
            String l = label.isEmpty() ? (issuer.isEmpty() ? "2FA" : issuer) : label;
            sb.append(enc(l)).append("?secret=").append(base32(secret));
            if (!issuer.isEmpty()) {
                sb.append("&issuer=").append(enc(issuer));
            }
            sb.append("&algorithm=").append(algorithm).append("&digits=").append(digits)
                    .append("&period=").append(period);
            return sb.toString();
        }

        /** Código válido no instante {@code epochMillis}. */
        public String codeAt(long epochMillis) {
            return code(this, Math.floorDiv(epochMillis / 1000, period));
        }

        /** Segundos até o código atual trocar (1..period). */
        public int secondsLeft(long epochMillis) {
            long s = Math.floorDiv(epochMillis, 1000);
            return (int) (period - Math.floorMod(s, period));
        }
    }

    /** Entrada que não é um segredo nem um link otpauth://totp válido. */
    public static final class InvalidTotpException extends Exception {
        public enum Reason { EMPTY, HOTP, BAD_URI, BAD_SECRET, SHORT_SECRET, BAD_PARAMS }

        private final Reason reason;

        InvalidTotpException(Reason reason) {
            super(reason.name());
            this.reason = reason;
        }

        public Reason reason() {
            return reason;
        }
    }

    /** Menor segredo aceito: 80 bits (16 caracteres Base32), o mínimo comum nos sites. */
    static final int MIN_SECRET_BYTES = 10;

    private Totp() {
    }

    public static Config parse(String input) throws InvalidTotpException {
        String text = input == null ? "" : input.strip();
        if (text.isEmpty()) {
            throw new InvalidTotpException(InvalidTotpException.Reason.EMPTY);
        }
        String lower = text.toLowerCase(Locale.ROOT);
        if (lower.startsWith("otpauth://hotp")) {
            throw new InvalidTotpException(InvalidTotpException.Reason.HOTP);
        }
        if (lower.startsWith("otpauth:")) {
            return parseUri(text);
        }
        return new Config(decodeSecret(text), "SHA1", 6, 30, "", "");
    }

    private static Config parseUri(String text) throws InvalidTotpException {
        String prefix = "otpauth://totp/";
        if (!text.toLowerCase(Locale.ROOT).startsWith(prefix)) {
            throw new InvalidTotpException(InvalidTotpException.Reason.BAD_URI);
        }
        String rest = text.substring(prefix.length());
        int q = rest.indexOf('?');
        if (q < 0) {
            throw new InvalidTotpException(InvalidTotpException.Reason.BAD_URI);
        }
        String label;
        Map<String, String> params = new LinkedHashMap<>();
        try {
            label = dec(rest.substring(0, q)).strip();
            for (String pair : rest.substring(q + 1).split("&")) {
                if (pair.isEmpty()) {
                    continue;
                }
                int eq = pair.indexOf('=');
                String k = dec(eq < 0 ? pair : pair.substring(0, eq)).toLowerCase(Locale.ROOT);
                String v = eq < 0 ? "" : dec(pair.substring(eq + 1));
                params.putIfAbsent(k, v);
            }
        } catch (IllegalArgumentException e) {
            throw new InvalidTotpException(InvalidTotpException.Reason.BAD_URI);
        }
        byte[] secret = decodeSecret(params.getOrDefault("secret", ""));
        String algorithm = params.getOrDefault("algorithm", "SHA1").toUpperCase(Locale.ROOT).replace("-", "");
        if (!algorithm.equals("SHA1") && !algorithm.equals("SHA256") && !algorithm.equals("SHA512")) {
            throw new InvalidTotpException(InvalidTotpException.Reason.BAD_PARAMS);
        }
        int digits = intParam(params, "digits", 6);
        int period = intParam(params, "period", 30);
        if (digits < 6 || digits > 8 || period < 1 || period > 300) {
            throw new InvalidTotpException(InvalidTotpException.Reason.BAD_PARAMS);
        }
        String issuer = params.getOrDefault("issuer", "").strip();
        return new Config(secret, algorithm, digits, period, issuer, label);
    }

    private static int intParam(Map<String, String> params, String key, int fallback) throws InvalidTotpException {
        String v = params.get(key);
        if (v == null || v.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(v.strip());
        } catch (NumberFormatException e) {
            throw new InvalidTotpException(InvalidTotpException.Reason.BAD_PARAMS);
        }
    }

    private static final String ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";

    static byte[] decodeSecret(String text) throws InvalidTotpException {
        String clean = text.replace(" ", "").replace("-", "").replace("\t", "")
                .toUpperCase(Locale.ROOT).replaceAll("=+$", "");
        if (clean.isEmpty()) {
            throw new InvalidTotpException(InvalidTotpException.Reason.BAD_SECRET);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int buffer = 0;
        int bits = 0;
        for (int i = 0; i < clean.length(); i++) {
            int v = ALPHABET.indexOf(clean.charAt(i));
            if (v < 0) {
                throw new InvalidTotpException(InvalidTotpException.Reason.BAD_SECRET);
            }
            buffer = (buffer << 5) | v;
            bits += 5;
            if (bits >= 8) {
                out.write((buffer >> (bits - 8)) & 0xff);
                bits -= 8;
            }
        }
        byte[] bytes = out.toByteArray();
        if (bytes.length < MIN_SECRET_BYTES) {
            throw new InvalidTotpException(InvalidTotpException.Reason.SHORT_SECRET);
        }
        return bytes;
    }

    static String base32(byte[] data) {
        StringBuilder sb = new StringBuilder();
        int buffer = 0;
        int bits = 0;
        for (byte b : data) {
            buffer = (buffer << 8) | (b & 0xff);
            bits += 8;
            while (bits >= 5) {
                sb.append(ALPHABET.charAt((buffer >> (bits - 5)) & 31));
                bits -= 5;
            }
        }
        if (bits > 0) {
            sb.append(ALPHABET.charAt((buffer << (5 - bits)) & 31));
        }
        return sb.toString();
    }

    /** HOTP (RFC 4226) do passo {@code counter} — o TOTP é isto com counter = tempo / período. */
    static String code(Config c, long counter) {
        byte[] msg = new byte[8];
        for (int i = 7; i >= 0; i--) {
            msg[i] = (byte) (counter & 0xff);
            counter >>= 8;
        }
        byte[] h;
        try {
            Mac mac = Mac.getInstance("Hmac" + c.algorithm());
            mac.init(new SecretKeySpec(c.secret(), "Hmac" + c.algorithm()));
            h = mac.doFinal(msg);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
        int off = h[h.length - 1] & 0x0f;
        int bin = ((h[off] & 0x7f) << 24) | ((h[off + 1] & 0xff) << 16) | ((h[off + 2] & 0xff) << 8) | (h[off + 3] & 0xff);
        int mod = 1;
        for (int i = 0; i < c.digits(); i++) {
            mod *= 10;
        }
        String s = Integer.toString(bin % mod);
        return "0".repeat(c.digits() - s.length()) + s;
    }

    /** "123456" -> "123 456"; "12345678" -> "1234 5678" — mais fácil de ler e digitar. */
    public static String grouped(String code) {
        int half = code.length() / 2;
        return code.substring(0, half) + " " + code.substring(half);
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String dec(String s) {
        return URLDecoder.decode(s.replace("+", "%2B"), StandardCharsets.UTF_8);
    }
}
