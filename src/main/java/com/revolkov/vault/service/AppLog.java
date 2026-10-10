package com.revolkov.vault.service;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.ByteBuffer;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.logging.FileHandler;
import java.util.logging.Formatter;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/**
 * Log de DIAGNÓSTICO do REVOLKOV VAULT — só para transformar um "não sei por
 * que não funcionou" em algo investigável. NÃO é um log de auditoria: não
 * registra o que o usuário faz, nem quando.
 *
 * REGRA DE OURO: nunca passe para este logger uma senha, a senha mestre, uma
 * entrada descriptografada, um nome de serviço/conta, ou bytes do cofre.
 * Só evento técnico e exceção.
 *
 * Dois caminhos, escolhidos pelo LOCAL da chamada (não pelo tipo da exceção,
 * que nem sempre denuncia o risco):
 *
 *   plain(...)  -> IO de disco, rede comum, área de transferência. Registra a
 *                  exceção inteira, com stack trace e mensagens.
 *   vault(...)  -> qualquer coisa que toque em unlock / parse / decrypt do
 *                  cofre, OU em dados de rede ligados a hash de senha (HIBP).
 *                  Registra SÓ o nome da classe de CADA exceção da cadeia de
 *                  causas e SÓ as frames do nosso próprio código. Nenhum
 *                  getMessage() de biblioteca de crypto/parsing entra no
 *                  arquivo — nem o da causa encadeada.
 *
 * Os arquivos ficam em ~/password-manager/logs/ (diagnostico.0.log e mais
 * dois rotativos, 512 KB cada) — pasta PRÓPRIA, para que "abrir a pasta" nunca
 * mostre o cofre. O cabeçalho da sessão (SO/Java) só é gravado quando existe
 * um problema de verdade a registrar: um log sem problemas fica vazio, e a
 * tela de Ajuda mostra "nenhum problema registrado". O nível padrão é WARNING; para um bug report mais detalhado, defina a
 * variável de ambiente VAULT_LOG_LEVEL=FINE (ou -Dvault.logLevel=FINE) e rode
 * de novo — sem recompilar.
 *
 * Como o próprio cofre, nada aqui lança exceção para fora: se o log em arquivo
 * não puder ser criado, o app segue sem ele.
 */
public final class AppLog {

    private static final Logger LOGGER = Logger.getLogger("com.revolkov.vault");
    private static final String OWN_PACKAGE_PREFIX = "com.revolkov.vault.";
    private static final int MAX_LINE_BYTES = 500;
    private static final int MAX_CAUSE_DEPTH = 6;
    private static final String USER_HOME = System.getProperty("user.home", "");

    private static boolean initialized;
    private static boolean bannerPending;

    private AppLog() {
    }

    /**
     * Liga o log em arquivo. Idempotente. Deve ser chamado o mais cedo
     * possível (antes do JavaFX), para capturar também falhas de inicialização.
     */
    public static synchronized void init() {
        if (initialized) {
            return;
        }
        initialized = true;

        Level level = resolveLevel();
        // O logger deixa tudo passar; quem filtra por verbosidade é o handler.
        LOGGER.setLevel(Level.ALL);
        LOGGER.setUseParentHandlers(false);

        try {
            Path dir = logDirectory();
            Files.createDirectories(dir);
            moveLegacyLogs(dir);
            // "%g" é o número da geração (rotação) e precisa chegar intacto ao
            // FileHandler; o resto do caminho tem os "%" protegidos.
            String pattern = dir.toString().replace("%", "%%") + "/diagnostico.%g.log";
            FileHandler handler = new FileHandler(pattern, 512_000, 3, true);
            handler.setFormatter(new LineFormatter());
            handler.setLevel(level);
            LOGGER.addHandler(handler);
        } catch (IOException | RuntimeException e) {
            // Sem arquivo de log: não há para onde reportar isso além do stderr.
            System.err.println("REVOLKOV VAULT: log em arquivo indisponível ("
                    + e.getClass().getSimpleName() + ")");
        }

        // Modo detalhado (VAULT_LOG_LEVEL abaixo de WARNING): o cabeçalho vai já
        // na abertura, pois o arquivo vai ser lido de qualquer jeito. No modo
        // normal ele fica pendente até o primeiro problema real (ensureBanner).
        if (level.intValue() < Level.WARNING.intValue()) {
            LOGGER.log(level, sessionBanner());
        } else {
            bannerPending = true;
        }
    }

    /**
     * Pasta dos arquivos de log: ~/password-manager/logs. Separada da pasta
     * do cofre de propósito — abrir esta pasta não deve expor vault.dat.
     */
    public static Path logDirectory() {
        return PasswordStorage.defaultDirectory().resolve("logs");
    }

    public static void plain(String context) {
        ensureBanner();
        LOGGER.log(Level.WARNING, context);
    }

    public static void plain(String context, Throwable error) {
        ensureBanner();
        LOGGER.log(Level.WARNING, context, error);
    }

    public static void fine(String context) {
        LOGGER.log(Level.FINE, context);
    }

    public static void fine(String context, Throwable error) {
        LOGGER.log(Level.FINE, context, error);
    }

    /** Erro que toca em interno do cofre / hash de senha: só tipos e frames nossas. */
    public static void vault(String context, Throwable error) {
        ensureBanner();
        LOGGER.log(Level.WARNING, context + " — " + describeSanitized(error));
    }

