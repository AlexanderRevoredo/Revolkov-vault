package com.revolkov.vault.service;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

class QrTransferTest {

    private static byte[] data(int size) {
        byte[] b = new byte[size];
        new Random(42).nextBytes(b);
        return b;
    }

    @Test
    void roundTripInAnyOrderWithRepeats() throws Exception {
        byte[] original = data(5_000);
        List<String> frames = new ArrayList<>(QrTransfer.encode(original, 700));
        assertEquals(8, frames.size());
        List<String> seen = new ArrayList<>(frames);
        seen.addAll(frames.subList(0, 3)); // repetidos, como no ciclo da tela
        Collections.shuffle(seen, new Random(7));
        QrTransfer.Assembler a = new QrTransfer.Assembler();
        for (String f : seen) {
            assertTrue(a.accept(f));
        }
        assertTrue(a.isComplete());
        assertEquals(8, a.received());
        assertArrayEquals(original, a.result());
    }

    @Test
    void emptyAndTinyFilesStillMakeOneFrame() throws Exception {
        for (byte[] original : new byte[][] {new byte[0], data(10)}) {
            List<String> frames = QrTransfer.encode(original, 700);
            assertEquals(1, frames.size());
            QrTransfer.Assembler a = new QrTransfer.Assembler();
            a.accept(frames.get(0));
            assertArrayEquals(original, a.result());
        }
    }

    @Test
    void missingFramesMeanNotComplete() {
        List<String> frames = QrTransfer.encode(data(2_000), 700);
        QrTransfer.Assembler a = new QrTransfer.Assembler();
        a.accept(frames.get(0));
        a.accept(frames.get(2));
        assertFalse(a.isComplete());
        assertEquals(2, a.received());
        assertEquals(3, a.total());
        assertThrows(IllegalStateException.class, a::result);
    }

    @Test
    void anotherSessionRestartsAssembly() {
        QrTransfer.Assembler a = new QrTransfer.Assembler();
        a.accept(QrTransfer.encode(data(2_000), 700).get(0));
        List<String> second = QrTransfer.encode(data(3_000), 700);
        a.accept(second.get(1));
        assertEquals(1, a.received());
        assertEquals(second.size(), a.total());
    }

    @Test
    void tamperedFrameIsCaughtByTheChecksum() {
        List<String> frames = QrTransfer.encode(data(1_400), 700);
        String f = frames.get(1);
        int cut = f.lastIndexOf('/') + 1;
        char c = f.charAt(cut);
        String tampered = f.substring(0, cut) + (c == 'A' ? 'B' : 'A') + f.substring(cut + 1);
        QrTransfer.Assembler a = new QrTransfer.Assembler();
        a.accept(frames.get(0));
        a.accept(tampered);
        assertThrows(QrTransfer.CorruptTransferException.class, a::result);
    }

    @Test
    void ignoresOtherQrCodesAndGarbage() {
        QrTransfer.Assembler a = new QrTransfer.Assembler();
        assertFalse(a.accept("https://example.com"));
        assertFalse(a.accept("RVQR1/zzzz/0/1/x/AAAA"));
        assertFalse(a.accept("RVQR1/0011aabb/5/3/0011223344556677/AAAA"));
        assertFalse(a.accept("RVQR1/0011aabb/0/1/0011223344556677/%%%"));
        assertFalse(a.accept(null));
        assertEquals(0, a.total());
    }
}
