package com.revolkov.vault.bridge;

import com.revolkov.vault.model.Json;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class NativeFramesTest {

    @Test
    void idaEVoltaComAcentosETamanhoLittleEndian() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        String msg = "{\"t\":\"ação ñ ✓\"}";
        NativeFrames.write(out, msg, 1024);
        byte[] bytes = out.toByteArray();
        int n = msg.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        assertArrayEquals(new byte[]{(byte) n, 0, 0, 0}, java.util.Arrays.copyOf(bytes, 4));

        ByteArrayInputStream in = new ByteArrayInputStream(bytes);
        assertEquals(msg, NativeFrames.read(in, 1024));
        assertNull(NativeFrames.read(in, 1024)); // fim limpo entre mensagens
    }

    @Test
    void tamanhoAcimaDoLimiteDerrubaSemAlocar() {
        byte[] huge = {(byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0x7F};
        assertThrows(NativeFrames.FrameTooLargeException.class,
                () -> NativeFrames.read(new ByteArrayInputStream(huge), 64 * 1024));
        byte[] negative = {(byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF};
        assertThrows(NativeFrames.FrameTooLargeException.class,
                () -> NativeFrames.read(new ByteArrayInputStream(negative), 64 * 1024));
        assertThrows(NativeFrames.FrameTooLargeException.class,
                () -> NativeFrames.write(new ByteArrayOutputStream(), "x".repeat(11), 10));
    }

    @Test
    void fimNoMeioDaMensagemEhErro() {
        byte[] cut = {10, 0, 0, 0, '{', '"'};
        assertThrows(EOFException.class, () -> NativeFrames.read(new ByteArrayInputStream(cut), 1024));
        byte[] cutHeader = {10, 0};
        assertThrows(EOFException.class, () -> NativeFrames.read(new ByteArrayInputStream(cutHeader), 1024));
    }

    @Test
    void jsonPlanoIdaEVolta() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("v", 1L);
        m.put("type", "status");
        m.put("ok", true);
        m.put("texto", "aspas \" e \\ e\nlinha");
        m.put("nada", null);
        assertEquals(m, Json.parseObject(Json.object(m)));
        assertThrows(IllegalArgumentException.class, () -> Json.object(Map.of("x", 1.5)));
        assertThrows(IllegalArgumentException.class, () -> Json.parseObject("{\"a\":1}lixo"));
    }
}
