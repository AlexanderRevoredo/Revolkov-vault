package com.revolkov.vault.service;

import com.revolkov.vault.model.PasswordEntry;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * O que precisa de atenção no cofre e dá para saber SEM internet: senhas
 * reutilizadas em mais de uma credencial e senhas fracas (pelo
 * PasswordStrengthEvaluator). Calculado na hora a partir das credenciais —
 * nada é gravado, então nunca fica desatualizado. (Vazadas vêm do resumo da
 * verificação, LeakCheckSummary, porque dependem da consulta à internet.)
 */
public final class SecurityReport {

    /** Até este nível (inclusive) a senha entra na lista de fracas. */
    static final PasswordStrengthEvaluator.Level WEAK_UP_TO = PasswordStrengthEvaluator.Level.WEAK;

    private static final Comparator<PasswordEntry> BY_NAME =
            Comparator.comparing((PasswordEntry e) -> e.getService().toLowerCase(Locale.ROOT))
                    .thenComparing(e -> e.getAccount().toLowerCase(Locale.ROOT));

    private SecurityReport() {
    }

    /**
     * Grupos de credenciais que usam exatamente a MESMA senha (2 ou mais por
     * grupo), cada grupo em ordem alfabética, grupos maiores primeiro. Senha
     * vazia não conta (não é uma senha "reutilizada", é ausência de senha).
     */
    public static List<List<PasswordEntry>> reused(List<PasswordEntry> entries) {
        Map<String, List<PasswordEntry>> byPassword = new LinkedHashMap<>();
        for (PasswordEntry e : entries) {
            if (!e.isNote() && !e.getPassword().isEmpty()) { // nota segura não tem senha
                byPassword.computeIfAbsent(e.getPassword(), k -> new ArrayList<>()).add(e);
            }
        }
        List<List<PasswordEntry>> groups = new ArrayList<>();
        for (List<PasswordEntry> g : byPassword.values()) {
            if (g.size() > 1) {
                g.sort(BY_NAME);
                groups.add(List.copyOf(g));
            }
        }
        groups.sort(Comparator.comparing((List<PasswordEntry> g) -> -g.size())
                .thenComparing(g -> g.get(0), BY_NAME));
        return groups;
    }

    /** Credenciais com senha fraca ou muito fraca (inclui vazia), em ordem alfabética. */
    public static List<PasswordEntry> weak(List<PasswordEntry> entries, PasswordStrengthEvaluator evaluator) {
        return entries.stream()
                .filter(e -> !e.isNote())
                .filter(e -> evaluator.evaluate(e.getPassword()).level().compareTo(WEAK_UP_TO) <= 0)
                .sorted(BY_NAME)
                .toList();
    }
}
