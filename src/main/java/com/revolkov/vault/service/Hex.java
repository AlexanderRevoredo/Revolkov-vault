package com.revolkov.vault.service;

/**
 * Bytes em hexadecimal. Só existe no app Android: o desktop usa
 * java.util.HexFormat, que o Android só tem a partir da versão 14. A saída é
 * a mesma (minúsculas, sem separador), então os resumos gravados no cofre
 * (BackupRecord, LeakCheckSummary) continuam iguais nos dois apps.
 */
final class Hex {

    private static final char[] LOWER = "0123456789abcdef".toCharArray();

    private Hex() {
    }

    static String lower(byte[] bytes) {
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            out[2 * i] = LOWER[(bytes[i] >> 4) & 0xF];
            out[2 * i + 1] = LOWER[bytes[i] & 0xF];
        }
        return new String(out);
    }

    static String upper(byte[] bytes) {
        return lower(bytes).toUpperCase(java.util.Locale.ROOT);
    }
}
