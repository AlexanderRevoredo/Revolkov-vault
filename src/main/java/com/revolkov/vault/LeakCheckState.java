package com.revolkov.vault;

import com.revolkov.vault.model.PasswordEntry;
import com.revolkov.vault.service.LeakCheckSession;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.IntegerProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleIntegerProperty;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Estado da verificação de vazamentos nesta sessão, dividido entre quem
 * roda a verificação (MainApp.runLeakCheck), a página Segurança e a faixa de
 * vazamento do painel de detalhes. Nada daqui é gravado: o resultado que
 * sobrevive a reabrir o app é o LeakCheckSummary, dentro do cofre.
 */
final class LeakCheckState {

    // Resultado por credencial, só nesta sessão: ausente = não verificada;
    // 0 = limpa; >0 = quantas vezes apareceu.
    final Map<PasswordEntry, Long> counts = new IdentityHashMap<>();
    // Quando os números acima foram obtidos (0 = nenhuma consulta nesta sessão)
    // e se a última tentativa desta sessão falhou (sem internet, API fora...).
    // Servem só para a faixa de vazamento do painel de detalhes.
    long checkedAtThisSession;
    boolean lastAttemptFailed;
    // Quando a última tentativa desta sessão falhou (0 = não falhou), para a
    // página Segurança mostrar a falha em vez de só o resultado anterior.
    long lastFailedAt;
    // Progresso e cancelamento da verificação em andamento (página Segurança).
    final IntegerProperty progressDone = new SimpleIntegerProperty();
    final IntegerProperty progressTotal = new SimpleIntegerProperty();
    final AtomicBoolean cancelRequested = new AtomicBoolean();
    // Uma verificação de vazamentos por vez; resultado de antes de um
    // bloqueio é descartado. running espelha o estado para a tela
    // (desabilita "Verificar senhas").
    final LeakCheckSession session = new LeakCheckSession();
    final BooleanProperty running = new SimpleBooleanProperty(false);

    /** Esquece os resultados desta sessão (cofre bloqueado ou substituído por um backup). */
    void forgetResults() {
        counts.clear();
        checkedAtThisSession = 0;
        lastAttemptFailed = false;
        lastFailedAt = 0;
    }
}
