package com.revolkov.vault.service;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.Set;

/**
 * Guarda as preferências de interface do usuário entre uma execução e outra:
 * o idioma escolhido no seletor e o tema (claro ou escuro).
 *
 * O arquivo fica em: C:\Users\<usuário>\password-manager\settings.properties
 * (mesma pasta do vault.dat, ver PasswordStorage.defaultDirectory()).
 *
 * Diferente do cofre, este arquivo é texto puro e NÃO é criptografado: nem o
 * idioma nem o tema são segredo, e precisamos lê-los antes de o usuário
 * digitar a senha mestre — ou seja, antes de existir qualquer chave. É por
 * isso que a própria janela que pede a senha mestre já aparece no idioma e no
 * tema certos.
 *
 * Nenhum método aqui lança exceção: se o arquivo não existir, estiver
 * corrompido ou o disco estiver sem permissão de escrita, o app simplesmente
 * segue com os padrões. Preferência de interface nunca deve impedir o usuário
 * de abrir o próprio cofre.
 */
public class UserPreferences {

    private static final String LANGUAGE_KEY = "language";
    private static final String DEFAULT_LANGUAGE = "pt";

    /** Idiomas que têm arquivo messages_XX.properties em src/main/resources. */
    private static final Set<String> SUPPORTED_LANGUAGES = Set.of("pt", "en", "es");

    private static final String THEME_KEY = "theme";
    private static final String THEME_DARK = "dark";
    private static final String THEME_LIGHT = "light";

    // Controle de tentativas de desbloqueio (ver UnlockThrottle). Fica gravado
    // em disco de propósito: se o contador vivesse só na memória, bastaria
    // fechar e reabrir o app para zerar o bloqueio, e o limite não valeria nada.
    private static final String FAILED_ATTEMPTS_KEY = "unlock.failedAttempts";
    private static final String BLOCKED_UNTIL_KEY = "unlock.blockedUntil";

    // Lembrete de backup (ver MainApp.checkBackupReminder). "pendingSince" é o
    // instante da PRIMEIRA alteração que o último backup não tem (credencial
    // nova, senha trocada ou importação — ver BackupPolicy) —
    // fica em 0 enquanto não houver nada de novo para proteger. "lastAt" é
    // quando o usuário fez (ou restaurou) um backup pela última vez.
    private static final String BACKUP_LAST_AT_KEY = "backup.lastAt";
    private static final String BACKUP_PENDING_SINCE_KEY = "backup.pendingSince";

    // Verificação de senhas vazadas (ver MainApp e PwnedPasswordsClient).
    // "mode" vem DESLIGADA por padrão ("never"): essa checagem faz uma consulta
    // de rede a um serviço externo — o oposto da proposta local do cofre —
    // então só roda depois de o usuário escolher explicitamente. "lastAt" é
    // LEGADO: o instante da última verificação agora mora no resumo gravado
    // dentro do cofre (LeakCheckSummary); a chave só é lida, como reserva
    // para o agendamento de quem verificou antes de o resumo existir.
    private static final String LEAKCHECK_MODE_KEY = "leakcheck.mode";
    private static final String LEAKCHECK_LAST_AT_KEY = "leakcheck.lastAt";
    private static final Set<String> LEAKCHECK_MODES = Set.of("never", "manual", "weekly", "monthly");
    private static final String DEFAULT_LEAKCHECK_MODE = "never";

    // Minutos de inatividade até o cofre se bloquear sozinho. 0 = desativado.
    private static final String AUTOLOCK_MIN_KEY = "autolock.minutes";
    private static final int DEFAULT_AUTOLOCK_MIN = 5;

    private UserPreferences() {
        // classe utilitária: só métodos estáticos, não faz sentido instanciar
    }

    private static Path settingsFile() {
        return PasswordStorage.defaultDirectory().resolve("settings.properties");
    }

    /**
     * Lê o arquivo inteiro. Devolve um Properties vazio se ele não existir ou
     * não puder ser lido — quem chama decide o padrão de cada chave.
     */
    private static Properties read() {
        Properties settings = new Properties();
        Path file = settingsFile();
        if (Files.exists(file)) {
            try (InputStream in = Files.newInputStream(file)) {
                settings.load(in);
            } catch (IOException ignored) {
                // arquivo ilegível: segue com o Properties vazio (padrões)
            }
        }
        return settings;
    }

