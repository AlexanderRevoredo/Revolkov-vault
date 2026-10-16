package com.revolkov.vault.bridge;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Enquadramento do Native Messaging, usado nos dois trechos (navegador ↔
 * relé e relé ↔ app): 4 bytes com o tamanho (little-endian, como o
 * navegador manda no Windows) seguidos da mensagem JSON em UTF-8.
 *
 * Toda leitura tem um teto (ver BridgeConfig.MAX_MESSAGE_BYTES): um tamanho
 * absurdo é tratado como protocolo quebrado, e quem chamou derruba a
 * conexão. Assim ninguém faz o app alocar memória à vontade.
 */
public final class NativeFrames {

    private NativeFrames() {
    }

    /** Mensagem maior que o permitido (ou tamanho negativo): a conexão deve cair. */
    public static final class FrameTooLargeException extends IOException {
        public FrameTooLargeException(long size) {
            super("mensagem de " + size + " bytes passa do limite");
        }
    }

    /**
     * Lê uma mensagem. null = o outro lado fechou certinho, entre mensagens.
     * Fechar NO MEIO de uma mensagem é EOFException.
     */
    public static String read(InputStream in, int maxBytes) throws IOException {
        byte[] header = new byte[4];
        int first = in.read();
        if (first < 0) {
            return null;
        }
        header[0] = (byte) first;
        readFully(in, header, 1, 3);
        long size = (header[0] & 0xFFL) | (header[1] & 0xFFL) << 8 | (header[2] & 0xFFL) << 16 | (header[3] & 0xFFL) << 24;
        if (size > maxBytes) {
            throw new FrameTooLargeException(size);
        }
        byte[] body = new byte[(int) size];
        readFully(in, body, 0, body.length);
        return new String(body, StandardCharsets.UTF_8);
    }

    /** Grava uma mensagem e esvazia o buffer (o outro lado espera por ela). */
    public static void write(OutputStream out, String json, int maxBytes) throws IOException {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        if (body.length > maxBytes) {
            throw new FrameTooLargeException(body.length);
        }
        int n = body.length;
        out.write(new byte[]{(byte) n, (byte) (n >>> 8), (byte) (n >>> 16), (byte) (n >>> 24)});
        out.write(body);
        out.flush();
    }

    private static void readFully(InputStream in, byte[] buf, int off, int len) throws IOException {
        while (len > 0) {
            int r = in.read(buf, off, len);
            if (r < 0) {
                throw new EOFException("conexão fechada no meio de uma mensagem");
            }
            off += r;
            len -= r;
        }
    }
}
