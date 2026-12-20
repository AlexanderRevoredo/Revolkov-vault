package com.revolkov.vault.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Locale;

/**
 * Passa um arquivo (um backup .rvkv, já cifrado com a senha mestre) de uma
 * tela para uma câmera, em QR codes que se repetem em ciclo. Nenhuma rede:
 * nem internet, nem Wi-Fi, nem Bluetooth.
 *
 * Cada quadro é um texto:
 *
 *   RVQR1/<sessão>/<índice>/<total>/<sha>/<dados em base64>
 *
 * sessão = 8 hex aleatórios (quadros de outra transmissão são ignorados),
 * índice começa em 0, sha = os primeiros 16 hex do SHA-256 do arquivo
 * inteiro (confere a montagem no fim). A câmera pode perder quadros: eles
 * voltam no próximo ciclo, e a ordem de leitura não importa.
 *
 * O conteúdo continua cifrado (Argon2id + AES-GCM): quem filmar a tela não
 * abre nada sem a senha mestre.
 */
public final class QrTransfer {

    public static final String PREFIX = "RVQR1";
    /** Bytes do arquivo por quadro: ~1 KB vira um QR que câmeras comuns leem de longe. */
    public static final int DEFAULT_CHUNK = 700;
    /** Limite de quadros (≈ 45 MB com o tamanho padrão): protege a montagem. */
    public static final int MAX_FRAMES = 65_535;

    private QrTransfer() {
    }

    /** Os quadros, em ordem, para mostrar em ciclo. */
    public static List<String> encode(byte[] data, int chunkSize) {
        if (chunkSize < 16) {
            throw new IllegalArgumentException("chunk pequeno demais");
        }
        int total = Math.max(1, (data.length + chunkSize - 1) / chunkSize);
        if (total > MAX_FRAMES) {
            throw new IllegalArgumentException("arquivo grande demais para QR");
        }
        byte[] sid = new byte[4];
        new SecureRandom().nextBytes(sid);
        String session = Hex.lower(sid);
        String sha = shaPrefix(data);
        Base64.Encoder b64 = Base64.getEncoder();
        List<String> frames = new ArrayList<>(total);
        for (int i = 0; i < total; i++) {
            int from = i * chunkSize;
            int to = Math.min(data.length, from + chunkSize);
            String body = b64.encodeToString(Arrays.copyOfRange(data, from, to));
            frames.add(PREFIX + "/" + session + "/" + i + "/" + total + "/" + sha + "/" + body);
        }
        return frames;
    }

    static String shaPrefix(byte[] data) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(data);
            return Hex.lower(Arrays.copyOf(h, 8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** O arquivo montado não bate com o resumo dos quadros (leitura errada ou mistura). */
    public static final class CorruptTransferException extends Exception {
        CorruptTransferException() {
            super("transferência corrompida");
        }
    }

    /**
     * Junta os quadros lidos pela câmera, em qualquer ordem e com repetição.
     * Um quadro de outra sessão recomeça a montagem (a pessoa trocou de
     * transmissão no computador). Não é thread-safe.
     */
    public static final class Assembler {
        private String session;
        private String sha;
        private byte[][] parts;
        private int received;

        /**
         * Entrega um texto lido. Devolve false se não for um quadro válido
         * desta transmissão (outro QR qualquer é só ignorado).
         */
        public boolean accept(String text) {
            if (text == null || !text.startsWith(PREFIX + "/")) {
                return false;
            }
            String[] f = text.split("/", 6);
            if (f.length != 6) {
                return false;
            }
            int index;
            int total;
            byte[] body;
            try {
                index = Integer.parseInt(f[2]);
                total = Integer.parseInt(f[3]);
                body = Base64.getDecoder().decode(f[5].trim().getBytes(StandardCharsets.US_ASCII));
            } catch (IllegalArgumentException e) {
                return false;
            }
            if (total < 1 || total > MAX_FRAMES || index < 0 || index >= total
                    || !f[1].matches("[0-9a-f]{8}") || !f[4].matches("[0-9a-f]{16}")) {
                return false;
            }
            if (!f[1].equals(session) || parts == null || parts.length != total || !f[4].equals(sha)) {
                session = f[1];
                sha = f[4];
                parts = new byte[total][];
                received = 0;
            }
            if (parts[index] == null) {
                parts[index] = body;
                received++;
            }
            return true;
        }

        /** Esquece tudo (por exemplo, depois de uma montagem que não conferiu). */
        public void reset() {
            session = null;
            sha = null;
            parts = null;
            received = 0;
        }

        public int received() {
            return received;
        }

        /** Total de quadros da transmissão atual (0 antes do primeiro). */
        public int total() {
            return parts == null ? 0 : parts.length;
        }

        public boolean isComplete() {
            return parts != null && received == parts.length;
        }

        /** O arquivo inteiro, conferido pelo SHA-256. */
        public byte[] result() throws CorruptTransferException {
            if (!isComplete()) {
                throw new IllegalStateException("faltam quadros");
            }
            int size = 0;
            for (byte[] p : parts) {
                size += p.length;
            }
            byte[] out = new byte[size];
            int at = 0;
            for (byte[] p : parts) {
                System.arraycopy(p, 0, out, at, p.length);
                at += p.length;
            }
            if (!shaPrefix(out).equals(sha.toLowerCase(Locale.ROOT))) {
                throw new CorruptTransferException();
            }
            return out;
        }
    }
}
