package com.revolkov.vault.service;

/**
 * Regras para ESCOLHER uma senha mestre nova (primeira execução, conclusão
 * de uma recuperação, troca de senha). Não vale para abrir um cofre: quem já
 * tem uma senha curta continua entrando normalmente — a regra só impede de
 * criar uma senha fraca daqui em diante.
 */
public final class MasterPasswordPolicy {

    public static final int MIN_LENGTH = 12;

    public enum Verdict { OK, EMPTY, TOO_SHORT, COMMON, TOO_WEAK }

    private static final PasswordStrengthEvaluator EVALUATOR = new PasswordStrengthEvaluator();

    private MasterPasswordPolicy() {
    }

    public static Verdict check(String candidate) {
        if (candidate == null || candidate.isBlank()) {
            return Verdict.EMPTY;
        }
        if (candidate.codePointCount(0, candidate.length()) < MIN_LENGTH) {
            return Verdict.TOO_SHORT;
        }
        PasswordStrengthEvaluator.Result result = EVALUATOR.evaluate(candidate);
        if (result.common()) {
            return Verdict.COMMON;
        }
        if (result.level().compareTo(PasswordStrengthEvaluator.Level.FAIR) < 0) {
            return Verdict.TOO_WEAK;
        }
        return Verdict.OK;
    }
}