    /** Igual a {@link #vault}, mas em nível FINE (evento esperado, não um alarme). */
    public static void fineVault(String context, Throwable error) {
        LOGGER.log(Level.FINE, context + " — " + describeSanitized(error));
    }

    /** Versões antigas gravavam app.log* direto na pasta do cofre: leva para logs/ sem apagar nada. */
    private static void moveLegacyLogs(Path logsDir) {
        Path vaultDir = PasswordStorage.defaultDirectory();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(vaultDir, "app.log*")) {
            for (Path p : stream) {
                if (p.getFileName().toString().endsWith(".lck")) {
                    continue;
                }
                Files.move(p, logsDir.resolve(p.getFileName()), StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException | RuntimeException e) {
            // Não conseguiu arrumar a casa: segue, os arquivos antigos só ficam onde estavam.
        }
    }

    /** Grava o cabeçalho da sessão uma única vez, logo antes do primeiro problema real. */
    private static synchronized void ensureBanner() {
        if (bannerPending) {
            bannerPending = false;
            LOGGER.log(Level.WARNING, sessionBanner());
        }
    }

    // ------------------------------------------------------------------

    private static Level resolveLevel() {
        String raw = System.getenv("VAULT_LOG_LEVEL");
        if (raw == null || raw.isBlank()) {
            raw = System.getProperty("vault.logLevel");
        }
        if (raw == null || raw.isBlank()) {
            return Level.WARNING;
        }
        try {
            return Level.parse(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return Level.WARNING;
        }
    }

    private static final String BANNER_MARK = "sessão iniciada";

    private static String sessionBanner() {
        return "REVOLKOV VAULT — " + BANNER_MARK + " | OS: "
                + System.getProperty("os.name", "?") + " " + System.getProperty("os.version", "?")
                + " | Java: " + System.getProperty("java.version", "?");
    }

    /**
     * Percorre a cadeia de causas e devolve, para cada elo, só o nome da
     * classe e as frames que estão no nosso próprio pacote. Em nenhum momento
     * chama getMessage()/toString() de qualquer exceção da cadeia — é isso que
     * impede a mensagem de uma lib de crypto/parsing (que pode carregar
     * pedaço de salt, buffer, ou payload malformado) de vazar para o arquivo.
     */
    private static String describeSanitized(Throwable error) {
        StringBuilder sb = new StringBuilder();
        Throwable current = error;
        int depth = 0;
        while (current != null && depth < MAX_CAUSE_DEPTH) {
            if (depth > 0) {
                sb.append(System.lineSeparator()).append("Causado por: ");
            }
            sb.append(current.getClass().getName());
            for (StackTraceElement frame : current.getStackTrace()) {
                if (frame.getClassName().startsWith(OWN_PACKAGE_PREFIX)) {
                    sb.append(System.lineSeparator()).append("\tat ").append(frame);
                }
            }
            current = current.getCause();
            depth++;
        }
        if (current != null) {
            sb.append(System.lineSeparator()).append("Causado por: (cadeia truncada)");
        }
        return sb.toString();
    }

    /**
     * Trunca por BYTES em UTF-8, não por char do Java: cortar em char pode
     * partir um code point multibyte no meio. O decoder com CodingErrorAction
     * .IGNORE simplesmente descarta uma sequência parcial no fim.
     */
    static String truncateUtf8(String text, int maxBytes) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= maxBytes) {
            return text;
        }
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.IGNORE)
                .onUnmappableCharacter(CodingErrorAction.IGNORE);
        String cut;
        try {
            cut = decoder.decode(ByteBuffer.wrap(bytes, 0, maxBytes)).toString();
        } catch (Exception e) {
            // decode() com IGNORE não deveria lançar; se lançar, corta seco.
            cut = new String(bytes, 0, maxBytes, StandardCharsets.UTF_8);
        }
        return cut + "…";
    }

    /** Substitui o diretório home do usuário por "~" para tirar o login do SO dos paths. */
    private static String maskHome(String text) {
        if (USER_HOME.isEmpty() || text == null) {
            return text;
        }
        String masked = text.replace(USER_HOME, "~");
        String slashHome = USER_HOME.replace('\\', '/');
        if (!slashHome.equals(USER_HOME)) {
            masked = masked.replace(slashHome, "~");
        }
        return masked;
    }

    /**
     * Uma linha por registro:  2026-08-30 14:32:01 WARNING [thread] mensagem
     * seguida, se houver exceção anexada (só nos caminhos plain/fine), do
     * stack trace inteiro — com o home mascarado e cada linha truncada.
     */
    private static final class LineFormatter extends Formatter {

        private final DateTimeFormatter timestamp =
                DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

        @Override
        public String format(LogRecord record) {
            StringBuilder sb = new StringBuilder();
            sb.append(timestamp.format(LocalDateTime.ofInstant(record.getInstant(), ZoneId.systemDefault())))
                    .append(' ').append(record.getLevel().getName())
                    .append(" [").append(Thread.currentThread().getName()).append("] ")
                    .append(maskHome(truncateUtf8(formatMessage(record), MAX_LINE_BYTES)))
                    .append(System.lineSeparator());

            Throwable thrown = record.getThrown();
            if (thrown != null) {
                StringWriter sw = new StringWriter();
                thrown.printStackTrace(new PrintWriter(sw));
                for (String line : sw.toString().split("\\R")) {
                    sb.append(maskHome(truncateUtf8(line, MAX_LINE_BYTES))).append(System.lineSeparator());
                }
            }
            return sb.toString();
        }
    }
}
