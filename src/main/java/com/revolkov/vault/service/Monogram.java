package com.revolkov.vault.service;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Avatar genérico de uma credencial: iniciais + cor, calculados só a partir
 * do NOME do serviço. Nada de logotipo de terceiros, nada de rede: o mesmo
 * nome dá sempre o mesmo avatar (na lista, nos detalhes e depois de reiniciar).
 *
 * Regras das iniciais (1 a 3 letras, sempre maiúsculas):
 *   - várias palavras  -> primeira letra das duas primeiras ("Data Annotation" -> "DA");
 *   - sigla curta      -> a própria sigla, se tiver 2 ou 3 letras ("DIO", "HP");
 *   - uma palavra só   -> primeira letra + primeira CONSOANTE seguinte
 *                         ("DigaAI" -> "DG", "Netflix" -> "NT", "PayPal" -> "PP");
 *                         sem consoante, a segunda letra ("Ai" -> "AI").
 * A regra da consoante existe para que nomes que começam igual não caiam todos
 * no mesmo selo — "Data Annotation", "DigaAI" e "DIO" viram DA, DG e DIO.
 *
 * A cor sai de uma paleta própria, de tons moderados, todos com contraste de
 * pelo menos 4.5:1 contra o texto branco (ver o teste), então funciona igual
 * nos temas claro e escuro.
 */
public final class Monogram {

    /** Paleta própria: tons médios-escuros, nenhum ligado a marca alguma. */
    static final String[] PALETTE = {
            "#2f5fa8", // azul
            "#6a4bb0", // violeta
            "#1f6f66", // petróleo
            "#9a4a24", // terracota
            "#9b3a6c", // amora
            "#3d6b38", // musgo
            "#4a5a78", // ardósia
            "#7a5a12", // ocre
    };

    private Monogram() {
    }

    /** As iniciais do selo; "?" quando não há nenhuma letra ou número no nome. */
    public static String initials(String serviceName) {
        List<String> words = words(serviceName);
        if (words.isEmpty()) {
            return "?";
        }
        if (words.size() >= 2) {
            return (first(words.get(0)) + first(words.get(1))).toUpperCase(Locale.ROOT);
        }
        String word = words.get(0);
        if (word.length() <= 3 && word.length() >= 2 && word.equals(word.toUpperCase(Locale.ROOT))) {
            return word; // sigla curta: DIO, HP, BB
        }
        if (word.length() == 1) {
            return word.toUpperCase(Locale.ROOT);
        }
        String lower = word.toLowerCase(Locale.ROOT);
        for (int i = 1; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if (Character.isLetter(c) && "aeiouy".indexOf(c) < 0) {
                return ("" + lower.charAt(0) + c).toUpperCase(Locale.ROOT);
            }
        }
        return lower.substring(0, 2).toUpperCase(Locale.ROOT);
    }

    /** Cor de fundo do selo (hex "#rrggbb"), estável para o mesmo nome. */
    public static String color(String serviceName) {
        String key = normalize(serviceName == null ? "" : serviceName).toLowerCase(Locale.ROOT).strip();
        // String.hashCode é definido pela especificação do Java: mesmo valor em
        // qualquer máquina e em qualquer execução.
        return PALETTE[Math.floorMod(key.hashCode(), PALETTE.length)];
    }

    /** Palavras do nome, sem acentos, só letras e números. */
    private static List<String> words(String s) {
        List<String> out = new ArrayList<>();
        if (s == null) {
            return out;
        }
        for (String w : normalize(s).split("[^\\p{L}\\p{N}]+")) {
            if (!w.isEmpty()) {
                out.add(w);
            }
        }
        return out;
    }

    private static String first(String w) {
        return w.substring(0, 1);
    }

    private static String normalize(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
    }
}
