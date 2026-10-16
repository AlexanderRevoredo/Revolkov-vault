package com.revolkov.vault.model;

import java.util.Map;

/**
 * Porta pública para o JSON mínimo do cofre (ver EntryJson), usada também
 * pelas mensagens da integração com o navegador. Só objetos planos: texto,
 * número inteiro, true/false/null. Listas e objetos aninhados chegam como
 * texto cru ({@link #isRaw}) e não são interpretados.
 */
public final class Json {

    private Json() {
    }

    /** Lê um objeto plano; lança IllegalArgumentException se não for JSON válido. */
    public static Map<String, Object> parseObject(String text) {
        return EntryJson.parseObject(text);
    }

    /** true = o valor era uma lista ou objeto (guardado cru, sem interpretar). */
    public static boolean isRaw(Object value) {
        return value instanceof EntryJson.Raw;
    }

    /**
     * Escreve um objeto. Valores aceitos: String, Long/Integer, Boolean, null
     * e, para respostas com vários itens, List de objetos (Map) desses mesmos tipos.
     */
    public static String object(Map<String, ?> fields) {
        StringBuilder sb = new StringBuilder("{");
        for (Map.Entry<String, ?> f : fields.entrySet()) {
            if (sb.length() > 1) {
                sb.append(',');
            }
            sb.append(EntryJson.quote(f.getKey())).append(':');
            value(sb, f.getValue());
        }
        return sb.append('}').toString();
    }

    private static void value(StringBuilder sb, Object v) {
        if (v == null) {
            sb.append("null");
        } else if (v instanceof String s) {
            sb.append(EntryJson.quote(s));
        } else if (v instanceof Long || v instanceof Integer || v instanceof Boolean) {
            sb.append(v);
        } else if (v instanceof java.util.List<?> list) {
            sb.append('[');
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                if (list.get(i) instanceof String str) {
                    sb.append(EntryJson.quote(str));
                    continue;
                }
                if (!(list.get(i) instanceof Map<?, ?> m)) {
                    throw new IllegalArgumentException("lista só de objetos ou textos");
                }
                @SuppressWarnings("unchecked")
                Map<String, ?> item = (Map<String, ?>) m;
                sb.append(object(item));
            }
            sb.append(']');
        } else {
            throw new IllegalArgumentException("tipo não suportado: " + v.getClass().getSimpleName());
        }
    }
}
