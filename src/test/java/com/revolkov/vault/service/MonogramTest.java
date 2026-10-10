package com.revolkov.vault.service;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MonogramTest {

    @Test
    void nomesQueComecamIgualNaoCaemNoMesmoSelo() {
        List<String> nomes = List.of("Data Annotation", "DigaAI", "DIO");
        Set<String> selos = nomes.stream().map(Monogram::initials).collect(Collectors.toSet());
        assertEquals(3, selos.size(), "selos: " + selos);
        assertEquals("DA", Monogram.initials("Data Annotation"));
        assertEquals("DG", Monogram.initials("DigaAI"));
        assertEquals("DIO", Monogram.initials("DIO"));
    }

    @Test
    void regrasDasIniciais() {
        assertEquals("NT", Monogram.initials("Netflix"));
        assertEquals("PP", Monogram.initials("PayPal"));
        assertEquals("YT", Monogram.initials("YouTube"));
        assertEquals("CD", Monogram.initials("Conta de energia"));
        assertEquals("BB", Monogram.initials("BB"));
        assertEquals("FP", Monogram.initials("FIAP"));
        assertEquals("AI", Monogram.initials("Ai"));
        assertEquals("X", Monogram.initials("x"));
        assertEquals("EC", Monogram.initials("  éclair   café "));
        assertEquals("?", Monogram.initials(""));
        assertEquals("?", Monogram.initials(null));
        assertEquals("?", Monogram.initials("—"));
    }

    @Test
    void seloTemDeUmaATresLetrasMaiusculas() {
        for (String n : List.of("a", "Banco do Brasil", "steam", "gov.br", "123 milhas", "Ação Social", "ZZZZZZ")) {
            String s = Monogram.initials(n);
            assertTrue(s.length() >= 1 && s.length() <= 3, n + " -> " + s);
            assertEquals(s.toUpperCase(), s, n);
        }
    }

    @Test
    void corEhEstavelEIgnoraCaixaEAcento() {
        assertEquals(Monogram.color("Netflix"), Monogram.color("Netflix"));
        assertEquals(Monogram.color("netflix"), Monogram.color("NETFLIX"));
        assertEquals(Monogram.color("Ação"), Monogram.color("acao"));
    }

    /** Texto branco do selo precisa de contraste ≥ 4.5:1 (WCAG AA) com cada cor. */
    @Test
    void paletaTemContrasteComTextoBranco() {
        for (String hex : Monogram.PALETTE) {
            double ratio = (1.0 + 0.05) / (luminance(hex) + 0.05);
            assertTrue(ratio >= 4.5, hex + " contraste " + ratio);
        }
    }

    private static double luminance(String hex) {
        int rgb = Integer.parseInt(hex.substring(1), 16);
        double r = channel((rgb >> 16) & 0xff), g = channel((rgb >> 8) & 0xff), b = channel(rgb & 0xff);
        return 0.2126 * r + 0.7152 * g + 0.0722 * b;
    }

    private static double channel(int c) {
        double s = c / 255.0;
        return s <= 0.03928 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
    }
}
