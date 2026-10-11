package com.revolkov.vault.service;

import com.revolkov.vault.model.PasswordEntry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** TOTP (RFC 6238): vetores oficiais, leitura de chave/link, formato v3 e CSV. */
class TotpTest {

    private static final String SHA1_KEY = "12345678901234567890";
    private static final String SHA256_KEY = "12345678901234567890123456789012";
    private static final String SHA512_KEY = "1234567890".repeat(6) + "1234"; // 64 bytes, como na RFC

    private static Totp.Config cfg(String asciiKey, String alg) {
        return new Totp.Config(asciiKey.getBytes(StandardCharsets.US_ASCII), alg, 8, 30, "", "");
    }

    /** Tabela do apêndice B da RFC 6238 (8 dígitos, período 30 s). */
    @ParameterizedTest
    @CsvSource({
            "59, 94287082, 46119246, 90693936",
            "1111111109, 07081804, 68084774, 25091201",
            "1111111111, 14050471, 67062674, 99943326",
            "1234567890, 89005924, 91819424, 93441116",
            "2000000000, 69279037, 90698825, 38618901",
            "20000000000, 65353130, 77737706, 47863826"})
    void vetoresDaRfc6238(long seconds, String sha1, String sha256, String sha512) {
        assertEquals(sha1, cfg(SHA1_KEY, "SHA1").codeAt(seconds * 1000));
        assertEquals(sha256, cfg(SHA256_KEY, "SHA256").codeAt(seconds * 1000));
        assertEquals(sha512, cfg(SHA512_KEY, "SHA512").codeAt(seconds * 1000));
    }

    @Test
    void chaveBase32ComEspacosMinusculasEPadding() throws Exception {
        Totp.Config c = Totp.parse("  gezd gnbv-gy3t qojq gezd gnbv gy3t qojq====  ");
        assertArrayEquals(SHA1_KEY.getBytes(StandardCharsets.US_ASCII), c.secret());
        assertEquals("SHA1", c.algorithm());
        assertEquals(6, c.digits());
        assertEquals(30, c.period());
        assertEquals("287082", c.codeAt(59_000)); // os 6 últimos dígitos do vetor de 8
    }

    @Test
    void linkOtpauthCompleto() throws Exception {
        Totp.Config c = Totp.parse("otpauth://totp/Exemplo%20Banco:ana%40example.com"
                + "?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ&issuer=Exemplo%20Banco&algorithm=SHA256&digits=8&period=60");
        assertEquals("SHA256", c.algorithm());
        assertEquals(8, c.digits());
        assertEquals(60, c.period());
        assertEquals("Exemplo Banco", c.issuer());
        assertEquals("Exemplo Banco:ana@example.com", c.label());
        // O link canônico volta igual ao ser lido de novo.
        Totp.Config again = Totp.parse(c.toUri());
        assertArrayEquals(c.secret(), again.secret());
        assertEquals(c.label(), again.label());
        assertEquals(c.issuer(), again.issuer());
        assertEquals(c.toUri(), again.toUri());
    }

    @Test
    void segundosRestantes() throws Exception {
        Totp.Config c = Totp.parse("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ");
        assertEquals(30, c.secondsLeft(0));
        assertEquals(1, c.secondsLeft(29_999));
        assertEquals(30, c.secondsLeft(30_000));
        assertEquals(6, c.secondsLeft(54_000));
    }

    @ParameterizedTest
    @CsvSource({
            "'', EMPTY",
            "'otpauth://hotp/X?secret=GEZDGNBVGY3TQOJQ&counter=1', HOTP",
            "'otpauth://totp/semparametros', BAD_URI",
            "'otpauth://algo/X?secret=GEZDGNBVGY3TQOJQ', BAD_URI",
            "'GEZDGNBV1Y3TQOJQ', BAD_SECRET",
            "'GEZDGNBV', SHORT_SECRET",
            "'otpauth://totp/X?secret=GEZDGNBVGY3TQOJQGEZD&algorithm=MD5', BAD_PARAMS",
            "'otpauth://totp/X?secret=GEZDGNBVGY3TQOJQGEZD&digits=4', BAD_PARAMS",
            "'otpauth://totp/X?secret=GEZDGNBVGY3TQOJQGEZD&period=abc', BAD_PARAMS",
            "'otpauth://totp/X?issuer=Y', BAD_SECRET"})
    void entradasInvalidas(String input, Totp.InvalidTotpException.Reason reason) {
        Totp.InvalidTotpException e = assertThrows(Totp.InvalidTotpException.class, () -> Totp.parse(input));
        assertEquals(reason, e.reason());
    }

