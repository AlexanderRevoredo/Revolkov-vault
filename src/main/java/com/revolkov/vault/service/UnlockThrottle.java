package com.revolkov.vault.service;

/**
 * Limita as tentativas de digitar a senha mestre na abertura do cofre.
 *
 * Regra: 5 tentativas. A partir daí, cada erro tranca a janela por um tempo
 * cada vez maior — 30s, 1min, 5min, 15min e 1h (teto). Acertar a senha zera
 * tudo.
 *
 * O contador e o instante de desbloqueio ficam GRAVADOS no settings.properties
 * (ver UserPreferences). Isso é o que separa o limite de um enfeite: se
 * vivessem só na memória, bastaria fechar e reabrir o app para recomeçar do
 * zero, e o bloqueio não atrapalharia ninguém.
 *
 * ATÉ ONDE ISSO PROTEGE — vale ser honesto sobre o alcance:
 *
 *  - Protege contra quem senta na frente do computador destravado e fica
 *    chutando senhas na janela do app. Esse é um cenário real e comum.
 *
 *  - NÃO protege contra quem copia o vault.dat e ataca o arquivo por fora,
 *    com ferramenta própria. Esse atacante nunca vê esta janela. Contra ele,
 *    quem trabalha é o Argon2id do VaultCrypto, que torna cada tentativa cara.
 *
 *  - Quem tiver acesso aos arquivos pode apagar o settings.properties e zerar
 *    o bloqueio. Isso é inerente a qualquer limite local — nenhum app
 *    consegue impedir de verdade quem já controla o disco. O limite eleva a
 *    barreira do ataque oportunista, e é esse o objetivo.
 *
 *  - Mexer no relógio do sistema para frente também encurta o bloqueio.
 *    Mesma limitação, mesma resposta.
 */
public class UnlockThrottle {

    /** Tentativas livres antes do primeiro bloqueio. */
    public static final int MAX_ATTEMPTS = 5;

    /**
     * Duração de cada bloqueio, em segundos, na ordem em que são aplicados.
     * Depois do último valor, ele se repete (teto de 1 hora).
     */
    private static final long[] BLOCK_SECONDS = {30, 60, 5 * 60, 15 * 60, 60 * 60};

    /** Injetável para o teste conseguir simular a passagem do tempo. */
    private final java.util.function.LongSupplier clock;

    public UnlockThrottle() {
        this(System::currentTimeMillis);
    }

    public UnlockThrottle(java.util.function.LongSupplier clock) {
        this.clock = clock;
    }

    /** true se a janela deve estar travada agora. */
    public boolean isBlocked() {
        return remainingBlockSeconds() > 0;
    }

    /** Quantos segundos ainda faltam para liberar; 0 se já está liberado. */
    public long remainingBlockSeconds() {
        long restante = UserPreferences.loadBlockedUntil() - clock.getAsLong();
        if (restante <= 0) {
            return 0;
        }
        // Arredonda para cima: faltando 100 ms, ainda mostramos "1s".
        return (restante + 999) / 1000;
    }

    /**
     * Quantas tentativas ainda restam antes do próximo bloqueio.
     *
     * Depois que o limite estoura, o usuário passa a ter uma tentativa por
     * rodada de bloqueio — por isso o mínimo devolvido aqui é 1 quando o
     * bloqueio já terminou.
     */
    public int remainingAttempts() {
        int usadas = UserPreferences.loadFailedAttempts();
        if (usadas >= MAX_ATTEMPTS) {
            return 1;
        }
        return MAX_ATTEMPTS - usadas;
    }

    /**
     * Registra uma senha errada e, se for o caso, aplica o bloqueio.
     * Devolve quantos segundos a janela ficará travada (0 = sem bloqueio).
     */
    public long registerFailure() {
        int usadas = UserPreferences.loadFailedAttempts() + 1;
        UserPreferences.saveFailedAttempts(usadas);

        if (usadas < MAX_ATTEMPTS) {
            return 0;
        }
        // 5ª falha -> primeiro item da tabela; 6ª -> segundo; e assim por diante.
        int indice = Math.min(usadas - MAX_ATTEMPTS, BLOCK_SECONDS.length - 1);
        long segundos = BLOCK_SECONDS[indice];
        UserPreferences.saveBlockedUntil(clock.getAsLong() + segundos * 1000);
        return segundos;
    }

    /** Senha correta: apaga o histórico de erros. */
    public void registerSuccess() {
        UserPreferences.saveFailedAttempts(0);
        UserPreferences.saveBlockedUntil(0);
    }

    /** Formata os segundos restantes como MM:SS, para mostrar na janela. */
    public static String formatSeconds(long totalSeconds) {
        long minutos = totalSeconds / 60;
        long segundos = totalSeconds % 60;
        return String.format("%02d:%02d", minutos, segundos);
    }
}
