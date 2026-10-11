package com.revolkov.vault.service;

import com.revolkov.vault.model.PasswordEntry;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Exporta as credenciais para CSV SEM criptografia — para levar o cofre para
 * outro gerenciador. Usa o layout de colunas do Bitwarden, o formato CSV que
 * mais gerenciadores sabem importar (e que o próprio importador deste app
 * reconhece — ver VaultImporter):
 *
 *   folder,favorite,type,name,notes,fields,reprompt,login_uri,login_username,login_password,login_totp
 *
 *  - favorite: "1" nas favoritas, vazio nas demais;
 *  - type: "note" nas notas seguras (sem login_*), "login" nas credenciais;
 *  - fields: um "nome: valor" por linha (como o Bitwarden exporta): primeiro
 *    as etiquetas, como "tags: a, b" (o Bitwarden não tem etiquetas), depois
 *    cada campo personalizado. Ocultos saem com o valor também — o arquivo
 *    inteiro já é sem criptografia;
 *  - login_totp: o link otpauth:// do código 2FA, se houver;
 *  - folder e reprompt ficam vazios.
 *
 * Os valores saem EXATAMENTE como estão no cofre (nada é cortado nem
 * "protegido"): uma senha que começa com "=" continua começando com "=".
 * Todo campo vai entre aspas (aspas internas dobradas), linhas em CRLF, UTF-8
 * com BOM — sem o BOM, o Excel mostra acentos quebrados.
 *
 * Só credenciais ATIVAS: a lixeira e o histórico de senhas não saem.
 */
public final class CsvExporter {

    static final List<String> HEADER = List.of("folder", "favorite", "type", "name", "notes", "fields",
            "reprompt", "login_uri", "login_username", "login_password", "login_totp");

    private CsvExporter() {
    }

    public static String toCsv(List<PasswordEntry> entries) {
        StringBuilder sb = new StringBuilder("﻿");
        row(sb, HEADER);
        for (PasswordEntry e : entries) {
            if (e.isTrashed()) {
                continue;
            }
            row(sb, List.of("", e.isFavorite() ? "1" : "", e.isNote() ? "note" : "login", e.getService(), e.getNotes(),
                    fieldsCell(e),
                    "", e.getUrl(), e.getAccount(), e.getPassword(), e.getTotp()));
        }
        return sb.toString();
    }

    public static byte[] toCsvBytes(List<PasswordEntry> entries) {
        return toCsv(entries).getBytes(StandardCharsets.UTF_8);
    }

    private static String fieldsCell(PasswordEntry e) {
        List<String> lines = new java.util.ArrayList<>();
        if (!e.getTags().isEmpty()) {
            lines.add(TAGS_FIELD + ": " + String.join(", ", e.getTags()));
        }
        for (com.revolkov.vault.model.CustomField f : e.getFields()) {
            lines.add(f.name() + ": " + f.value());
        }
        return String.join("\n", lines);
    }

    /** Nome da "linha de etiquetas" na coluna fields. */
    static final String TAGS_FIELD = "tags";

    private static void row(StringBuilder sb, List<String> cells) {
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append('"').append(cells.get(i).replace("\"", "\"\"")).append('"');
        }
        sb.append("\r\n");
    }
}
