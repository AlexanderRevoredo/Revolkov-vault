package com.revolkov.vault.service;

import java.util.List;

/**
 * Lembra qual senha o app colocou na área de transferência, para decidir se
 * ela pode ser apagada (no prazo, ao bloquear ou ao sair).
 *
 * A regra é uma só: só apaga se o conteúdo ATUAL ainda for exatamente o que
 * o app copiou. Se o usuário copiou outra coisa depois (mesmo de outro
 * programa), essa cópia alheia nunca é apagada. Não depende de JavaFX — a
 * tela lê a área de transferência e pergunta aqui.
 */
public final class ClipboardGuard {

    /** Prazos oferecidos em Configurações, em segundos. */
    public static final List<Integer> DELAY_OPTIONS_SECONDS = List.of(30, 60, 120, 300);
    public static final int DEFAULT_DELAY_SECONDS = 60;

    private String owned;

    /** Uma senha acabou de ser copiada pelo app. */
    public void remember(String value) {
        owned = value;
    }

    /** true se o conteúdo atual da área de transferência ainda é o que o app copiou. */
    public boolean shouldClear(String currentClipboardText) {
        return owned != null && owned.equals(currentClipboardText);
    }

    /** Esquece a senha copiada (depois de limpar, ou quando ela já foi substituída). */
    public void forget() {
        owned = null;
    }

    public boolean isHoldingCopy() {
        return owned != null;
    }

    /** Valor fora da lista (arquivo editado à mão, versão antiga) cai no padrão. */
    public static int sanitizeDelay(int seconds) {
        return DELAY_OPTIONS_SECONDS.contains(seconds) ? seconds : DEFAULT_DELAY_SECONDS;
    }
}
