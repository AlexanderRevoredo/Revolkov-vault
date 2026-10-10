package com.revolkov.vault.service;

import java.util.ArrayList;
import java.util.List;

/**
 * Leitor de CSV no estilo RFC 4180 — o suficiente para os arquivos que os
 * gerenciadores de senha exportam (Bitwarden, KeePassXC, 1Password, LastPass,
 * Proton Pass, Chrome, Firefox...).
 *
 * Cobre o que um {@code split(",")} ingênuo quebraria:
 *   - campos entre aspas com vírgula, quebra de linha (\n, \r\n) ou aspas
 *     duplicadas ("" = uma aspa literal) dentro;
 *   - BOM no começo do arquivo;
 *   - linhas terminadas em \n ou \r\n;
 *   - uma última linha sem quebra no fim.
 *
 * NÃO tenta adivinhar o separador (assume vírgula) nem a codificação — quem
 * chama decide o Charset ao ler os bytes.
 */
public final class CsvParser {

    private CsvParser() {
    }

    /** Devolve as linhas do CSV, cada uma como lista de campos já "desaspados". */
    public static List<List<String>> parse(String text) {
        List<List<String>> rows = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return rows;
        }
        if (text.charAt(0) == '﻿') { // BOM
            text = text.substring(1);
        }

        List<String> current = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean inQuotes = false;
        int i = 0;
        int n = text.length();

        while (i < n) {
            char c = text.charAt(i);

            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < n && text.charAt(i + 1) == '"') {
                        field.append('"'); // "" -> aspa literal
                        i += 2;
                    } else {
                        inQuotes = false;
                        i++;
                    }
                } else {
                    field.append(c);
                    i++;
                }
                continue;
            }

            switch (c) {
                case '"' -> {
                    inQuotes = true;
                    i++;
                }
                case ',' -> {
                    current.add(field.toString());
                    field.setLength(0);
                    i++;
                }
                case '\r' -> {
                    // fim de linha \r\n ou \r sozinho
                    current.add(field.toString());
                    field.setLength(0);
                    rows.add(current);
                    current = new ArrayList<>();
                    i += (i + 1 < n && text.charAt(i + 1) == '\n') ? 2 : 1;
                }
                case '\n' -> {
                    current.add(field.toString());
                    field.setLength(0);
                    rows.add(current);
                    current = new ArrayList<>();
                    i++;
                }
                default -> {
                    field.append(c);
                    i++;
                }
            }
        }

        // Último campo/linha (arquivo sem quebra final). Ignora uma linha
        // completamente vazia no fim (comum quando o arquivo termina em \n).
        if (field.length() > 0 || !current.isEmpty()) {
            current.add(field.toString());
            rows.add(current);
        }
        return rows;
    }
}
