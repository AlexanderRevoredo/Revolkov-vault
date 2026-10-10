package com.revolkov.vault.service;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.List;
import java.util.Properties;

/**
 * "Resetar o cofre": para quem PERDEU a senha mestre e, sem isto, ficaria
 * trancado para fora do próprio app para sempre.
 *
 * Como a senha mestre é o único segredo, o software não tem como distinguir
 * "esqueci" de "sou um troll querendo apagar o cofre do dono". Então o reset
 * não é "seguro" — é DELIBERADO, ADIADO e REVERSÍVEL:
 *
 *   1. só é agendado depois de digitar uma frase de confirmação;
 *   2. tem 72h de carência: nesse meio-tempo o app abre normal se a senha for
 *      lembrada, e a abertura seguinte oferece cancelar;
 *   3. quando enfim executa, NÃO apaga nada — MOVE vault.dat, vault.bak,
 *      passwords.txt e settings.properties para
 *      {@code ~/password-manager.quarentena/reset-<data>/} e um cofre novo é
 *      criado no lugar.
 *
 * Um troll com acesso ao Explorer apaga o vault.dat na mão e nada disto
 * importa; isto protege contra alguém mexendo no APP aberto numa máquina
 * emprestada/desbloqueada.
 */
public final class VaultReset {

    /** Carência entre agendar o reset e ele de fato executar. */
    public static final Duration GRACE = Duration.ofHours(72);

    private static final String MARKER = "reset-pending";
    // Sal fixo, embutido no jar: não é cripto, só encarece editar "scheduledAt"
    // no bloco de notas para adiantar o reset.
    private static final String SIG_SALT = "revolkov-vault-reset-v1";

    /**
     * present     = existe um reset agendado;
     * due         = a carência já passou (deve executar agora);
     * scheduledAt = instante em que o reset executa.
     */
    public record Pending(boolean present, boolean due, Instant scheduledAt) {
        static Pending none() {
            return new Pending(false, false, null);
        }
    }

    private VaultReset() {
    }

    public static Pending check() {
        Path marker = dir().resolve(MARKER);
        if (!Files.exists(marker)) {
            return Pending.none();
        }
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(marker)) {
            p.load(in);
        } catch (IOException e) {
            return Pending.none();
        }
        long scheduledAt = parseLong(p.getProperty("scheduledAt"));
        long requestedAt = parseLong(p.getProperty("requestedAt"));
        if (scheduledAt <= 0 || !signature(requestedAt, scheduledAt).equals(p.getProperty("sig", ""))) {
            // marcador sem campos ou adulterado: ignora. O reset simplesmente
            // não acontece — sempre a favor do dono do cofre.
            return Pending.none();
        }
        boolean due = System.currentTimeMillis() >= scheduledAt;
        return new Pending(true, due, Instant.ofEpochMilli(scheduledAt));
    }

    /** Agenda o reset para daqui a {@link #GRACE}. Devolve quando ele executa. */
    public static Instant schedule() {
        long now = System.currentTimeMillis();
        long scheduledAt = now + GRACE.toMillis();
        Properties p = new Properties();
        p.setProperty("requestedAt", Long.toString(now));
        p.setProperty("scheduledAt", Long.toString(scheduledAt));
        p.setProperty("sig", signature(now, scheduledAt));
        try {
            Files.createDirectories(dir());
            try (OutputStream out = Files.newOutputStream(dir().resolve(MARKER))) {
                p.store(out, "REVOLKOV VAULT - reset de cofre agendado");
            }
        } catch (IOException e) {
            throw new IllegalStateException("nao foi possivel agendar o reset do cofre", e);
        }
        return Instant.ofEpochMilli(scheduledAt);
    }

    public static void cancel() {
        try {
            Files.deleteIfExists(dir().resolve(MARKER));
        } catch (IOException ignored) {
            // se não deu para apagar, o pior é a próxima abertura perguntar de novo
        }
    }

    /**
     * Move os arquivos do cofre para a pasta de quarentena e apaga o marcador.
     * Devolve a pasta criada, para avisar o usuário onde os dados ficaram.
     *
     * app.log e .trial NÃO são movidos de propósito: o log deve continuar
     * registrando o que aconteceu, e a janela de um build de avaliação não
     * deve ser afetada por um reset.
     */
    public static Path executeQuarantine() throws IOException {
        Path dir = dir();
        String stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").format(LocalDateTime.now());
        Path dest = dir.resolveSibling(dir.getFileName() + ".quarentena").resolve("reset-" + stamp);
        Files.createDirectories(dest);

        for (String name : List.of("vault.dat", "vault.bak", "passwords.txt", "settings.properties")) {
            Path src = dir.resolve(name);
            if (Files.exists(src)) {
                Files.move(src, dest.resolve(name), StandardCopyOption.REPLACE_EXISTING);
            }
        }
        cancel();
        return dest;
    }

    public static String formatWhen(Instant instant) {
        return DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")
                .withZone(ZoneId.systemDefault())
                .format(instant);
    }

    private static Path dir() {
        return PasswordStorage.defaultDirectory();
    }

    private static long parseLong(String value) {
        try {
            return value == null ? 0 : Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String signature(long requestedAt, long scheduledAt) {
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            byte[] digest = sha.digest(
                    (SIG_SALT + "|" + requestedAt + "|" + scheduledAt).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception e) {
            return "";
        }
    }
}
