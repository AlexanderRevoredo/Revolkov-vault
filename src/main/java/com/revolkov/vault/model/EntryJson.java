package com.revolkov.vault.model;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * JSON mínimo, escrito à mão, só para UMA linha de credencial (formato v3 —
 * ver PasswordEntry.toJsonLine). Sem biblioteca: menos dependência dentro de
 * um cofre de senhas, e a estrutura é pequena e fixa.
 *
 * Suporta o necessário: um objeto plano cujos valores são texto, número,
 * true/false/null — e, para não perder dados, guarda QUALQUER outro valor
 * (lista, objeto) como texto JSON cru, que é regravado igual. Assim um campo
 * que uma versão futura do app acrescente (ex.: histórico de senhas) não some
 * se uma versão mais antiga abrir e salvar o cofre.
 *
 * A saída nunca contém quebra de linha: todo controle vira escape (\n, \r,
 * \t, \u0000...). É o que permite "uma credencial por linha".
 */
final class EntryJson {

    private EntryJson() {
    }

    // ------------------------------------------------------------------
    // Escrita
    // ------------------------------------------------------------------

    static String quote(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 2).append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                default -> {
                    if (c < 0x20 || c == 0x2028 || c == 0x2029) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.append('"').toString();
    }

    // ------------------------------------------------------------------
    // Leitura
    // ------------------------------------------------------------------

    /**
     * Lê um objeto JSON plano. Devolve, para cada chave, o valor já
     * decodificado (String, Long, Boolean, ou null) — ou, para listas e
     * objetos, um {@link Raw} com o texto JSON original.
     */
    static Map<String, Object> parseObject(String text) {
        Parser p = new Parser(text);
        p.skipWs();
        Map<String, Object> out = p.object();
        p.skipWs();
        if (!p.atEnd()) {
            throw p.error("conteúdo depois do fim do objeto");
        }
        return out;
    }

    /**
     * Lê uma lista de objetos planos, ex.: o campo "history". Qualquer outro
     * tipo de item é recusado.
     */
    static List<Map<String, Object>> parseObjectArray(String text) {
        Parser p = new Parser(text);
        p.skipWs();
        p.expect('[');
        List<Map<String, Object>> out = new ArrayList<>();
        p.skipWs();
        if (p.peek() == ']') {
            p.i++;
        } else {
            while (true) {
                p.skipWs();
                out.add(p.object());
                p.skipWs();
                if (p.peek() == ',') {
                    p.i++;
                } else {
                    p.expect(']');
                    break;
                }
            }
        }
        p.skipWs();
        if (!p.atEnd()) {
            throw p.error("conteúdo depois do fim da lista");
        }
        return out;
    }

    /** Lê uma lista de textos, ex.: o campo "tags". Qualquer outro tipo de item é recusado. */
    static List<String> parseStringArray(String text) {
        Parser p = new Parser(text);
        p.skipWs();
        p.expect('[');
        List<String> out = new ArrayList<>();
        p.skipWs();
        if (p.peek() == ']') {
            p.i++;
        } else {
            while (true) {
                p.skipWs();
                out.add(p.string());
                p.skipWs();
                if (p.peek() == ',') {
                    p.i++;
                } else {
                    p.expect(']');
                    break;
                }
            }
        }
        p.skipWs();
        if (!p.atEnd()) {
            throw p.error("conteúdo depois do fim da lista");
        }
        return out;
    }

    /** Valor JSON guardado como texto cru (lista ou objeto). */
    record Raw(String json) {
    }

    private static final class Parser {
        private final String s;
        private int i;

        Parser(String s) {
            this.s = s;
        }

        boolean atEnd() {
            return i >= s.length();
        }

        IllegalArgumentException error(String what) {
            return new IllegalArgumentException("JSON inválido na posição " + i + ": " + what);
        }

        void skipWs() {
            while (i < s.length() && (s.charAt(i) == ' ' || s.charAt(i) == '\t' || s.charAt(i) == '\r' || s.charAt(i) == '\n')) {
                i++;
            }
        }

        char peek() {
            if (atEnd()) {
                throw error("fim inesperado");
            }
            return s.charAt(i);
        }

        void expect(char c) {
            if (peek() != c) {
                throw error("esperava '" + c + "'");
            }
            i++;
        }

        Map<String, Object> object() {
            expect('{');
            Map<String, Object> out = new LinkedHashMap<>();
            skipWs();
            if (peek() == '}') {
                i++;
                return out;
            }
            while (true) {
                skipWs();
                String key = string();
                skipWs();
                expect(':');
                skipWs();
                if (out.containsKey(key)) {
                    throw error("chave repetida: " + key);
                }
                out.put(key, value());
                skipWs();
                if (peek() == ',') {
                    i++;
                } else {
                    expect('}');
                    return out;
                }
            }
        }

        Object value() {
            char c = peek();
            if (c == '"') {
                return string();
            }
            if (c == '{' || c == '[') {
                int start = i;
                skipComposite();
                return new Raw(s.substring(start, i));
            }
            if (s.startsWith("true", i)) {
                i += 4;
                return Boolean.TRUE;
            }
            if (s.startsWith("false", i)) {
                i += 5;
                return Boolean.FALSE;
            }
            if (s.startsWith("null", i)) {
                i += 4;
                return null;
            }
            return number();
        }

        /** Pula uma lista ou objeto inteiro (respeitando textos), para guardá-lo cru. */
        void skipComposite() {
            int depth = 0;
            do {
                char c = peek();
                if (c == '"') {
                    string();
                    continue;
                }
                if (c == '{' || c == '[') {
                    depth++;
                } else if (c == '}' || c == ']') {
                    depth--;
                }
                i++;
            } while (depth > 0);
        }

        Long number() {
            int start = i;
            if (peek() == '-') {
                i++;
            }
            while (i < s.length() && Character.isDigit(s.charAt(i))) {
                i++;
            }
            if (start == i || (i == start + 1 && s.charAt(start) == '-')) {
                throw error("valor inválido");
            }
            if (i < s.length() && (s.charAt(i) == '.' || s.charAt(i) == 'e' || s.charAt(i) == 'E')) {
                throw error("número decimal não é usado neste formato");
            }
            try {
                return Long.parseLong(s.substring(start, i));
            } catch (NumberFormatException e) {
                throw error("número fora do limite");
            }
        }

        String string() {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (true) {
                char c = peek();
                i++;
                if (c == '"') {
                    return sb.toString();
                }
                if (c < 0x20) {
                    throw error("caractere de controle sem escape");
                }
                if (c != '\\') {
                    sb.append(c);
                    continue;
                }
                char e = peek();
                i++;
                switch (e) {
                    case '"' -> sb.append('"');
                    case '\\' -> sb.append('\\');
                    case '/' -> sb.append('/');
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    case 'b' -> sb.append('\b');
                    case 'f' -> sb.append('\f');
                    case 'u' -> {
                        if (i + 4 > s.length()) {
                            throw error("escape \\u incompleto");
                        }
                        try {
                            sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                        } catch (NumberFormatException ex) {
                            throw error("escape \\u inválido");
                        }
                        i += 4;
                    }
                    default -> throw error("escape desconhecido \\" + e);
                }
            }
        }
    }
}