    @ParameterizedTest
    @ValueSource(strings = {"f", "fo", "foo", "foob", "fooba", "foobar", "12345678901234567890"})
    void base32IdaEVolta(String text) throws Exception {
        byte[] raw = text.getBytes(StandardCharsets.US_ASCII);
        String b32 = Totp.base32(raw);
        if (raw.length >= Totp.MIN_SECRET_BYTES) {
            assertArrayEquals(raw, Totp.decodeSecret(b32));
        }
        // RFC 4648, seção 10 (sem o "=" do final).
        Map<String, String> rfc = Map.of("f", "MY", "fo", "MZXQ", "foo", "MZXW6", "foob", "MZXW6YQ",
                "fooba", "MZXW6YTB", "foobar", "MZXW6YTBOI");
        if (rfc.containsKey(text)) {
            assertEquals(rfc.get(text), b32);
        }
    }

    @Test
    void agrupado() {
        assertEquals("123 456", Totp.grouped("123456"));
        assertEquals("1234 5678", Totp.grouped("12345678"));
    }

    @Test
    void formatoV3EBackupPolicy() throws Exception {
        String uri = Totp.parse("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ").toUri();
        PasswordEntry e = new PasswordEntry("S", "a", "p", true, true, true, true, 10).withTotp(uri).asNew(1);
        PasswordEntry back = PasswordEntry.fromJsonLine(e.toJsonLine());
        assertEquals(uri, back.getTotp());
        assertTrue(back.hasTotp());
        assertTrue(BackupPolicy.savedCredentialNeedsBackup(e, e.withTotp("")));
        assertTrue(!new PasswordEntry("S", "a", "p", true, true, true, true, 10).asNew(1).toJsonLine().contains("totp"));
    }

    @Test
    void exportaELeImportaComORecursoLigado() throws Exception {
        String uri = Totp.parse("otpauth://totp/Banco?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ&issuer=Banco").toUri();
        PasswordEntry e = new PasswordEntry("Banco", "ana", "p", true, true, true, true, 10).withTotp(uri).asNew(1);
        List<List<String>> rows = CsvParser.parse(CsvExporter.toCsv(List.of(e)));
        assertEquals(uri, rows.get(1).get(10));
        List<String> headers = rows.get(0);
        var map = VaultImporter.autoMap(headers, VaultImporter.detect(headers));
        List<List<String>> data = rows.subList(1, rows.size());

        PasswordEntry on = VaultImporter.build(data, map, null, headers, true).entries().get(0);
        assertEquals(uri, on.getTotp());
        assertEquals("", on.getNotes());

        // Desligado: como antes, vai para as notas.
        PasswordEntry off = VaultImporter.build(data, map, null, headers, false).entries().get(0);
        assertEquals("", off.getTotp());
        assertEquals("TOTP: " + uri, off.getNotes());
    }

    @Test
    void importaSoAChaveEIgnoraOQueNaoDaParaLer() {
        List<String> headers = List.of("name", "login_username", "login_password", "login_uri", "notes", "login_totp", "folder");
        List<List<String>> data = List.of(
                List.of("A", "a", "p1", "", "", "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", ""),
                List.of("B", "b", "p2", "", "nota", "isto não é uma chave", ""));
        var map = VaultImporter.autoMap(headers, VaultImporter.detect(headers));
        List<PasswordEntry> out = VaultImporter.build(data, map, null, headers, true).entries();
        assertTrue(out.get(0).getTotp().startsWith("otpauth://totp/"));
        assertEquals("", out.get(1).getTotp());
        assertEquals("nota\nTOTP: isto não é uma chave", out.get(1).getNotes()); // nada perdido
    }
}