    /**
     * Grava UMA preferência, preservando as outras.
     *
     * A releitura antes de gravar é o ponto importante: sem ela, salvar o tema
     * apagaria o idioma e vice-versa.
     */
    private static void write(String key, String value) {
        Properties settings = read();
        settings.setProperty(key, value);
        Path file = settingsFile();
        try {
            Files.createDirectories(file.getParent());
            try (OutputStream out = Files.newOutputStream(file)) {
                settings.store(out, "Preferencias do REVOLKOV VAULT");
            }
        } catch (IOException ignored) {
            // sem permissão de escrita: a escolha continua valendo nesta sessão,
            // só não será lembrada na próxima abertura
        }
    }

    /**
     * Devolve o idioma salvo na última execução, ou "pt" se ainda não houver
     * preferência gravada (primeira vez que o app roda nesta máquina).
     */
    public static String loadLanguage() {
        String saved = read().getProperty(LANGUAGE_KEY);
        // Valida antes de devolver: se alguém editar o arquivo na mão e puser
        // "fr", não adianta tentar carregar um messages_fr.properties que não
        // existe — o ResourceBundle quebraria na inicialização da janela.
        // saved é null quando a chave não está no arquivo; Set.of().contains(null)
        // lança NullPointerException, então o teste de nulo vem primeiro.
        return saved != null && SUPPORTED_LANGUAGES.contains(saved) ? saved : DEFAULT_LANGUAGE;
    }

    /**
     * Grava o idioma escolhido. Chamado toda vez que o usuário troca a opção
     * no seletor do cabeçalho, para que a próxima abertura já venha nele.
     */
    public static void saveLanguage(String code) {
        if (!SUPPORTED_LANGUAGES.contains(code)) {
            return;
        }
        write(LANGUAGE_KEY, code);
    }

    /**
     * true = tema escuro, false = tema claro.
     *
     * O padrão é o ESCURO: só devolve claro se estiver gravado exatamente
     * "light". Assim, arquivo ausente, chave ausente ou valor estranho caem
     * todos no tema escuro, que é a identidade visual padrão do app.
     */
    public static boolean loadDarkMode() {
        return !THEME_LIGHT.equals(read().getProperty(THEME_KEY));
    }

    /**
     * Grava o tema atual. Chamado no próprio clique do botão sol/lua, e não ao
     * fechar o app: se a janela for fechada pelo X ou o processo morrer, a
     * escolha já está salva.
     */
    public static void saveDarkMode(boolean darkMode) {
        write(THEME_KEY, darkMode ? THEME_DARK : THEME_LIGHT);
    }

    /**
     * Atalho de teclado escolhido para uma ação (ver Shortcuts), no formato
     * de KeyCombination ("Shortcut+F"). Vazio ou ausente = o padrão.
     */
    public static String loadShortcut(String action) {
        return read().getProperty("shortcut." + action, "").strip();
    }

    /** Grava o atalho de uma ação; "" volta ao padrão. */
    public static void saveShortcut(String action, String combination) {
        write("shortcut." + action, combination == null ? "" : combination);
    }

    /** Preenchimento em outros programas (atalho global): desligado até a pessoa ligar. */
    public static boolean loadAutoTypeEnabled() {
        return "true".equals(read().getProperty("autotype.enabled"));
    }

    public static void saveAutoTypeEnabled(boolean enabled) {
        write("autotype.enabled", String.valueOf(enabled));
    }

    /** Quantas senhas erradas seguidas foram digitadas até agora. */
    public static int loadFailedAttempts() {
        return (int) readNumber(FAILED_ATTEMPTS_KEY);
    }

    public static void saveFailedAttempts(int attempts) {
        write(FAILED_ATTEMPTS_KEY, Integer.toString(Math.max(0, attempts)));
    }

    /** Instante (System.currentTimeMillis) em que o bloqueio termina; 0 = liberado. */
    public static long loadBlockedUntil() {
        return readNumber(BLOCKED_UNTIL_KEY);
    }

