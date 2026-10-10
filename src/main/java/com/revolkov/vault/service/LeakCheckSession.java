package com.revolkov.vault.service;

/**
 * Controla as verificações de vazamento em segundo plano: no máximo uma por
 * vez, e resultado de uma sessão já bloqueada é descartado.
 *
 * Cada verificação recebe um "ingresso" com a geração atual. Bloquear o
 * cofre avança a geração; quando a thread de uma verificação antiga termina,
 * finish() devolve false e a tela não aplica nada (os objetos daquela lista
 * nem existem mais, e o resultado mostraria nomes de serviços com o cofre
 * trancado). Não depende de JavaFX: a tela chama tudo da thread de interface.
 */
public final class LeakCheckSession {

    /** Ingresso de uma verificação; NONE = não começou (outra já está rodando). */
    public static final long NONE = -1;

    private long generation;
    private boolean running;

    /** Começa uma verificação. Devolve NONE se já há uma em andamento nesta sessão. */
    public long tryStart() {
        if (running) {
            return NONE;
        }
        running = true;
        return generation;
    }

    /**
     * A verificação do ingresso terminou (com ou sem erro). Devolve true se o
     * resultado deve ser aplicado — ou seja, se o cofre não foi bloqueado
     * desde que ela começou.
     */
    public boolean finish(long ticket) {
        if (ticket != generation) {
            return false; // sessão antiga: não mexe no "running" da sessão atual
        }
        running = false;
        return true;
    }

    /** Cofre bloqueado: tudo que estiver rodando vira resultado descartável. */
    public void invalidate() {
        generation++;
        running = false;
    }

    public boolean isRunning() {
        return running;
    }
}
