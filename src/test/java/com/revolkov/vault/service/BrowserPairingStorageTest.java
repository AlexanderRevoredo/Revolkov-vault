package com.revolkov.vault.service;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pareamentos de extensão guardados dentro do cofre cifrado. */
class BrowserPairingStorageTest extends VaultTestSupport {

    private static final char[] PW = "Teste-Pareamento-123!".toCharArray();

    static BrowserPairing pairing(String id, String browser) {
        byte[] key = new byte[32];
        key[0] = (byte) id.length();
        return new BrowserPairing(id, browser, "firefox".equals(browser) ? "revolkov-vault@revolkov.app"
                : "nkocffcbolcbcnchedccnkgmgogcalij", "Firefox · Windows", 1_760_000_000_000L, key);
    }

    @Test
    void gravaReabreEPreservaCredenciaisEOutrosMetadados() throws Exception {
        PasswordStorage s = PasswordStorage.createNew(PW);
        s.saveAll(someEntries(3));
        s.saveLeakCheckSummary(LeakCheckSummary.of(1_760_000_000_000L, 3, List.of()));
        List<BrowserPairing> two = List.of(pairing("aaaaaaaaaaaaaaaaaaaaaaaa", "firefox"), pairing("bbbbbbbbbbbbbbbbbbbbbbbbbb", "chromium"));
        s.saveBrowserPairings(two);

        PasswordStorage reopened = PasswordStorage.unlock(PW);
        assertEquals(two, reopened.browserPairings());
        assertSameEntries(someEntries(3), reopened.loadAll());
        assertTrue(reopened.leakCheckSummary().isPresent());

        reopened.saveAll(someEntries(4)); // salvar credenciais não apaga pareamentos
        assertEquals(two, PasswordStorage.unlock(PW).browserPairings());

        reopened.saveBrowserPairings(List.of(two.get(1)));
        assertEquals(List.of(two.get(1)), PasswordStorage.unlock(PW).browserPairings());
        reopened.saveBrowserPairings(List.of());
        assertTrue(PasswordStorage.unlock(PW).browserPairings().isEmpty());
        assertSameEntries(someEntries(4), PasswordStorage.unlock(PW).loadAll());
    }

    @Test
    void fixtureAntigaNaoTemPareamento() throws Exception {
        Files.write(vaultFile(), fixture("v2-com-frase.dat"));
        assertTrue(PasswordStorage.unlock(FIXTURE_PASSWORD_2.toCharArray()).browserPairings().isEmpty());
    }

    @Test
    void chaveNaoApareceNoTextoNemNoArquivo() throws Exception {
        BrowserPairing p = pairing("cccccccccccccccccccccccc", "firefox");
        assertFalse(p.toString().contains(java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(p.key())));
        PasswordStorage s = PasswordStorage.createNew(PW);
        s.saveBrowserPairings(List.of(p));
        String onDisk = new String(Files.readAllBytes(vaultFile()), java.nio.charset.StandardCharsets.ISO_8859_1);
        assertFalse(onDisk.contains("bridge|")); // está cifrado, não em texto
    }

    @Test
    void linhaRoundTripERejeitaLixoSemQuebrarOCofre() {
        BrowserPairing p = pairing("dddddddddddddddddddddddd", "chromium");
        assertEquals(Optional.of(p), BrowserPairing.fromLine(p.toLine()));
        String prefix = BrowserPairing.LINE_PREFIX;
        for (String bad : new String[]{
                prefix + "2|dddddddddddddddddddddddd|chromium|x|eA|1|" + "A".repeat(43),     // versão futura
                prefix + "1|curto|chromium|x|eA|1|" + "A".repeat(43),                         // id curto
                prefix + "1|dddddddddddddddddddddddd|safari|x|eA|1|" + "A".repeat(43),        // navegador desconhecido
                prefix + "1|dddddddddddddddddddddddd|chromium|x|eA|1|AAAA",                   // chave curta
                prefix + "1|dddddddddddddddddddddddd|chromium|x|eA|abc|" + "A".repeat(43),    // data inválida
                prefix + "1|dddddddddddddddddddddddd|chromium|x|eA|1",                        // campo faltando
        }) {
            assertEquals(Optional.empty(), BrowserPairing.fromLine(bad), bad);
        }
    }

    @Test
    void nomeVemLimpoELimitado() {
        assertEquals("Firefox Windows", BrowserPairing.cleanLabel("Firefox\n‮Windows\u0000"));
        assertEquals(60, BrowserPairing.cleanLabel("x".repeat(500)).length());
        assertEquals("?", BrowserPairing.cleanLabel("   "));
    }

    @Test
    void maisQueOLimiteEhRecusado() throws Exception {
        PasswordStorage s = PasswordStorage.createNew(PW);
        List<BrowserPairing> many = java.util.stream.IntStream.range(0, BrowserPairing.MAX_PAIRINGS + 1)
                .mapToObj(i -> pairing(("p" + i + "-").repeat(8).substring(0, 20), "firefox")).toList();
        assertThrows(IllegalArgumentException.class, () -> s.saveBrowserPairings(many));
        assertTrue(s.browserPairings().isEmpty());
    }
}