    public static void saveBlockedUntil(long epochMillis) {
        write(BLOCKED_UNTIL_KEY, Long.toString(Math.max(0, epochMillis)));
    }

    /**
     * Lê uma chave numérica. Qualquer coisa estranha no arquivo (texto, valor
     * negativo, chave ausente) vira 0 — o que, nas duas chaves acima, significa
     * "sem tentativas erradas" e "sem bloqueio". Falhar para o lado permissivo
     * aqui é proposital: um arquivo corrompido não pode trancar o usuário para
     * fora do próprio cofre.
     */
    private static long readNumber(String key) {
        String saved = read().getProperty(key);
        if (saved == null) {
            return 0;
        }
        try {
            return Math.max(0, Long.parseLong(saved.trim()));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** Instante (epoch millis) do último backup feito ou restaurado; 0 = nunca. */
    public static long loadLastBackupAt() {
        return readNumber(BACKUP_LAST_AT_KEY);
    }

    /**
     * Marca "backup em dia agora". Chamado tanto depois de um backup bem
     * sucedido quanto depois de uma restauração — nos dois casos, o conteúdo
     * do cofre neste instante corresponde a algo que existe fora da máquina.
     */
    public static void saveLastBackupAt(long epochMillis) {
        write(BACKUP_LAST_AT_KEY, Long.toString(epochMillis));
        saveBackupPendingSince(0);
    }

    /** 0 = nada novo desde o último backup; caso contrário, desde quando há algo novo. */
    public static long loadBackupPendingSince() {
        return readNumber(BACKUP_PENDING_SINCE_KEY);
    }

    /**
     * Marca o início de uma pendência de backup, MAS só se ainda não houver
     * uma em andamento — é a data da alteração MAIS ANTIGA ainda não salva em
     * backup que importa para o lembrete dos 30 dias, não a mais recente.
     * Quem decide se uma alteração conta é BackupPolicy.
     */
    public static void markBackupPendingIfNeeded() {
        if (loadBackupPendingSince() == 0) {
            saveBackupPendingSince(System.currentTimeMillis());
        }
    }

    private static void saveBackupPendingSince(long epochMillis) {
        write(BACKUP_PENDING_SINCE_KEY, Long.toString(epochMillis));
    }

    /**
     * Como a verificação de vazamentos deve rodar:
     *   "never"   -> desligada (padrão)
     *   "manual"  -> só quando o usuário clicar em "verificar agora"
     *   "weekly"  -> automática na 1ª abertura depois de 7 dias
     *   "monthly" -> automática na 1ª abertura depois de 30 dias
     *
     * Qualquer valor fora dessa lista (arquivo editado à mão, chave ausente)
     * cai em "never": o padrão seguro é NÃO fazer chamada de rede.
     */
    public static String loadLeakCheckMode() {
        String saved = read().getProperty(LEAKCHECK_MODE_KEY);
        return saved != null && LEAKCHECK_MODES.contains(saved) ? saved : DEFAULT_LEAKCHECK_MODE;
    }

    public static void saveLeakCheckMode(String mode) {
        if (!LEAKCHECK_MODES.contains(mode)) {
            return;
        }
        write(LEAKCHECK_MODE_KEY, mode);
    }

    /** Legado (ver LEAKCHECK_LAST_AT_KEY): instante gravado por versões anteriores; 0 = nunca. */
    public static long loadLastLeakCheckAt() {
        return readNumber(LEAKCHECK_LAST_AT_KEY);
    }

    /** Minutos até o auto-lock (0 = desativado, teto de 120). Padrão: 5. */
    public static int loadAutoLockMinutes() {
        String saved = read().getProperty(AUTOLOCK_MIN_KEY);
        if (saved == null) {
            return DEFAULT_AUTOLOCK_MIN;
        }
        try {
            return Math.max(0, Math.min(120, Integer.parseInt(saved.trim())));
        } catch (NumberFormatException e) {
            return DEFAULT_AUTOLOCK_MIN;
        }
    }

    public static void saveAutoLockMinutes(int minutes) {
        write(AUTOLOCK_MIN_KEY, Integer.toString(Math.max(0, Math.min(120, minutes))));
    }

    // Segundos até a senha copiada sair da área de transferência (ver
    // ClipboardGuard). Só os valores de ClipboardGuard.DELAY_OPTIONS_SECONDS;
    // qualquer outro cai no padrão de 1 minuto.
    private static final String CLIPBOARD_CLEAR_KEY = "clipboard.clearSeconds";

    public static int loadClipboardClearSeconds() {
        String saved = read().getProperty(CLIPBOARD_CLEAR_KEY);
        if (saved == null) {
            return ClipboardGuard.DEFAULT_DELAY_SECONDS;
        }
        try {
            return ClipboardGuard.sanitizeDelay(Integer.parseInt(saved.trim()));
        } catch (NumberFormatException e) {
            return ClipboardGuard.DEFAULT_DELAY_SECONDS;
        }
    }

    public static void saveClipboardClearSeconds(int seconds) {
        write(CLIPBOARD_CLEAR_KEY, Integer.toString(ClipboardGuard.sanitizeDelay(seconds)));
    }

    // Códigos 2FA (TOTP) no cofre: ligado por padrão (nada é guardado até a
    // pessoa adicionar um código). Desligado, os códigos já salvos continuam
    // cifrados no cofre, só não aparecem nem podem ser adicionados.
    // "totp.warned": o aviso de "senha e 2FA no mesmo lugar" já foi mostrado.
    private static final String TOTP_ENABLED_KEY = "totp.enabled";
    private static final String TOTP_WARNED_KEY = "totp.warned";

    public static boolean loadTotpEnabled() {
        return !"false".equals(read().getProperty(TOTP_ENABLED_KEY));
    }

    public static void saveTotpEnabled(boolean enabled) {
        write(TOTP_ENABLED_KEY, Boolean.toString(enabled));
    }

    public static boolean loadTotpWarned() {
        return "true".equals(read().getProperty(TOTP_WARNED_KEY));
    }

    public static void saveTotpWarned() {
        write(TOTP_WARNED_KEY, "true");
    }

    // Mostrar ou não a conta (e-mail/usuário) embaixo do nome, na lista de
    // credenciais. Padrão: mostrar (o comportamento de sempre). Quem prefere a
    // lista mais limpa — ou não quer o e-mail à vista de quem olhar a tela —
    // desliga em Configurações. Os detalhes da credencial continuam mostrando.
    private static final String LIST_SHOW_ACCOUNT_KEY = "list.showAccount";

    public static boolean loadShowAccountInList() {
        return !"false".equals(read().getProperty(LIST_SHOW_ACCOUNT_KEY));
    }

    public static void saveShowAccountInList(boolean show) {
        write(LIST_SHOW_ACCOUNT_KEY, Boolean.toString(show));
    }

    // Backup automático (ver AutoBackup): a pasta escolhida (vazio = desligado)
    // e a última falha, para a página Backups avisar na próxima vez — a falha
    // pode ter acontecido ao fechar o app, quando já não havia tela.
    private static final String AUTO_BACKUP_DIR_KEY = "autobackup.dir";
    private static final String AUTO_BACKUP_FAIL_AT_KEY = "autobackup.failedAt";
    private static final String AUTO_BACKUP_FAIL_REASON_KEY = "autobackup.failedReason";

    /** Pasta do backup automático, ou null se o recurso está desligado. */
    public static java.nio.file.Path loadAutoBackupDir() {
        String saved = read().getProperty(AUTO_BACKUP_DIR_KEY, "").trim();
        if (saved.isEmpty()) {
            return null;
        }
        try {
            return java.nio.file.Path.of(saved);
        } catch (RuntimeException e) {
            return null; // valor estragado no arquivo = desligado
        }
    }

    public static void saveAutoBackupDir(java.nio.file.Path folder) {
        write(AUTO_BACKUP_DIR_KEY, folder == null ? "" : folder.toAbsolutePath().toString());
        clearAutoBackupFailure();
    }

    public static void saveAutoBackupFailure(long epochMillis, String reason) {
        write(AUTO_BACKUP_FAIL_AT_KEY, Long.toString(epochMillis));
        write(AUTO_BACKUP_FAIL_REASON_KEY, reason == null ? "" : reason);
    }

    public static void clearAutoBackupFailure() {
        write(AUTO_BACKUP_FAIL_AT_KEY, "0");
        write(AUTO_BACKUP_FAIL_REASON_KEY, "");
    }

    /** Instante da última falha do backup automático; 0 = nenhuma pendente. */
    public static long loadAutoBackupFailedAt() {
        return readNumber(AUTO_BACKUP_FAIL_AT_KEY);
    }

    /** Nome do BackupFailure.Reason da última falha ("" se não houver). */
    public static String loadAutoBackupFailedReason() {
        return read().getProperty(AUTO_BACKUP_FAIL_REASON_KEY, "");
    }

    // Opções do gerador que NÃO são gravadas em cada credencial (isso mudaria
    // o formato do cofre): excluir ambíguos, modo frase-senha e nº de palavras.
    private static final String GEN_NO_AMBIGUOUS_KEY = "generator.excludeAmbiguous";
    private static final String GEN_PASSPHRASE_KEY = "generator.passphrase";
    private static final String GEN_WORDS_KEY = "generator.words";

    public static boolean loadGeneratorExcludeAmbiguous() {
        return "true".equals(read().getProperty(GEN_NO_AMBIGUOUS_KEY));
    }

    public static void saveGeneratorExcludeAmbiguous(boolean exclude) {
        write(GEN_NO_AMBIGUOUS_KEY, Boolean.toString(exclude));
    }

    public static boolean loadGeneratorPassphrase() {
        return "true".equals(read().getProperty(GEN_PASSPHRASE_KEY));
    }

    public static void saveGeneratorPassphrase(boolean passphrase) {
        write(GEN_PASSPHRASE_KEY, Boolean.toString(passphrase));
    }

    /** Palavras da frase-senha, entre PasswordGenerator.MIN_WORDS e MAX_WORDS (padrão 6). */
    public static int loadGeneratorWords() {
        long saved = readNumber(GEN_WORDS_KEY);
        if (saved < PasswordGenerator.MIN_WORDS || saved > PasswordGenerator.MAX_WORDS) {
            return 6;
        }
        return (int) saved;
    }

    public static void saveGeneratorWords(int words) {
        write(GEN_WORDS_KEY, Integer.toString(words));
    }

    // Frase de recuperação (ver MainApp e PasswordStorage.generateRecoveryPhrase).
    // Cofres CRIADOS depois que essa funcionalidade existe já ganham a tela da
    // frase na hora. Mas um cofre que já existia antes nunca passou por essa
    // tela — sem esse marcador, não haveria como saber se a pessoa só ainda
    // não gerou uma frase (por escolha) ou se o app nunca chegou a OFERECER a
    // opção pra ela. Guardado aqui (não no cofre) porque é só uma lembrança de
    // interface, não um segredo nem algo específico de um cofre em particular.
    private static final String RECOVERY_OFFERED_KEY = "recovery.offered";

    /** true = esta máquina já teve a tela da frase de recuperação mostrada ao menos uma vez. */
    public static boolean hasOfferedRecoveryPhrase() {
        return "true".equals(read().getProperty(RECOVERY_OFFERED_KEY));
    }

    /**
     * Marca que a tela já foi mostrada — chamado assim que ela é exibida,
     * independente de a pessoa ter concluído ou fechado sem terminar. Depois
     * disso o app nunca mais força essa tela sozinho; gerar uma frase nova
     * vira uma escolha manual na página Segurança.
     */
    public static void markRecoveryPhraseOffered() {
        write(RECOVERY_OFFERED_KEY, "true");
    }

    // Integração com o navegador (extensão + relé, ver bridge.BridgeServer).
    // DESLIGADA por padrão: ligada, o app abre um socket local que a extensão
    // usa — é superfície de ataque a mais, então só com escolha explícita.
    private static final String BROWSER_BRIDGE_KEY = "browser.bridge";

    public static boolean loadBrowserBridgeEnabled() {
        return "true".equals(read().getProperty(BROWSER_BRIDGE_KEY));
    }

    public static void saveBrowserBridgeEnabled(boolean enabled) {
        write(BROWSER_BRIDGE_KEY, Boolean.toString(enabled));
    }
}
