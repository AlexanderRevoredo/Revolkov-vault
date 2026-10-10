package com.revolkov.vault.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Uma verificação de vazamentos por vez; resultado de antes de um bloqueio é descartado. */
class LeakCheckSessionTest {

    @Test
    void naoDeixaRodarDuasAoMesmoTempo() {
        LeakCheckSession session = new LeakCheckSession();
        long ticket = session.tryStart();
        assertNotEquals(LeakCheckSession.NONE, ticket);
        assertTrue(session.isRunning());
        assertEquals(LeakCheckSession.NONE, session.tryStart());

        assertTrue(session.finish(ticket));
        assertFalse(session.isRunning());
        assertNotEquals(LeakCheckSession.NONE, session.tryStart(), "terminou: pode verificar de novo");
    }

    @Test
    void resultadoDeSessaoBloqueadaEhDescartado() {
        LeakCheckSession session = new LeakCheckSession();
        long antes = session.tryStart();
        session.invalidate(); // lockVault
        assertFalse(session.isRunning(), "depois de desbloquear, \"Verificar agora\" volta a funcionar");
        assertFalse(session.finish(antes), "resultado que chega depois do bloqueio não é aplicado");
    }

    @Test
    void resultadoAtrasadoNaoAtrapalhaAVerificacaoDaSessaoNova() {
        LeakCheckSession session = new LeakCheckSession();
        long antiga = session.tryStart();
        session.invalidate();
        long nova = session.tryStart();
        assertNotEquals(LeakCheckSession.NONE, nova);

        assertFalse(session.finish(antiga));
        assertTrue(session.isRunning(), "a verificação nova continua contando como em andamento");
        assertEquals(LeakCheckSession.NONE, session.tryStart());
        assertTrue(session.finish(nova));
        assertFalse(session.isRunning());
    }

    @Test
    void bloquearSemNadaRodandoNaoQuebra() {
        LeakCheckSession session = new LeakCheckSession();
        session.invalidate();
        session.invalidate();
        long t = session.tryStart();
        assertTrue(session.finish(t));
    }
}
